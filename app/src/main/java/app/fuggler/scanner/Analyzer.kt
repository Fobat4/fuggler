package app.fuggler.scanner

/** Одно свидетельство: какой признак кода совпал и сколько подтверждённых упаковок его имеют. */
data class Ev(val kind: String, val type: String, val n: Int, val value: String, val total: Int, val forToy: Int)
data class Candidate(val toy: ToyEntity, val series: SeriesEntity?, val probability: Double, val evidence: List<Ev>)

sealed class Note {
    object NoData : Note()
    object NoMatch : Note()
    object SeriesOnly : Note()
    object Ambiguous : Note()
    data class FewData(val packs: Int) : Note()
    data class Split(val code: String, val toys: List<String>) : Note()
}

enum class Level { TOY, SERIES, NONE }
data class Analysis(
    val candidates: List<Candidate>, val level: Level, val notes: List<Note>,
    val matchedPacks: Int, val seriesName: String?
)

data class CodeDiff(val kind: String, val a: String?, val b: String?, val prefix: Int, val suffix: Int)

/**
 * Алгоритм не предполагает заранее смысла цифр. Из подтверждённых упаковок строится индекс признаков
 * (код целиком, первые/последние N символов, EAN без контрольной цифры). Признак-шаблон учитывается,
 * только если на данных он реально различает игрушки (чистота >= 85%, >= 4 упаковок в группах >= 2 шт.,
 * >= 2 разных игрушки). Иначе работает только точное совпадение кода. Вероятность = доля голосов
 * подтверждённых упаковок, взвешенная n/(n+1) (мало данных — меньший вес).
 */
object Analyzer {
    private data class Feat(val kind: String, val type: String, val n: Int) {
        val key get() = "$kind|$type|$n"
    }

    private fun feats(c: Code): List<Pair<Feat, String>> {
        val v = c.value
        val o = ArrayList<Pair<Feat, String>>()
        o += Feat(c.kind, "full", 0) to v
        for (n in 1..4) if (v.length > n) o += Feat(c.kind, "suf", n) to v.takeLast(n)
        for (n in intArrayOf(2, 3, 4, 6)) if (v.length > n) o += Feat(c.kind, "pre", n) to v.take(n)
        if (c.kind == "EAN" && v.length >= 8) {
            val b = v.dropLast(1)
            for (n in 2..3) o += Feat(c.kind, "bsuf", n) to b.takeLast(n)
        }
        return o
    }

    fun analyze(
        query: List<Code>, packs: List<PackEntity>,
        toys: Map<Long, ToyEntity>, series: Map<Long, SeriesEntity>
    ): Analysis {
        if (packs.isEmpty()) return Analysis(emptyList(), Level.NONE, listOf(Note.NoData), 0, null)
        val parsed = packs.map { it to decodeCodes(it.codes) }
        val idx = HashMap<String, HashMap<String, HashMap<Long, Int>>>()
        for ((p, cs) in parsed) for (c in cs) for ((f, v) in feats(c)) {
            val m = idx.getOrPut(f.key) { HashMap() }.getOrPut(v) { HashMap() }
            m[p.toyId] = (m[p.toyId] ?: 0) + 1
        }
        val qCache = HashMap<String, Double>()
        fun quality(key: String): Double = qCache.getOrPut(key) {
            val groups = idx[key] ?: return@getOrPut 0.0
            var support = 0; var maxSum = 0
            val toySet = HashSet<Long>()
            for (g in groups.values) {
                val n = g.values.sum()
                if (n >= 2) { support += n; maxSum += g.values.max(); toySet += g.keys }
            }
            if (support < 4 || toySet.size < 2) 0.0
            else (maxSum.toDouble() / support).let { if (it >= 0.85) it else 0.0 }
        }

        val score = HashMap<Long, Double>()
        val ev = HashMap<Long, MutableList<Ev>>()
        val notes = ArrayList<Note>()
        val chosen = HashSet<Pair<String, String>>()

        for (c in query) {
            var best: Triple<Feat, String, Double>? = null
            var bestS = -1.0
            for ((f, v) in feats(c)) {
                val g = idx[f.key]?.get(v) ?: continue
                val n = g.values.sum()
                val w = if (f.type == "full") n / (n + 1.0) else {
                    val q = quality(f.key)
                    if (q <= 0.0) continue
                    q * n / (n + 1.0)
                }
                val s = w * g.values.max() / n.toDouble()
                if (s > bestS) { bestS = s; best = Triple(f, v, w) }
            }
            val b = best ?: continue
            val (f, v, w) = b
            val g = idx[f.key]!![v]!!
            val n = g.values.sum()
            chosen += f.key to v
            for ((t, cnt) in g) {
                score[t] = (score[t] ?: 0.0) + w * cnt / n
                ev.getOrPut(t) { ArrayList() }.add(Ev(c.kind, f.type, f.n, v, n, cnt))
            }
            if (f.type == "full" && g.size >= 2) {
                notes += Note.Split("${c.kind} $v", g.keys.mapNotNull { toys[it]?.name })
            }
        }
        if (score.isEmpty()) return Analysis(emptyList(), Level.NONE, listOf(Note.NoMatch), 0, null)

        val matched = parsed.count { (_, cs) -> cs.any { c -> feats(c).any { (f, v) -> (f.key to v) in chosen } } }
        val total = score.values.sum()
        val cands = score.entries.sortedByDescending { it.value }.take(5).mapNotNull { (t, s) ->
            val toy = toys[t] ?: return@mapNotNull null
            Candidate(toy, toy.seriesId?.let { series[it] }, s / total, ev[t] ?: emptyList())
        }
        val sScore = HashMap<Long, Double>()
        for ((t, s) in score) { val sid = toys[t]?.seriesId ?: continue; sScore[sid] = (sScore[sid] ?: 0.0) + s }
        val topS = sScore.maxByOrNull { it.value }
        val sShare = topS?.let { it.value / total } ?: 0.0
        val topP = cands.firstOrNull()?.probability ?: 0.0

        val level: Level
        var seriesName: String? = null
        if (topP >= 0.6) level = Level.TOY
        else if (sShare >= 0.8) {
            level = Level.SERIES
            seriesName = topS?.let { series[it.key]?.name }
            notes += Note.SeriesOnly
        } else { level = Level.TOY; notes += Note.Ambiguous }
        if (matched < 3) notes += Note.FewData(matched)
        return Analysis(cands, level, notes.distinct(), matched, seriesName)
    }

    /** Сравнение кодов двух упаковок по типам: совпадение, общее начало и конец. */
    fun compare(a: List<Code>, b: List<Code>): List<CodeDiff> {
        val out = ArrayList<CodeDiff>()
        for (k in (a.map { it.kind } + b.map { it.kind }).distinct()) {
            val av = a.filter { it.kind == k }.map { it.value }
            val bv = b.filter { it.kind == k }.map { it.value }
            for (i in 0 until maxOf(av.size, bv.size)) {
                val x = av.getOrNull(i); val y = bv.getOrNull(i)
                var pre = 0; var suf = 0
                if (x != null && y != null) {
                    while (pre < x.length && pre < y.length && x[pre] == y[pre]) pre++
                    while (suf < x.length - pre && suf < y.length - pre && x[x.length - 1 - suf] == y[y.length - 1 - suf]) suf++
                }
                out += CodeDiff(k, x, y, pre, suf)
            }
        }
        return out
    }
}
