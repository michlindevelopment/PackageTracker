package com.michlind.packagetracker.data.cloudsync.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/** Size limits of a picture, kept free of Android types so they can be tested. */
object ImageLimits {
    const val MAX_PIXELS = 40_000_000L
    const val MAX_SIDE = 1280

    fun withinLimits(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS

    /** How much to shrink while decoding (a power of two) without going below [MAX_SIDE]. */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= MAX_SIDE) sample *= 2
        return sample
    }

    /** The size to store: the longer side at most [MAX_SIDE], never enlarged. */
    fun storedSize(width: Int, height: Int): Pair<Int, Int> {
        val longer = max(width, height)
        if (longer <= MAX_SIDE) return width to height
        val factor = MAX_SIDE.toDouble() / longer
        return max(1, (width * factor).roundToInt()) to max(1, (height * factor).roundToInt())
    }
}

sealed interface PhotoFetch {
    /** [uri] is a file of this app. */
    data class Saved(val uri: String) : PhotoFetch
    data class Failed(val reason: String) : PhotoFetch
}

/**
 * Turns a picture address from the user's assistant into a local photo file.
 * The picture is downloaded by [SafeImageDownloader], measured before it is
 * decoded, and then written again as a JPEG of at most
 * [ImageLimits.MAX_SIDE] pixels, which also drops whatever else the original
 * file carried. Only that local file is ever shown; the address is not.
 */
@Singleton
class AssistantPhotoFetcher @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val downloader = SafeImageDownloader(OkHttpImageTransport())

    private val dir: File get() = File(context.filesDir, IMAGE_SUBDIR)

    suspend fun fetch(url: String): PhotoFetch = withContext(Dispatchers.IO) {
        when (val download = downloader.download(url)) {
            is ImageDownload.Failed -> PhotoFetch.Failed(download.reason)
            is ImageDownload.Ok -> try {
                store(download.bytes)
            } catch (_: Exception) {
                PhotoFetch.Failed(REASON_UNREADABLE)
            } catch (_: OutOfMemoryError) {
                PhotoFetch.Failed(REASON_TOO_LARGE)
            }
        }
    }

    private fun store(bytes: ByteArray): PhotoFetch {
        // Measure first: decoding is what a hostile file would attack.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return PhotoFetch.Failed(REASON_UNREADABLE)
        if (!ImageLimits.withinLimits(width, height)) return PhotoFetch.Failed(REASON_TOO_LARGE)

        val options = BitmapFactory.Options().apply { inSampleSize = ImageLimits.sampleSize(width, height) }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: return PhotoFetch.Failed(REASON_UNREADABLE)
        val (targetWidth, targetHeight) = ImageLimits.storedSize(decoded.width, decoded.height)
        // Drawn on white: JPEG has no transparency, and a see-through
        // product picture would otherwise come out black.
        val flat = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            val scaled = if (decoded.width == targetWidth && decoded.height == targetHeight) decoded
            else Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
            drawBitmap(scaled, 0f, 0f, null)
            if (scaled !== decoded) scaled.recycle()
        }
        decoded.recycle()

        dir.mkdirs()
        val file = File(dir, FILE_PREFIX + UUID.randomUUID() + ".jpg")
        val written = file.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        flat.recycle()
        if (!written) {
            file.delete()
            return PhotoFetch.Failed(REASON_UNREADABLE)
        }
        return PhotoFetch.Saved(URI_PREFIX + file.absolutePath)
    }

    /** Deletes a photo file this class wrote. Anything else is left alone. */
    fun delete(uri: String?) {
        fileOf(uri)?.delete()
    }

    /** Deletes photo files of this class that nothing refers to any more. */
    fun deleteUnused(inUse: Set<String>, olderThanMs: Long) {
        val files = dir.listFiles { file -> file.name.startsWith(FILE_PREFIX) } ?: return
        files.filter { URI_PREFIX + it.absolutePath !in inUse && it.lastModified() < olderThanMs }
            .forEach { it.delete() }
    }

    private fun fileOf(uri: String?): File? {
        if (uri == null || !uri.startsWith(URI_PREFIX)) return null
        val file = File(uri.removePrefix(URI_PREFIX))
        return file.takeIf { it.parentFile == dir && it.name.startsWith(FILE_PREFIX) }
    }

    companion object {
        // The folder the app's other package photos live in, so deleting a
        // package removes this photo like any other.
        private const val IMAGE_SUBDIR = "ali_images"
        private const val FILE_PREFIX = "assistant_"
        private const val URI_PREFIX = "file://"
        private const val JPEG_QUALITY = 85

        const val REASON_UNREADABLE = "the picture could not be read"
        const val REASON_TOO_LARGE = "the picture is too large"
    }
}
