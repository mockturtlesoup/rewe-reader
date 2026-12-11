package io.github.mockturtlesoup.rewereader.core.dict

/** Suffix rules plus common irregular forms: went → go, children → child. */
object EnglishLemmatizer {

    private val IRREGULAR: Map<String, String> = buildMap {
        val verbs = """
            be was were been being am is are|have had has|do did done does|go went gone goes|say said|get got gotten|make made|
            know knew known|think thought|take took taken|see saw seen|come came|give gave given|find found|tell told|
            feel felt|become became|leave left|put put|mean meant|keep kept|let let|begin began begun|seem seemed|
            show showed shown|hear heard|run ran|hold held|bring brought|write wrote written|stand stood|sit sat|
            lose lost|pay paid|meet met|lead led|understand understood|speak spoke spoken|read read|spend spent|
            grow grew grown|win won|teach taught|buy bought|send sent|fall fell fallen|build built|cut cut|
            eat ate eaten|drink drank drunk|sleep slept|drive drove driven|fly flew flown|forget forgot forgotten|
            break broke broken|choose chose chosen|wear wore worn|throw threw thrown|catch caught|draw drew drawn|
            rise rose risen|ride rode ridden|shake shook shaken|sing sang sung|swim swam swum|lie lay lain|lay laid|
            hide hid hidden|bite bit bitten|freeze froze frozen|steal stole stolen|strike struck|fight fought|
            seek sought|sell sold|shoot shot|shut shut|sink sank sunk|spread spread|feed fed|hang hung|hit hit|
            hurt hurt|light lit|set set|wake woke woken|bear bore borne|beat beat beaten|bend bent|bind bound|
            blow blew blown|burn burnt|deal dealt|dig dug|dream dreamt|forgive forgave forgiven|lend lent|
            mistake mistook mistaken|ring rang rung|shine shone|slide slid|spin spun|split split|stick stuck|
            sting stung|swear swore sworn|sweep swept|swing swung|tear tore torn|weep wept|wind wound
        """.trimIndent().replace("\n", "").split('|')
        for (group in verbs) {
            val forms = group.trim().split(' ').filter { it.isNotEmpty() }
            if (forms.isEmpty()) continue
            for (f in forms.drop(1)) putIfAbsent(f, forms[0])
        }
        val nouns = "children child|men man|women woman|feet foot|teeth tooth|mice mouse|geese goose|people person|" +
            "lives life|wives wife|knives knife|leaves leaf|wolves wolf|halves half|shelves shelf|selves self|" +
            "better good|best good|worse bad|worst bad|further far|farther far|less little|least little|more much|most much"
        for (pair in nouns.split('|')) {
            val (a, b) = pair.split(' ')
            putIfAbsent(a, b)
        }
    }

    fun candidates(word: String): List<String> {
        val w = word.lowercase()
        val out = LinkedHashSet<String>()
        IRREGULAR[w]?.let(out::add)
        fun undouble(s: String) = if (s.length >= 3 && s[s.length - 1] == s[s.length - 2] && s.last() !in "aeiouls") s.dropLast(1) else null
        when {
            w.endsWith("ies") && w.length > 4 -> { out += w.dropLast(3) + "y" }
            w.endsWith("ied") && w.length > 4 -> { out += w.dropLast(3) + "y" }
            w.endsWith("ing") && w.length > 4 -> {
                val stem = w.dropLast(3)
                out += stem; out += stem + "e"; undouble(stem)?.let(out::add)
                if (stem.endsWith("y")) out += stem.dropLast(1) + "ie"
            }
            w.endsWith("ed") && w.length > 3 -> {
                val stem = w.dropLast(2)
                out += stem; out += w.dropLast(1); undouble(stem)?.let(out::add)
            }
            w.endsWith("es") && w.length > 3 -> { out += w.dropLast(2); out += w.dropLast(1) }
            w.endsWith("s") && !w.endsWith("ss") && w.length > 3 -> out += w.dropLast(1)
        }
        if (w.endsWith("est") && w.length > 5) { val s = w.dropLast(3); out += s; out += s + "e"; undouble(s)?.let(out::add); if (s.endsWith("i")) out += s.dropLast(1) + "y" }
        if (w.endsWith("er") && w.length > 4) { val s = w.dropLast(2); out += s; out += s + "e"; undouble(s)?.let(out::add); if (s.endsWith("i")) out += s.dropLast(1) + "y" }
        if (w.endsWith("ly") && w.length > 4) { out += w.dropLast(2); if (w.endsWith("ily")) out += w.dropLast(3) + "y" }
        if (w.endsWith("n't")) out += w.dropLast(3)
        out.remove(w)
        return out.toList()
    }
}
