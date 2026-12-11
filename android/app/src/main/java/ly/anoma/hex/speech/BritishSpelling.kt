package ly.anoma.hex.speech

import java.util.Locale

/** Labs › Output › British spelling: English dictations are written with British spellings, "color" as "colour" and
 * "realize" as "realise". The speech models mostly write American spelling and nothing else changes it.
 *
 * Only whole words from fixed lists change, never a pattern alone: "-ize" would turn "size" into "sise", "-or"
 * would turn "doctor" into "doctour". Each family lists only the endings that keep the British spelling
 * ("humorous" and "vigorous" are British too, so the -our words never take "-ous"). Words whose British spelling
 * depends on their meaning stay as they are: "meter" (a gas meter), "license" (the verb), "practice", "program",
 * "check", "tire", "story", "curb", "draft". A custom vocabulary term is never respelled. Words are respelled, never
 * replaced: "television" stays "television". */
internal object BritishSpelling {
    /** -or to -our. Endings that drop the u in British English ("humorous", "honorary", "laborious") aren't listed. */
    private val our = listOf("arbor", "ardor", "armor", "behavior", "candor", "clamor", "color", "demeanor", "dishonor",
        "endeavor", "favor", "fervor", "flavor", "harbor", "honor", "humor", "labor", "misbehavior", "multicolor",
        "neighbor", "odor", "parlor", "rancor", "rumor", "savior", "splendor", "tumor", "unfavor", "valor", "vapor",
        "vigor", "watercolor")
    private val ourEndings = listOf("", "s", "ed", "ing", "ings", "ful", "fully", "able", "ably", "ite", "ites", "er",
        "ers", "hood", "hoods", "less")
    /** "behavioural", but "humoral" (the medical word) stays, so only these take -al. */
    private val ourAl = listOf("behavior", "misbehavior")

    /** -ize to -ise, written as the stem before "ize". "size", "prize", "seize" and "capsize" aren't here. */
    private val ise = listOf("agon", "antagon", "apolog", "author", "bapt", "capital", "categor",
        "central", "character", "civil", "colon", "critic", "custom", "demoral", "dramat", "emphas", "empath",
        "energ", "equal", "familiar", "fantas", "fertil", "final", "formal", "general", "global", "harmon",
        "hospital", "hypnot", "ideal", "immun", "item", "jeopard", "legal", "local", "material", "maxim", "memor",
        "minim", "mobil", "modern", "moistur", "monopol", "neutral", "normal", "optim", "organ", "ostrac",
        "pasteur", "patron", "penal", "personal", "plagiar", "polar", "popular", "pressur", "priorit", "privat",
        "public", "random", "rational", "real", "recogn", "reorgan", "revolution", "sanit", "scrutin", "sensit",
        "social", "special", "stabil", "standard", "steril", "stigmat", "subsid", "summar", "symbol", "sympath",
        "synchron", "tantal", "terror", "theor", "traumat", "trivial", "urban", "util", "vandal", "vapor", "verbal",
        "victim", "visual", "western")
    private val iseEndings = listOf("ize" to "ise", "izes" to "ises", "ized" to "ised", "izing" to "ising",
        "ization" to "isation", "izations" to "isations", "izer" to "iser", "izers" to "isers")

    /** -yze to -yse. */
    private val yse = listOf("anal", "breathal", "catal", "electrol", "paral")
    private val yseEndings = listOf("yze" to "yse", "yzes" to "yses", "yzed" to "ysed", "yzing" to "ysing",
        "yzer" to "yser", "yzers" to "ysers")

    /** Every other respelling, each form listed. */
    private val words = listOf(
        // -er to -re
        "center" to "centre", "centers" to "centres", "centered" to "centred", "centering" to "centring",
        "centerpiece" to "centrepiece", "theater" to "theatre", "theaters" to "theatres", "fiber" to "fibre",
        "fibers" to "fibres", "liter" to "litre", "liters" to "litres", "kilometer" to "kilometre",
        "kilometers" to "kilometres", "centimeter" to "centimetre", "centimeters" to "centimetres",
        "millimeter" to "millimetre", "millimeters" to "millimetres", "somber" to "sombre", "meager" to "meagre",
        "specter" to "spectre", "saber" to "sabre", "caliber" to "calibre", "luster" to "lustre",
        "maneuver" to "manoeuvre", "maneuvers" to "manoeuvres", "maneuvered" to "manoeuvred",
        "maneuvering" to "manoeuvring",
        // -ense to -ence
        "defense" to "defence", "defenses" to "defences", "defenseless" to "defenceless", "offense" to "offence",
        "offenses" to "offences", "pretense" to "pretence",
        // -og to -ogue
        "catalog" to "catalogue", "catalogs" to "catalogues", "cataloged" to "catalogued",
        "cataloging" to "cataloguing", "dialog" to "dialogue", "dialogs" to "dialogues", "analog" to "analogue",
        "monolog" to "monologue",
        // A doubled l
        "traveled" to "travelled", "traveling" to "travelling", "traveler" to "traveller", "travelers" to "travellers",
        "canceled" to "cancelled", "canceling" to "cancelling", "labeled" to "labelled", "labeling" to "labelling",
        "modeled" to "modelled", "modeling" to "modelling", "fueled" to "fuelled", "fueling" to "fuelling",
        "leveled" to "levelled", "leveling" to "levelling", "signaled" to "signalled", "signaling" to "signalling",
        "totaled" to "totalled", "totaling" to "totalling", "dialed" to "dialled", "dialing" to "dialling",
        "channeled" to "channelled", "channeling" to "channelling", "quarreled" to "quarrelled",
        "quarreling" to "quarrelling", "counselor" to "counsellor", "counselors" to "counsellors",
        "jewelry" to "jewellery", "marvelous" to "marvellous", "woolen" to "woollen",
        // A single l
        "enroll" to "enrol", "enrolls" to "enrols", "enrollment" to "enrolment", "fulfill" to "fulfil",
        "fulfills" to "fulfils", "fulfillment" to "fulfilment", "installment" to "instalment",
        "installments" to "instalments", "skillful" to "skilful", "skillfully" to "skilfully", "willful" to "wilful",
        // Other words
        "gray" to "grey", "grays" to "greys", "mom" to "mum", "moms" to "mums", "mommy" to "mummy",
        "aluminum" to "aluminium", "airplane" to "aeroplane", "airplanes" to "aeroplanes", "pajamas" to "pyjamas",
        "mustache" to "moustache", "mustaches" to "moustaches", "cozy" to "cosy", "cozier" to "cosier",
        "plow" to "plough", "plows" to "ploughs", "donut" to "doughnut", "donuts" to "doughnuts",
        "yogurt" to "yoghurt", "omelet" to "omelette", "omelets" to "omelettes", "mold" to "mould",
        "molds" to "moulds", "moldy" to "mouldy", "molded" to "moulded", "smolder" to "smoulder",
        "skeptic" to "sceptic", "skeptics" to "sceptics", "skeptical" to "sceptical", "artifact" to "artefact",
        "artifacts" to "artefacts", "sulfur" to "sulphur", "aging" to "ageing", "judgment" to "judgement",
        "judgments" to "judgements", "acknowledgment" to "acknowledgement", "pediatric" to "paediatric",
        "pediatrician" to "paediatrician", "orthopedic" to "orthopaedic", "anemia" to "anaemia",
        "anesthetic" to "anaesthetic", "diarrhea" to "diarrhoea", "estrogen" to "oestrogen", "fetus" to "foetus",
        "leukemia" to "leukaemia", "hemorrhage" to "haemorrhage", "gynecologist" to "gynaecologist",
    )

    /** American spelling, lowercase, to British. */
    val respellings: Map<String, String> = buildMap {
        for (stem in our) {
            val british = stem.dropLast(2) + "our"
            for (ending in ourEndings) put(stem + ending, british + ending)
        }
        for (stem in ourAl) for (ending in listOf("al", "ally")) put(stem + ending, stem.dropLast(2) + "our" + ending)
        for (stem in ise) for ((us, uk) in iseEndings) put(stem + us, stem + uk)
        for (stem in yse) for ((us, uk) in yseEndings) put(stem + us, stem + uk)
        putAll(words)
    }

    private val word = Regex("(?<![\\p{L}\\p{N}'’])\\p{L}+(?![\\p{L}\\p{N}])")

    /** [text] with British spellings, keeping each word's capitals ("Color" is "Colour", "COLOR" "COLOUR"). The
     * [vocabulary] terms are kept as they are, whatever their case. */
    fun apply(text: String, vocabulary: List<String> = emptyList()): String {
        val kept = vocabulary.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        return word.replace(text) { match ->
            val found = match.value
            val lower = found.lowercase(Locale.ROOT)
            val british = respellings[lower]
            when {
                british == null || lower in kept -> found
                found.length > 1 && found == found.uppercase(Locale.ROOT) -> british.uppercase(Locale.ROOT)
                found[0].isUpperCase() -> british.replaceFirstChar { it.titlecase(Locale.ROOT) }
                else -> british
            }
        }
    }
}
