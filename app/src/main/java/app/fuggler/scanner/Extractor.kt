package app.fuggler.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

data class Extracted(val codes: List<Code>, val rawText: String)

/** OCR + штрихкоды. Фото обрабатывается целиком и 4 перекрывающимися фрагментами, чтобы поймать мелкую печать. */
object Extractor {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val scanner by lazy {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
        )
    }

    private val rLot = Regex("""\b(?:LOT|L0T|ПАРТИЯ|ПАРТІЯ|ПАРТ)\s*(?:NO\.?|№|#)?\s*[:.\-]?\s*([A-Z0-9][A-Z0-9\-/.]{2,})""")
    private val rBatch = Regex("""\b(?:BATCH|B/N)\s*(?:NO\.?|№|#)?\s*[:.\-]?\s*([A-Z0-9][A-Z0-9\-/.]{2,})""")
    private val rSku = Regex("""\b(?:SKU|ART\.?|ARTICLE|ITEM|MODEL|REF\.?|АРТ\.?|АРТИКУЛ)\s*(?:NO\.?|№|#)?\s*[:.\-]?\s*([A-Z0-9][A-Z0-9\-/.]{2,})""")
    private val rTok = Regex("""[A-Z0-9][A-Z0-9\-/]{3,}""")
    private val rDigits = Regex("""\d{8,14}""")
    private val rYear = Regex("""^(19|20)\d{2}$""")

    fun eanValid(s: String): Boolean {
        if (s.length !in intArrayOf(8, 12, 13, 14) || !s.all { it.isDigit() }) return false
        val d = s.map { it - '0' }
        var sum = 0
        for ((i, v) in d.dropLast(1).reversed().withIndex()) sum += v * (if (i % 2 == 0) 3 else 1)
        return (10 - sum % 10) % 10 == d.last()
    }

    suspend fun run(file: File): Extracted = withContext(Dispatchers.Default) {
        val bmp = loadBitmap(file)
        val regions = listOf(
            floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(0f, 0f, .6f, .6f), floatArrayOf(.4f, 0f, .6f, .6f),
            floatArrayOf(0f, .4f, .6f, .6f), floatArrayOf(.4f, .4f, .6f, .6f)
        )
        val texts = ArrayList<String>()
        val barcodes = ArrayList<Barcode>()
        for (r in regions) {
            val crop = if (r[2] == 1f) bmp else Bitmap.createBitmap(
                bmp, (bmp.width * r[0]).toInt(), (bmp.height * r[1]).toInt(),
                (bmp.width * r[2]).toInt(), (bmp.height * r[3]).toInt()
            )
            val img = InputImage.fromBitmap(crop, 0)
            runCatching { texts += recognizer.process(img).await().text }
            runCatching { barcodes += scanner.process(img).await() }
        }
        val raw = texts.joinToString("\n")
        Extracted(parse(raw, barcodes), raw)
    }

    private fun loadBitmap(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3072) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("decode failed")
        val deg = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        return if (deg == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
    }

    fun parse(text: String, barcodes: List<Barcode>): List<Code> {
        val out = LinkedHashSet<Code>()
        for (b in barcodes) {
            val raw = b.rawValue?.let { normCode(it) } ?: continue
            when (b.format) {
                Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E -> out += Code("EAN", raw)
                else -> out += Code("BARCODE", raw)
            }
        }
        val upper = text.uppercase()
        for (line in upper.lines()) {
            val digitsOnly = line.filter { it.isDigit() }
            if (eanValid(digitsOnly)) out += Code("EAN", digitsOnly)
            rDigits.findAll(line).forEach { if (eanValid(it.value)) out += Code("EAN", it.value) }
        }
        rLot.findAll(upper).forEach { out += Code("LOT", it.groupValues[1].trimEnd('.', '-')) }
        rBatch.findAll(upper).forEach { out += Code("BATCH", it.groupValues[1].trimEnd('.', '-')) }
        rSku.findAll(upper).forEach { out += Code("SKU", it.groupValues[1].trimEnd('.', '-')) }
        val known = out.map { it.value }.toHashSet()
        var extra = 0
        for (m in rTok.findAll(upper)) {
            val v = m.value.trimEnd('-', '/')
            if (extra >= 30) break
            if (v.length > 24 || v in known || rYear.matches(v) || v.none { it.isDigit() }) continue
            known += v; extra++
            out += Code("OTHER", v)
        }
        return out.toList()
    }

    /** Ручной ввод: строки вида "EAN:123", "LOT:AB1" или просто значение. */
    fun parseManual(text: String): List<Code> {
        val kinds = setOf("EAN", "SKU", "LOT", "BATCH", "BARCODE", "OTHER")
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { l ->
            val i = l.indexOf(':')
            val k = if (i > 0) l.substring(0, i).trim().uppercase() else ""
            if (k in kinds) Code(k, normCode(l.substring(i + 1)))
            else normCode(l).let { v -> Code(if (eanValid(v)) "EAN" else "OTHER", v) }
        }.filter { it.value.isNotEmpty() }.distinct()
    }
}
