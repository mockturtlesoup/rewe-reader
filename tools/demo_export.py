#!/usr/bin/env python3
"""Exports data for the in-browser demo: the sample book's text and, for every word form in it,
what the app's popup would show. The lookup mirrors core/.../dict/Dictionary.kt (German side).

Usage: demo_export.py book.txt dict_dir out.json
Prints the result gzip+base64 between DEMO-BEGIN / DEMO-END so it can be read from CI logs.
"""
import base64
import gzip
import json
import sys
import unicodedata


def load(dict_dir):
    entries = {}
    with open(f"{dict_dir}/de-en.tsv", encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            p = line.split("\t")
            if len(p) < 2:
                continue
            entries.setdefault(p[0].lower(), []).append((p[0], [t for t in p[1:] if t]))
    lemmas = {}
    with open(f"{dict_dir}/de-lemma.tsv", encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) >= 2:
                lemmas[p[0]] = p[1:]
    return entries, lemmas


def cap(s):
    return s[:1].upper() + s[1:]


class Dict:
    def __init__(self, entries, lemmas):
        self.entries, self.lemmas = entries, lemmas

    def find(self, w):
        lst = self.entries.get(w.lower())
        if not lst:
            return None
        for h, t in lst:
            if h == w:
                return (h, t, [])
        for h, t in lst:
            if h == w.lower():
                return (h, t, [])
        return (lst[0][0], lst[0][1], [])

    def suffix(self, word):
        w = word.lower()
        out = []
        for suf in ["en", "er", "es", "em", "e", "n", "s", "st", "t", "et", "te", "ten", "test", "tet"]:
            if len(w) > len(suf) + 2 and w.endswith(suf):
                stem = w[: -len(suf)]
                out += [stem, stem + "en", stem + "n"]
        if word[:1].isupper():
            return [cap(x) for x in out] + out
        return out

    def candidates(self, word):
        out = []
        for key in (word, word.lower(), cap(word.lower())):
            out += self.lemmas.get(key, [])
        out += self.suffix(word)
        seen, res = set(), []
        for c in out:
            if c not in seen and c != word:
                seen.add(c)
                res.append(c)
        return res

    def direct(self, w):
        r = self.find(w)
        if r:
            return r
        for l in self.candidates(w):
            r = self.find(l)
            if r:
                return r
        return None

    def heads(self, head):
        out = [head]
        if head.endswith("s") and len(head) > 3: out.append(head[:-1])
        if head.endswith("es") and len(head) > 4: out.append(head[:-2])
        if head.endswith("n") and len(head) > 3: out.append(head[:-1])
        if head.endswith("en") and len(head) > 4: out.append(head[:-2])
        if head.endswith("er") and len(head) > 4: out.append(head[:-2])
        out += [head + "e", head + "en"]
        return out

    def split(self, word):
        if len(word) < 7:
            return None
        lower = word.lower()
        for i in range(3, len(lower) - 3):
            tr = lower[i:]
            tail = self.direct(cap(tr)) or self.direct(tr)
            if not tail:
                continue
            head = None
            for h in self.heads(lower[:i]):
                head = self.direct(cap(h)) or self.direct(h)
                if head:
                    break
            if not head:
                continue
            return (word, [head[1][0] + " " + tail[1][0]], [head, tail])
        return None

    def lookup(self, raw):
        w = normalize(raw)
        if not w:
            return None
        r = self.direct(w)
        if r:
            return r
        if "-" in w:
            r = self.direct(w.replace("-", "")) or self.direct(w.rsplit("-", 1)[1])
            if r:
                return r
        return self.split(w)


def normalize(raw):
    s = unicodedata.normalize("NFC", raw).replace("’", "'").replace("‐", "-")
    while s and not s[0].isalnum():
        s = s[1:]
    while s and not s[-1].isalnum():
        s = s[:-1]
    if s.endswith("'s"):
        s = s[:-2]
    return s


def display(r):
    if r[2]:
        return " + ".join(p[1][0] for p in r[2])
    return ", ".join(r[1][:3])


def tokens(text):
    i, n = 0, len(text)
    joiners = "'’-‐"
    while i < n:
        if text[i].isalnum():
            e = i + 1
            while e < n and (text[e].isalnum() or (text[e] in joiners and e + 1 < n and text[e + 1].isalnum())):
                e += 1
            yield text[i:e]
            i = e
        else:
            i += 1


def main():
    book, dict_dir, out = sys.argv[1:4]
    raw = open(book, encoding="utf-8-sig").read().replace("\r\n", "\n")
    s = raw.find("*** START")
    e = raw.find("*** END")
    if s >= 0:
        raw = raw[raw.find("\n", s) + 1 : e if e > 0 else None]
    d = Dict(*load(dict_dir))
    words = {}
    misses = 0
    for t in sorted(set(tokens(raw))):
        r = d.lookup(t)
        if r:
            words[t] = display(r)
        else:
            misses += 1
    data = {"text": raw, "words": words}
    js = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    open(out, "w", encoding="utf-8").write(js)
    print(f"{len(words)} forms found, {misses} misses", file=sys.stderr)
    b = base64.b64encode(gzip.compress(js.encode("utf-8"), 9)).decode()
    print("DEMO-BEGIN")
    for i in range(0, len(b), 4000):
        print(b[i : i + 4000])
    print("DEMO-END")


if __name__ == "__main__":
    main()
