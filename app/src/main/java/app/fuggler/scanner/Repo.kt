package app.fuggler.scanner

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

enum class AddResult { ADDED, DUPLICATE, NO_CODES, BAD_EAN }

class Repo(private val ctx: Context, db: AppDb) {
    val dao = db.dao()

    private fun imgDir() = File(ctx.filesDir, "img").apply { mkdirs() }
    fun newImageFile(prefix: String = "scan") = File(imgDir(), "${prefix}_${System.currentTimeMillis()}.jpg")

    suspend fun importUri(uri: Uri): File = withContext(Dispatchers.IO) {
        val f = newImageFile()
        ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        f
    }

    fun saveBitmap(bmp: Bitmap): String {
        val f = newImageFile("toy")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return f.path
    }

    suspend fun analyzeCodes(codes: List<Code>): Analysis {
        val packs = dao.packsOnce()
        val toys = dao.toysOnce().associateBy { it.id }
        val series = dao.seriesOnce().associateBy { it.id }
        return Analyzer.analyze(codes, packs, toys, series)
    }

    suspend fun createScan(photo: String?, codes: List<Code>, raw: String): Long {
        val a = analyzeCodes(codes)
        val top = if (a.level == Level.TOY) a.candidates.firstOrNull()?.takeIf { it.probability >= 0.6 }?.toy?.id else null
        return dao.insertScan(ScanEntity(photo = photo, codes = encodeCodes(codes), rawText = raw, topToyId = top))
    }

    /** Защита от мусора: пустые наборы, EAN с неверной контрольной цифрой и точные дубликаты отклоняются. */
    suspend fun addPack(toyId: Long, codes: List<Code>, photo: String?, source: String = "user"): AddResult {
        val clean = codes.map { Code(it.kind, normCode(it.value)) }.filter { it.value.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return AddResult.NO_CODES
        if (clean.any { it.kind == "EAN" && !Extractor.eanValid(it.value) }) return AddResult.BAD_EAN
        val key = clean.map { "${it.kind}:${it.value}" }.toSet()
        val dup = dao.packsOnce().any { it.toyId == toyId && decodeCodes(it.codes).map { c -> "${c.kind}:${c.value}" }.toSet() == key }
        if (dup) return AddResult.DUPLICATE
        dao.insertPack(PackEntity(toyId = toyId, codes = encodeCodes(clean), photo = photo, source = source))
        return AddResult.ADDED
    }

    suspend fun ensureSeries(name: String, remoteId: String? = null): Long {
        val n = name.trim()
        dao.seriesByName(n)?.let { return it.id }
        return dao.insertSeries(SeriesEntity(name = n, remoteId = remoteId))
    }

    suspend fun ensureToy(name: String, seriesId: Long?, photo: String?): Long {
        val n = name.trim()
        val ex = dao.toyByName(n)
        if (ex != null) {
            if (ex.photo == null && photo != null) dao.updateToy(ex.copy(photo = photo))
            return ex.id
        }
        return dao.insertToy(ToyEntity(name = n, seriesId = seriesId, photo = photo))
    }

    /** Обновление базы с сервера/GitHub: статический JSON, см. README (формат version=1). */
    suspend fun sync(url: String): Int = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 30000 }
        val text = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
        val root = JSONObject(text)
        var count = 0
        val sArr = root.optJSONArray("series") ?: JSONArray()
        val sMap = HashMap<String, Long>()
        for (i in 0 until sArr.length()) {
            val o = sArr.getJSONObject(i)
            val rid = o.getString("id"); val name = o.getString("name")
            val ex = dao.seriesByRemote(rid)
            val id = if (ex == null) dao.insertSeries(SeriesEntity(name = name, remoteId = rid))
            else { dao.updateSeries(ex.copy(name = name)); ex.id }
            sMap[rid] = id; count++
        }
        val tArr = root.optJSONArray("toys") ?: JSONArray()
        val tMap = HashMap<String, Long>()
        for (i in 0 until tArr.length()) {
            val o = tArr.getJSONObject(i)
            val rid = o.getString("id"); val name = o.getString("name")
            val sid = o.optString("series", "").takeIf { it.isNotEmpty() }?.let { sMap[it] ?: dao.seriesByRemote(it)?.id }
            val photo = o.optString("photo", "").takeIf { it.isNotEmpty() }
            val ex = dao.toyByRemote(rid)
            val id = if (ex == null) dao.insertToy(ToyEntity(name = name, seriesId = sid, photo = photo, remoteId = rid))
            else { dao.updateToy(ex.copy(name = name, seriesId = sid, photo = photo ?: ex.photo)); ex.id }
            tMap[rid] = id; count++
        }
        val pArr = root.optJSONArray("packs") ?: JSONArray()
        for (i in 0 until pArr.length()) {
            val o = pArr.getJSONObject(i)
            val toyId = tMap[o.getString("toy")] ?: dao.toyByRemote(o.getString("toy"))?.id ?: continue
            val ca = o.getJSONArray("codes")
            val codes = (0 until ca.length()).map { ca.getString(it) }.mapNotNull {
                val k = it.indexOf(':'); if (k <= 0) null else Code(it.substring(0, k).uppercase(), it.substring(k + 1))
            }
            addPack(toyId, codes, null, "remote"); count++
        }
        count
    }

    /** Экспорт подтверждённых пользователем упаковок в формате, который понимает sync(). */
    suspend fun exportJson(): String {
        val toys = dao.toysOnce(); val series = dao.seriesOnce()
        val root = JSONObject()
        root.put("version", 1)
        root.put("series", JSONArray().apply {
            series.forEach { put(JSONObject().put("id", it.remoteId ?: "s${it.id}").put("name", it.name)) }
        })
        val sRid = series.associate { it.id to (it.remoteId ?: "s${it.id}") }
        root.put("toys", JSONArray().apply {
            toys.forEach {
                put(JSONObject().put("id", it.remoteId ?: "t${it.id}").put("name", it.name)
                    .put("series", it.seriesId?.let { s -> sRid[s] } ?: "")
                    .put("photo", it.photo?.takeIf { p -> p.startsWith("http") } ?: ""))
            }
        })
        val tRid = toys.associate { it.id to (it.remoteId ?: "t${it.id}") }
        root.put("packs", JSONArray().apply {
            dao.packsOnce().filter { it.source == "user" }.forEach { p ->
                put(JSONObject().put("toy", tRid[p.toyId] ?: "").put("codes", JSONArray(decodeCodes(p.codes).map { "${it.kind}:${it.value}" })))
            }
        })
        return root.toString(2)
    }
}
