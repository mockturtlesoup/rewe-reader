#!/usr/bin/env python3
"""Builds the app's bundled word dictionaries from FreeDict.

Outputs (into --out, default app/src/main/assets/dict):
  de-en.tsv   German headword -> up to 3 English translations, best first
  en-de.tsv   English headword -> up to 3 German translations, best first
  de-lemma.tsv  German inflected form -> lemma(s), from michmech/lemmatization-lists

Inputs are downloaded into tools/cache/ on first run:
  FreeDict deu-eng and eng-deu TEI sources (GPL-3+), https://freedict.org
  FrequencyWords top-50k lists (CC BY-SA 4.0), https://github.com/hermitdave/FrequencyWords
  lemmatization-de.txt (ODbL), https://github.com/michmech/lemmatization-lists

Senses are re-ranked: FreeDict lists them in source order (gehen -> "going" before "to go"),
so translations are scored by how common the translated word is, whether its form fits the
headword's part of speech, and its length.
"""
import argparse
import io
import json
import math
import os
import re
import sys
import tarfile
import urllib.request
import xml.etree.ElementTree as ET
from collections import defaultdict

TOP_N = 50_000
MAX_SENSES = 3
CACHE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cache")

FREQ_URL = "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/{lang}/{lang}_50k.txt"
LEMMA_URL = "https://raw.githubusercontent.com/michmech/lemmatization-lists/master/lemmatization-de.txt"
FREEDICT_DB = "https://freedict.org/freedict-database.json"
FREEDICT_FALLBACK = "https://download.freedict.org/dictionaries/{name}/{ver}/freedict-{name}-{ver}.src.tar.xz"
FREEDICT_VERSIONS = {"deu-eng": "1.9-fd1", "eng-deu": "1.9-fd1"}


def fetch(url, name):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        print(f"downloading {url}", file=sys.stderr)
        req = urllib.request.Request(url, headers={"User-Agent": "rewe-reader-dict-builder"})
        with urllib.request.urlopen(req, timeout=300) as r, open(path + ".part", "wb") as f:
            while True:
                chunk = r.read(1 << 20)
                if not chunk:
                    break
                f.write(chunk)
        os.replace(path + ".part", path)
    return path


def freedict_url(name):
    try:
        with open(fetch(FREEDICT_DB, "freedict-database.json"), encoding="utf-8") as f:
            db = json.load(f)
        for d in db:
            if d.get("name") == name:
                for rel in d.get("releases", []):
                    if rel.get("platform") == "src":
                        return rel["URL"]
    except Exception as e:  # noqa: BLE001
        print(f"freedict database unavailable ({e}), using fallback URL", file=sys.stderr)
    return FREEDICT_FALLBACK.format(name=name, ver=FREEDICT_VERSIONS[name])


def open_tei(name, tei_path=None):
    """Returns a binary file object for the dictionary's .tei file."""
    if tei_path:
        return open(tei_path, "rb")
    url = freedict_url(name)
    archive = fetch(url, os.path.basename(url))
    tf = tarfile.open(archive)
    for m in tf.getmembers():
        if m.name.endswith(f"{name}.tei"):
            return tf.extractfile(m)
    raise SystemExit(f"no {name}.tei in {archive}")


def read_freq(lang, path=None):
    path = path or fetch(FREQ_URL.format(lang=lang), f"{lang}_50k.txt")
    ranks = {}
    with open(path, encoding="utf-8") as f:
        for i, line in enumerate(f):
            w = line.split(" ")[0].strip().lower()
            if w and w not in ranks:
                ranks[w] = i + 1
            if i + 1 >= TOP_N:
                break
    return ranks


def read_lemmas(path=None):
    path = path or fetch(LEMMA_URL, "lemmatization-de.txt")
    form_to_lemmas = defaultdict(list)
    with open(path, encoding="utf-8-sig") as f:
        for line in f:
            parts = line.rstrip("\r\n").split("\t")
            if len(parts) != 2:
                continue
            lemma, form = parts[0].strip(), parts[1].strip()
            if lemma and form and lemma not in form_to_lemmas[form]:
                form_to_lemmas[form].append(lemma)
    return form_to_lemmas


def local(tag):
    return tag.rsplit("}", 1)[-1]


def text_of(el):
    return "".join(el.itertext()).strip()


BRACKETS = re.compile(r"\s*(\{[^}]*\}|\[[^\]]*\]|<[^>]*>)")
PARENS = re.compile(r"\s*\([^)]*\)")
SPACES = re.compile(r"\s+")


def clean_translation(t):
    t = BRACKETS.sub("", t)
    without = PARENS.sub("", t).strip()
    if without:
        t = without
    t = SPACES.sub(" ", t).strip(" ;,/")
    return t


DUMP_WORDS = set()


def parse_tei(fobj):
    """Yields (headwords, pos, [(translation, gender), ...]) per entry, in sense order."""
    for _, el in ET.iterparse(fobj, events=("end",)):
        if local(el.tag) != "entry":
            continue
        orths = []
        pos = ""
        for child in el.iter():
            name = local(child.tag)
            if name == "orth" and child.text:
                orths.append(child.text.strip())
        # Entry-level part of speech (not the ones inside translations).
        for gg in el:
            if local(gg.tag) == "gramGrp":
                p = gg.find(".//{*}pos")
                if p is None:
                    p = next((c for c in gg.iter() if local(c.tag) == "pos"), None)
                if p is not None and p.text:
                    pos = p.text.strip()
        if not pos:
            for form in el:
                if local(form.tag) == "form":
                    for c in form.iter():
                        if local(c.tag) == "pos" and c.text:
                            pos = c.text.strip()
        trans = []
        for cit in el.iter():
            if local(cit.tag) != "cit" or cit.get("type") not in ("trans", "translation", None):
                continue
            if cit.get("type") is None:
                continue
            quote = next((c for c in cit if local(c.tag) == "quote"), None)
            if quote is None:
                continue
            q = text_of(quote)
            gen = ""
            for c in cit.iter():
                if local(c.tag) == "gen" and c.text:
                    gen = c.text.strip()
                    break
            if q:
                trans.append((q, gen))
        if DUMP_WORDS and DUMP_WORDS.intersection(orths):
            print("DUMP", ET.tostring(el, encoding="unicode")[:1500].replace("\n", " "), file=sys.stderr)
        el.clear()
        if orths and trans:
            yield orths, pos, trans


ARTICLE = {"m": "der", "masc": "der", "f": "die", "fem": "die", "n": "das", "neut": "das", "neuter": "das"}
LEADING = re.compile(r"^(to|the|a|an|sich)\s+", re.I)
WORD = re.compile(r"[^\W\d_]+(?:['’-][^\W\d_]+)*", re.U)


def score(translation, index, pos, target_ranks):
    core = LEADING.sub("", translation)
    tokens = [t.lower() for t in WORD.findall(core)]
    if not tokens:
        return 99.0
    ranks = [target_ranks.get(t, TOP_N * 2) for t in tokens if t not in ("sb", "sth", "jdn", "jdm", "etw", "jds")]
    if not ranks:
        ranks = [TOP_N]
    s = math.log(sorted(ranks)[len(ranks) // 2] + 10)
    s += 0.9 * (len(tokens) - 1)
    s += 0.15 * min(index, 20)
    p = pos.lower()
    is_verb_form = translation.lower().startswith("to ")
    if p.startswith("v"):
        if not is_verb_form:
            s += 2.5
    elif p.startswith("n") or p.startswith("adj") or p.startswith("adv"):
        if is_verb_form:
            s += 2.0
    if len(translation) > 30:
        s += 1.5
    return s


def build(name, source_ranks, target_ranks, keep, add_article, tei_path=None):
    pool = defaultdict(list)  # headword -> [(translation, index, pos)]
    count = 0
    for orths, pos, trans in parse_tei(open_tei(name, tei_path)):
        count += 1
        for orth in orths:
            if " " in orth or len(orth) > 40:
                continue
            if not keep(orth):
                continue
            for i, (t, gen) in enumerate(trans):
                t = clean_translation(t)
                if not t or len(t) > 60:
                    continue
                if add_article and gen:
                    art = ARTICLE.get(gen.lower().strip("."))
                    if art and not t.lower().startswith(("der ", "die ", "das ")) and t[:1].isupper():
                        t = f"{art} {t}"
                pool[orth].append((t, i, pos))
    print(f"{name}: {count} entries read, {len(pool)} headwords kept", file=sys.stderr)
    out = {}
    for head, items in pool.items():
        best = {}
        for t, i, pos in items:
            sc = score(t, i, pos, target_ranks)
            key = LEADING.sub("", t).lower()
            if key not in best or sc < best[key][0]:
                best[key] = (sc, t)
        ranked = [t for _, t in sorted(best.values())][:MAX_SENSES]
        if ranked:
            out[head] = ranked
    return out


def write_tsv(path, rows):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for head in sorted(rows):
            vals = rows[head]
            if isinstance(vals, str):
                vals = [vals]
            f.write(head + "\t" + "\t".join(v.replace("\t", " ") for v in vals) + "\n")
    print(f"wrote {path} ({os.path.getsize(path) / 1e6:.2f} MB, {len(rows)} rows)", file=sys.stderr)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "dict"))
    ap.add_argument("--deu-eng-tei")
    ap.add_argument("--eng-deu-tei")
    ap.add_argument("--de-freq")
    ap.add_argument("--en-freq")
    ap.add_argument("--lemmas")
    ap.add_argument("--dump", default="", help="comma-separated headwords whose raw TEI entries are printed")
    args = ap.parse_args()
    DUMP_WORDS.update(w for w in args.dump.split(",") if w)
    os.makedirs(args.out, exist_ok=True)

    de_ranks = read_freq("de", args.de_freq)
    en_ranks = read_freq("en", args.en_freq)
    form_to_lemmas = read_lemmas(args.lemmas)

    # German headwords to keep: top-50k forms and the lemmas of those forms.
    de_keep = set(de_ranks)
    for form, lemmas in form_to_lemmas.items():
        if form.lower() in de_ranks:
            de_keep.update(l.lower() for l in lemmas)
    de_en = build("deu-eng", de_ranks, en_ranks, lambda w: w.lower() in de_keep, False, args.deu_eng_tei)

    en_keep = set(en_ranks)
    en_de = build("eng-deu", en_ranks, de_ranks, lambda w: w.lower() in en_keep, True, args.eng_deu_tei)

    heads_lower = {h.lower() for h in de_en}
    lemma_rows = {}
    for form, lemmas in form_to_lemmas.items():
        if form.lower() not in de_ranks:
            continue
        good = [l for l in lemmas if l != form and l.lower() in heads_lower]
        if good:
            lemma_rows[form] = good[:3]

    write_tsv(os.path.join(args.out, "de-en.tsv"), de_en)
    write_tsv(os.path.join(args.out, "en-de.tsv"), en_de)
    write_tsv(os.path.join(args.out, "de-lemma.tsv"), lemma_rows)


if __name__ == "__main__":
    main()
