package app.rcstext.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import app.rcstext.model.Attachment
import app.rcstext.utils.EventLog
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds the words in saved pictures, so they can be searched. Google's reader is part of this app and works without
 * internet. The parts of it that report usage are taken out in the manifest.
 */
class PictureReader(private val context: Context, private val store: MessageStore) {
    private val isBusy = AtomicBoolean()
    private val recognizer by lazy {
        MlKit.initialize(context) // its own start-up is taken out, it would slow down every start of the app
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /** Off the main thread. The newest first. Returns how many were read; 0 also when another run is at it. */
    fun readSome(limit: Int, isStopped: () -> Boolean = { false }): Int {
        if (!isBusy.compareAndSet(false, true)) return 0
        try {
            var count = 0
            while (count < limit && !isStopped()) {
                val next = store.picturesToRead(minOf(limit - count, BATCH))
                if (next.isEmpty()) break
                next.forEach { picture ->
                    if (isStopped()) return count
                    store.saveFileText(picture, wordsIn(picture))
                    count++
                }
            }
            return count
        } finally { isBusy.set(false) }
    }

    /** Empty when there are none, or when the picture can't be opened. */
    fun wordsIn(picture: Attachment): String = try {
        val small = open(File(mediaFolder(context), picture.path))
        try { Tasks.await(recognizer.process(InputImage.fromBitmap(small, 0))).text } finally { small.recycle() }
    } catch (error: Exception) {
        EventLog.addError("reading a picture", error)
        ""
    }

    private fun open(file: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / LONG_SIDE))
    }

    private companion object { const val LONG_SIDE = 1600; const val BATCH = 50 }
}
