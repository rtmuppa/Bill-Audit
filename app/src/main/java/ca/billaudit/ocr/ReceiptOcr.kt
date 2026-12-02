package ca.billaudit.ocr

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import ca.billaudit.core.OcrLine
import ca.billaudit.core.OcrRows
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

/** Reads the text of a bill photo on the phone (Google ML Kit, works offline) and returns it row by row. */
object ReceiptOcr {
    suspend fun readRows(context: Context, image: File): List<String> {
        val input = InputImage.fromFilePath(context, Uri.fromFile(image))
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = recognizer.process(input).await()
            val lines = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                val b = line.boundingBox ?: return@mapNotNull null
                // Corner points run clockwise from top-left: they give the real tilt and letter height.
                val p = line.cornerPoints
                var slope: Float? = null
                var textHeight: Float? = null
                if (p != null && p.size == 4) {
                    val dx = (p[1].x - p[0].x).toFloat()
                    if (dx > 0f) slope = (p[1].y - p[0].y) / dx
                    textHeight = kotlin.math.hypot((p[3].x - p[0].x).toFloat(), (p[3].y - p[0].y).toFloat())
                        .takeIf { it > 0f }
                }
                OcrLine(line.text, b.left, b.top, b.right, b.bottom, slope, textHeight)
            }
            return OcrRows.group(lines)
        } finally {
            recognizer.close()
        }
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
