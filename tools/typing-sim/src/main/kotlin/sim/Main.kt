package sim

import io.github.duddmeister.lumen.engine.Lexicon
import io.github.duddmeister.lumen.engine.NextWordModel
import io.github.duddmeister.lumen.engine.Shortcut
import io.github.duddmeister.lumen.engine.SuggestionEngine
import io.github.duddmeister.lumen.engine.UserHistory
import io.github.duddmeister.lumen.engine.WordPairs
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** The app's own dictionary files, loaded once and shared by every simulated phone. */
class Assets(locale: String) {
    private val root = File(System.getProperty("lumen.assets") ?: "../../app/src/main/assets")
    private fun reader(path: String) = File(root, path).bufferedReader()

    val lexicon: Lexicon = reader("dict/$locale.txt").use { Lexicon.read(it) }
    private val shortcuts: Map<String, Shortcut> = reader("dict/${locale}_shortcuts.txt").use { SuggestionEngine.readShortcuts(it) }
    private val nextWords: NextWordModel = reader("dict/${locale}_predictions.txt").use { NextWordModel.read(it) }
    private val emoji: Map<String, List<String>> = reader("emoji/keywords.txt").use { SuggestionEngine.readEmojiKeywords(it) }
    private val pairs: WordPairs = reader("dict/${locale}_bigrams.txt").use { WordPairs.read(it) }

    fun engine(history: UserHistory = UserHistory()) = SuggestionEngine(lexicon, shortcuts, nextWords, history, emoji, pairs)
}

/** One simulated phone: a keyboard with autocorrect, and the same keys with it off to see what was really typed. */
class Phone(assets: Assets, val profile: Profile, misspellings: Map<String, List<String>>, learn: Boolean, val history: UserHistory = UserHistory()) {
    val engine = assets.engine(history)
    private val ime = SimIme(engine, FakeEditor())
    private val plain = SimIme(null, FakeEditor())
    private val typist = Typist(profile, misspellings)

    init {
        // -Dsim.updateDelay=MS makes the editor slow to report back, as a busy app is: up to that long, at random.
        System.getProperty("sim.updateDelay")?.toLong()?.let { max ->
            val random = java.util.Random(11)
            ime.editor.updateDelay = { (random.nextDouble() * max).toLong() }
        }
        ime.logic.settings.learn = learn
        plain.logic.settings.learn = false
        plain.logic.settings.autoCorrect = false
    }

    var learn: Boolean
        get() = ime.logic.settings.learn
        set(value) { ime.logic.settings.learn = value }

    class Typed(val raw: String, val out: String, val taps: Int, val slips: Int, val commits: List<SimIme.Commit>, val joins: List<SimIme.Join>)

    var recording: Boolean
        get() = ime.recording
        set(value) { ime.recording = value }

    fun type(text: String, seed: Long, field: Field): Typed {
        val strokes = typist.strokes(text, seed, enter = field == Field.SEARCH)
        val raw = run(plain, strokes, field)
        val hands = Hands(ime, profile)
        ime.commits.clear()
        ime.joins.clear()
        val out = run(ime, strokes, field, hands)
        return Typed(raw, out, hands.taps, hands.slips, ime.commits.toList(), ime.joins.toList())
    }

    private fun run(ime: SimIme, strokes: List<Stroke>, field: Field, hands: Hands = Hands(ime, profile)): String {
        SimClock.get().reset()
        ime.editor.actions.clear()
        ime.start(field)
        hands.play(strokes)
        ime.finish()
        SimClock.get().advance(500)
        return ime.editor.actions.lastOrNull()?.second ?: ime.editor.text.toString()
    }
}

class Sentence(val corpus: String, val index: Int, val text: String)

private fun seed(s: Sentence, profile: Profile, trial: Int): Long =
    (s.corpus.hashCode().toLong() * 31 + s.index) * 1_000_003L + profile.name.hashCode() * 7919L + trial

/** Scores one typed sentence into [tally], and writes its words that went wrong to [detail]. */
private fun score(s: Sentence, profile: Profile, t: Phone.Typed, tally: Tally, detail: StringBuilder?, sentences: StringBuilder?) {
    val meant = words(s.text)
    val raw = words(t.raw)
    val out = words(t.out)
    tally.sentences++
    tally.words += meant.size
    tally.taps += t.taps
    tally.slips += t.slips
    tally.rawErrors += distance(meant, raw)
    val errors = distance(meant, out)
    tally.errors += errors
    if (errors == 0) tally.perfect++
    tally.strictErrors += distance(words(s.text, strict = true), words(t.out, strict = true))
    tally.looseErrors += distance(words(s.text, apostrophes = false), words(t.out, apostrophes = false))
    // Word by word: what was typed for it, and what came out.
    val typedFor = arrayOfNulls<String>(meant.size)
    var i = 0
    for (p in align(meant, raw)) if (p.meant != null) typedFor[i++] = p.got ?: ""
    i = 0
    var previous = "<s>"
    for (p in align(meant, out)) {
        if (p.meant == null) {
            detail?.append("${s.corpus}\t${profile.name}\t${s.index}\textra\t\t\t${p.got}\t$previous\n")
            continue
        }
        val typed = typedFor[i++] ?: ""
        val got = p.got ?: ""
        val kind = when {
            typed == p.meant && got == p.meant -> null
            typed == p.meant -> { tally.broken++; "broken" }
            got == p.meant -> { tally.fixed++; "fixed" }
            got == typed -> { tally.kept++; "kept" }
            else -> { tally.wrong++; "wrong" }
        }
        if (kind != null) detail?.append("${s.corpus}\t${profile.name}\t${s.index}\t$kind\t${p.meant}\t$typed\t$got\t$previous\n")
        previous = p.meant
    }
    if (errors > 0) sentences?.append("${s.corpus}\t${profile.name}\t${s.index}\n  meant: ${s.text}\n  typed: ${t.raw}\n  got:   ${t.out}\n")
}

/** What the engine was given and offered for each word of a sentence, for working out why it went wrong. */
private fun commits(s: Sentence, profile: Profile, t: Phone.Typed, out: StringBuilder) {
    for (c in t.commits) {
        val r = c.result
        out.append("${s.corpus}\t${profile.name}\t${s.index}\t${c.typed}\t${r.autoCorrection ?: ""}\t${r.typedIsWord}\t${r.sure}\t")
        out.append(c.context.takeLast(24).replace('\n', ' ')).append('\t')
        out.append(r.candidates.joinToString(" ") { "${it.text.replace(' ', '_')}:${it.kind.name[0]}:${"%.0f".format(it.score)}" }).append('\n')
    }
}

/** Every two words made one in a sentence, for telling the ones that were one from the ones that weren't. */
private fun joins(s: Sentence, profile: Profile, t: Phone.Typed, out: StringBuilder) {
    for (j in t.joins) {
        out.append("${s.corpus}\t${profile.name}\t${s.index}\t${j.first}\t${j.second}\t")
        out.append("${j.before.replace('\n', ' ')}\t${j.after.replace('\n', ' ')}\t${s.text}\n")
    }
}

private fun readSentences(name: String, file: File, limit: Int): List<Sentence> =
    file.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(limit).mapIndexed { i, t -> Sentence(name, i, t) }

private fun readMisspellings(file: File?): Map<String, List<String>> {
    if (file == null || !file.isFile) return emptyMap()
    val map = HashMap<String, MutableList<String>>()
    for (line in file.readLines()) {
        val f = line.trim().split(' ')
        if (f.size == 2) map.getOrPut(f[1]) { ArrayList() }.add(f[0])
    }
    return map
}

/**
 * What the engine makes of single words: "before words|typed;..." with each letter tapped
 * squarely on its key, or low on it (towards the space bar) after a "^".
 */
private fun probe(spec: String, locale: String) {
    val engine = Assets(locale).engine()
    val ime = SimIme(engine, FakeEditor())
    ime.start(Field.MESSAGE)
    val geometry = ime.keyGeometry()
    for (item in spec.split(';')) {
        val before = item.substringBefore('|', "")
        val typed = item.substringAfter('|')
        val word = io.github.duddmeister.lumen.engine.TypedWord()
        var low = false
        for (c in typed) {
            if (c == '^') { low = true; continue }
            val key = ime.keyFor(c.lowercaseChar())
            if (key == null) word.add(c) else word.add(c, key.bounds.centerX(), key.bounds.centerY() + if (low) 0.42f * SimIme.ROW_HEIGHT else 0f)
            low = false
        }
        val context = io.github.duddmeister.lumen.engine.TextContext.contextWords(if (before.isEmpty()) "" else "$before ")
        val r = engine.suggest(word, context, geometry, io.github.duddmeister.lumen.engine.SuggestionOptions(maxResults = 6))
        println("[$before] $word -> ${r.autoCorrection}${if (r.sure) " (sure)" else ""}${if (r.slipLike) " (slip-like)" else ""} word=${r.typedIsWord} ${r.candidates}")
    }
}

/**
 * Usage: run --args="[options] name=sentences.txt ..."
 *   --probe "before|typed;..."   show what the engine makes of single words, and stop
 *   --profiles careful,normal,fast,drift   who types (default: all four)
 *   --limit N          sentences read from each file (default 400)
 *   --trials N         times each sentence is typed, with different slips (default 1)
 *   --locale en_GB     dictionary (default en_GB)
 *   --field message|search
 *   --learn            the keyboard learns as it goes, as on a phone (default: it doesn't)
 *   --careful-caps     typists reach for shift and the apostrophe themselves
 *   --misspell P       how often a commonly misspelt word is misspelt (needs data/misspellings.txt)
 *   --month N          instead: one phone types N sentences and learns from them, and a fixed
 *                      set of sentences is scored before, during and after
 *   --out DIR          where the tables go (default build/sim)
 */
fun main(args: Array<String>) {
    var profiles = Profile.ALL
    var limit = 400
    var trials = 1
    var locale = "en_GB"
    var field = Field.MESSAGE
    var learn = false
    var lazy = true
    var misspell = 0.0
    var month = 0
    var out = File("build/sim")
    val files = ArrayList<Pair<String, File>>()
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--profiles" -> profiles = args[++i].split(',').map { Profile.named(it) }
            "--limit" -> limit = args[++i].toInt()
            "--trials" -> trials = args[++i].toInt()
            "--locale" -> locale = args[++i]
            "--field" -> field = Field.valueOf(args[++i].uppercase())
            "--learn" -> learn = true
            "--careful-caps" -> lazy = false
            "--misspell" -> misspell = args[++i].toDouble()
            "--month" -> month = args[++i].toInt()
            "--out" -> out = File(args[++i])
            "--probe" -> { probe(args[++i], locale); return }
            else -> a.split('=').let { files.add(it[0] to File(it[1])) }
        }
        i++
    }
    out.mkdirs()
    val started = System.nanoTime()
    val assets = Assets(locale)
    val misspellings = readMisspellings(File("data/misspellings.txt"))
    profiles = profiles.map { it.with(lazy = lazy, misspell = misspell) }
    val corpora = files.map { (name, file) -> name to readSentences(name, file, limit) }
    val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { r -> Thread(r).apply { isDaemon = true } }
    val report = StringBuilder()

    if (month > 0) {
        val all = corpora.flatMap { it.second }
        val probe = all.filterIndexed { k, _ -> k % 5 == 0 }.take(500)
        val rest = all.filterIndexed { k, _ -> k % 5 != 0 }
        val jobs = profiles.map { profile ->
            Callable {
                val phone = Phone(assets, profile, misspellings, learn = true)
                val lines = StringBuilder()
                fun check(label: String) {
                    phone.learn = false
                    val tally = Tally()
                    val detail = StringBuilder("corpus\tprofile\tsentence\tkind\tmeant\ttyped\tgot\tprevious\n")
                    for (s in probe) score(s, profile, phone.type(s.text, seed(s, profile, 0), field), tally, detail, null)
                    phone.learn = true
                    lines.append("%-8s %-12s %s\n".format(profile.name, label, tally))
                    File(out, "words-${profile.name}-${label.replace(' ', '-')}.tsv").writeText(detail.toString())
                }
                check("new")
                val steps = 6
                for (step in 1..steps) {
                    for (k in (step - 1) * month / steps until step * month / steps) {
                        val s = rest[k % rest.size]
                        phone.type(s.text, seed(s, profile, 1 + k / rest.size), field)
                    }
                    check("after ${step * month / steps}")
                }
                // What it took for words of its own.
                val learned = ArrayList<String>()
                phone.history.forEachWord(SuggestionEngine.LEARNED_THRESHOLD) { e ->
                    if (assets.lexicon.lookup(e.display) < 0) learned.add("${e.display}:${e.count}")
                }
                lines.append("%-8s learned %d words the dictionary lacks: %s\n".format(profile.name, learned.size, learned.sortedBy { it }.joinToString(" ")))
                // Words it has come to favour most.
                val favoured = ArrayList<Pair<String, Int>>()
                phone.history.forEachWord(1) { e ->
                    val node = assets.lexicon.lookup(e.display)
                    val boost = phone.history.boost(e.display, if (node >= 0) assets.lexicon.frequency(node) else 0)
                    if (boost > 0) favoured.add("${e.display}:${e.count}:+$boost" to boost)
                }
                lines.append("%-8s favours %d words: %s\n".format(profile.name, favoured.size, favoured.sortedByDescending { it.second }.take(60).joinToString(" ") { it.first }))
                lines.toString()
            }
        }
        for (f in pool.invokeAll(jobs)) report.append(f.get())
    } else {
        val detail = StringBuilder("corpus\tprofile\tsentence\tkind\tmeant\ttyped\tgot\tprevious\n")
        val sentences = StringBuilder()
        class Result(
            val corpus: String, val profile: Profile, val tally: Tally, val detail: StringBuilder, val sentences: StringBuilder,
            val commits: StringBuilder = StringBuilder(), val joins: StringBuilder = StringBuilder(),
        )
        val jobs = corpora.flatMap { (name, list) ->
            profiles.map { profile ->
                Callable {
                    val phone = Phone(assets, profile, misspellings, learn)
                    phone.recording = true
                    val r = Result(name, profile, Tally(), StringBuilder(), StringBuilder())
                    for (trial in 0 until trials) for (s in list) {
                        val typed = phone.type(s.text, seed(s, profile, trial), field)
                        score(s, profile, typed, r.tally, r.detail, r.sentences)
                        commits(s, profile, typed, r.commits)
                        joins(s, profile, typed, r.joins)
                    }
                    r
                }
            }
        }
        val results = pool.invokeAll(jobs).map { it.get() }
        val table = StringBuilder("corpus\tprofile\twords\ttyped_wrong\tstill_wrong\tloose\texact\tfixed\tkept\twrong\tbroken\tperfect\n")
        for (profile in profiles) {
            val total = Tally()
            for (r in results.filter { it.profile === profile }) {
                report.append("%-10s %-8s %s\n".format(r.corpus, profile.name, r.tally))
                table.append("${r.corpus}\t${profile.name}\t${r.tally.row()}\n")
                total.add(r.tally)
            }
            report.append("%-10s %-8s %s\n\n".format("ALL", profile.name, total))
            table.append("ALL\t${profile.name}\t${total.row()}\n")
        }
        val all = Tally()
        val commits = StringBuilder("corpus\tprofile\tsentence\ttyped\tauto\tword\tsure\tbefore\tcandidates\n")
        val joins = StringBuilder("corpus\tprofile\tsentence\tfirst\tsecond\tbefore\tafter\tmeant\n")
        for (r in results) { all.add(r.tally); detail.append(r.detail); sentences.append(r.sentences); commits.append(r.commits); joins.append(r.joins) }
        File(out, "commits.tsv").writeText(commits.toString())
        File(out, "joins.tsv").writeText(joins.toString())
        report.append("%-10s %-8s %s\n".format("ALL", "all", all))
        table.append("ALL\tall\t${all.row()}\n")
        File(out, "words.tsv").writeText(detail.toString())
        File(out, "sentences.txt").writeText(sentences.toString())
        File(out, "summary.tsv").writeText(table.toString())
    }
    pool.shutdown()
    report.append("(%.0f s)\n".format((System.nanoTime() - started) / 1e9))
    File(out, "report.txt").writeText(report.toString())
    print(report)
}
