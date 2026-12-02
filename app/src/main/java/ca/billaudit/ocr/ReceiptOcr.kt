package ca.billaudit.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import ca.billaudit.core.OcrLine
import ca.billaudit.core.OcrRows
import ca.billaudit.core.ParsedReceipt
import ca.billaudit.core.ReceiptParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The text rows of one reading of the photo, and what the parser made of them. */
data class OcrReading(val rows: List<String>, val parsed: ParsedReceipt)

/**
 * Reads the text of a bill photo on the phone (Google ML Kit, works offline).
 *
 * Long receipts photographed whole have small print, and the text reader then misses or misreads
 * characters, mostly in the price column. So the photo is read several ways:
 *  1. in overlapping horizontal sections, each enlarged and given a white margin,
 *  2. the same, in high-contrast black and white,
 *  3. the whole photo at once,
 * and the reading whose items best add up to the bill's own subtotal is used.
 */
object ReceiptOcr {

    suspend fun read(context: Context, image: File): OcrReading = withContext(Dispatchers.Default) {
        val bitmap = decodeUpright(image) ?: error("Couldn't open the photo")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val readings = mutableListOf<OcrReading>()
            suspend fun attempt(block: suspend () -> List<OcrLine>) {
                val lines = runCatching { block() }.getOrNull() ?: return
                val rows = OcrRows.group(lines)
                readings += OcrReading(rows, ReceiptParser.parse(rows))
                bestOf(readings).takeIf { isPerfect(it.parsed) }?.let { return }
            }
            fun done() = readings.isNotEmpty() && isPerfect(bestOf(readings).parsed)
            attempt { readInSections(recognizer, bitmap, highContrast = false) }
            if (!done()) attempt { readInSections(recognizer, bitmap, highContrast = true) }
            if (!done()) attempt { readWhole(recognizer, bitmap) }
            if (readings.isEmpty()) error("Couldn't read any text")
            bestOf(readings)
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    /** Items add up to the subtotal and nothing needs checking. */
    private fun isPerfect(p: ParsedReceipt): Boolean {
        val expected = p.expectedItemsCents ?: return false
        return p.items.isNotEmpty() && p.itemsToCheck == 0 && abs(expected - p.itemsSumCents) <= 1
    }

    /** Fewest unknown prices, then closest to the subtotal, then most items. */
    private fun bestOf(readings: List<OcrReading>): OcrReading = readings.minWith(
        compareBy<OcrReading>(
            { score(it.parsed) },
            { -it.parsed.items.size },
        ),
    )

    private fun score(p: ParsedReceipt): Long {
        val expected = p.expectedItemsCents
        val missed = if (expected != null) abs(expected - p.items.filter { !it.needsCheck }.sumOf { it.priceCents }) else 50_000L
        // each price still to check costs a little, so a reading that read more prices wins
        return p.itemsToCheck * 25L + (if (expected != null && missed == 0L) 0L else missed / 10) +
            (if (p.items.isEmpty()) 1_000_000L else 0L)
    }

    private suspend fun readWhole(recognizer: TextRecognizer, bitmap: Bitmap): List<OcrLine> {
        val result = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        return toLines(result, scale = 1f, offsetX = 0f, offsetY = 0f)
    }

    private suspend fun readInSections(recognizer: TextRecognizer, bitmap: Bitmap, highContrast: Boolean): List<OcrLine> {
        val w = bitmap.width
        val h = bitmap.height
        val sectionH = max((w * 0.7f).toInt(), 500).coerceAtMost(h)
        val overlap = (sectionH * 0.2f).toInt()
        val step = (sectionH - overlap).coerceAtLeast(1)

        val sections = mutableListOf<Pair<Int, Int>>()
        var y = 0
        while (true) {
            val end = min(y + sectionH, h)
            sections += y to end
            if (end >= h) break
            y += step
        }

        // enlarge so the section is ~2000 px wide (small print reads much better), but at most 2.5×
        val scale = (2000f / w).coerceIn(1f, 2.5f)
        val pad = (w * 0.04f).toInt()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (highContrast) colorFilter = ColorMatrixColorFilter(highContrastMatrix())
        }
        val lines = mutableListOf<OcrLine>()

        sections.forEachIndexed { i, (top, bottom) ->
            val sh = bottom - top
            val canvasW = ((w + 2 * pad) * scale).toInt()
            val canvasH = ((sh + 2 * pad) * scale).toInt()
            val section = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
            try {
                Canvas(section).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(
                        bitmap,
                        Rect(0, top, w, bottom),
                        RectF(pad * scale, pad * scale, (pad + w) * scale, (pad + sh) * scale),
                        paint,
                    )
                }
                val result = recognizer.process(InputImage.fromBitmap(section, 0)).await()
                // Keep each line from the one section where it sits in the middle part, so lines in
                // the overlap aren't counted twice and lines cut at a section edge are never used.
                val coreTop = if (i == 0) 0f else top + overlap / 2f
                val coreBottom = if (i == sections.lastIndex) h.toFloat() else bottom - overlap / 2f
                lines += toLines(result, scale, offsetX = -pad.toFloat(), offsetY = top - pad.toFloat())
                    .filter { it.centerY >= coreTop && it.centerY < coreBottom }
            } finally {
                section.recycle()
            }
        }
        return lines
    }

    /** Converts ML Kit lines to [OcrLine] in the original photo's coordinates. */
    private fun toLines(result: Text, scale: Float, offsetX: Float, offsetY: Float): List<OcrLine> =
        result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val b = line.boundingBox ?: return@mapNotNull null
            fun x(v: Int) = (v / scale + offsetX).toInt()
            fun y(v: Int) = (v / scale + offsetY).toInt()
            // Corner points run clockwise from top-left: they give the real tilt and letter height.
            val p = line.cornerPoints
            var slope: Float? = null
            var textHeight: Float? = null
            if (p != null && p.size == 4) {
                val dx = (p[1].x - p[0].x).toFloat()
                if (dx > 0f) slope = (p[1].y - p[0].y) / dx
                textHeight = (hypot((p[3].x - p[0].x).toFloat(), (p[3].y - p[0].y).toFloat()) / scale).takeIf { it > 0f }
            }
            OcrLine(line.text, x(b.left), y(b.top), x(b.right), y(b.bottom), slope, textHeight)
        }

    /** Greyscale with strong contrast: faint thermal print becomes black on white. */
    private fun highContrastMatrix(): ColorMatrix {
        val grey = ColorMatrix().apply { setSaturation(0f) }
        val c = 1.8f
        val t = (-0.5f * c + 0.5f) * 255f
        val contrast = ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f))
        return grey.apply { postConcat(contrast) }
    }

    /** Loads the photo the right way up (camera photos are often stored sideways) and not larger than needed. */
    private fun decodeUpright(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 4000) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val degrees = runCatching {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        if (degrees == 0f) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }
}

/** Bill photos are kept in the app's private storage so they can be viewed later. */
object ImageStore {
    private fun dir(context: Context) = File(context.filesDir, "receipts").apply { mkdirs() }

    /** A new file for the camera to write into, plus the content:// Uri the camera app needs. */
    fun newPhoto(context: Context): Pair<String, Uri> {
        val file = File(dir(context), "bill_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return file.absolutePath to uri
    }

    /** Copies a picture chosen from the gallery into app storage. */
    suspend fun importFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(dir(context), "bill_${System.currentTimeMillis()}.jpg")
            context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
            file.absolutePath
        }.getOrNull()
    }
}
