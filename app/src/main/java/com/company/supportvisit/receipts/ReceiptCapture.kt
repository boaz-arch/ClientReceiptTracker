package com.company.supportvisit.receipts

import android.app.Activity
import android.net.Uri
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/**
 * Google's document scanner (through Play services): finds the receipt's edges, straightens and
 * crops it, and can import from the gallery. If it isn't available, [onUnavailable] runs and the
 * caller falls back to the plain camera.
 */
object ReceiptCapture {

    private const val TAG = "ReceiptCapture"

    private val options = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setPageLimit(1)
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        .build()

    fun start(activity: Activity, launcher: ActivityResultLauncher<IntentSenderRequest>, onUnavailable: () -> Unit) {
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender -> launcher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { e ->
                Log.w(TAG, "Document scanner unavailable: ${e.javaClass.simpleName}")
                onUnavailable()
            }
    }

    /** The scanned page from the scanner's result, or null (cancelled). */
    fun imageFrom(resultCode: Int, data: android.content.Intent?): Uri? {
        if (resultCode != Activity.RESULT_OK) return null
        return GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages?.firstOrNull()?.imageUri
    }
}
