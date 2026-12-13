package com.company.supportvisit.receipts

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Reads the text of a receipt photo on the phone (ML Kit through Google Play services; nothing
 * is sent anywhere). Returns null if it can't (no Play services, model not downloaded yet...).
 */
object ReceiptOcr {

    private const val TAG = "ReceiptOcr"

    suspend fun read(context: Context, image: Uri): String? {
        val input = try {
            InputImage.fromFilePath(context, image)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open the image: ${e.javaClass.simpleName}")
            return null
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(input)
                    .addOnSuccessListener { result ->
                        // Row by row, top to bottom, so "TOTAL" and its amount stay together.
                        val lines = result.textBlocks.flatMap { it.lines }
                        val pieces = lines.map { l ->
                            val box = l.boundingBox
                            Piece(box?.centerY() ?: 0, box?.left ?: 0, box?.height() ?: 0, l.text)
                        }
                        if (cont.isActive) cont.resume(mergeRows(pieces))
                    }
                    .addOnFailureListener { e ->
                        Log.w(TAG, "Text recognition failed: ${e.javaClass.simpleName}")
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } finally {
            recognizer.close()
        }
    }

    /** A line of text found on the photo: its vertical center, left edge and height in pixels. */
    internal data class Piece(val y: Int, val x: Int, val height: Int, val text: String)

    /**
     * Joins pieces of text that sit on the same printed row (a label on one side, its amount on
     * the other), so each row of the receipt becomes one line, top to bottom.
     */
    internal fun mergeRows(pieces: List<Piece>): String {
        if (pieces.isEmpty()) return ""
        val heights = pieces.map { it.height }.filter { it > 0 }.sorted()
        val tolerance = maxOf(6, (heights.getOrNull(heights.size / 2) ?: 20) / 2)
        val rows = mutableListOf<MutableList<Piece>>()
        pieces.sortedBy { it.y }.forEach { piece ->
            val row = rows.lastOrNull()
            if (row != null && kotlin.math.abs(row.first().y - piece.y) <= tolerance) row += piece else rows += mutableListOf(piece)
        }
        return rows.joinToString("\n") { row -> row.sortedBy { it.x }.joinToString(" ") { it.text } }
    }
}
