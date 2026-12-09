package tw.luma.camera.editor

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.File
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.raw.DngReader
import tw.luma.camera.raw.LinearPixels
import kotlinx.coroutines.CancellationException
import tw.luma.camera.raw.RawDevelop
import tw.luma.camera.raw.RawEditSession
import tw.luma.camera.storage.PhotoImportIo
import tw.luma.camera.storage.PhotoNames

/**
 * What the editor shows: [bitmap] is drawn with the film, or [linear] when the photo is a Grain DNG, whose own values are
 * [shot].
 */
internal class EditorPreview(val bitmap: Bitmap, val linear: LinearPixels?, val shot: RawShot? = null)

internal object PhotoEditorSource {
    fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /**
     * A Grain DNG is developed in the editor; any other DNG opens like an ordinary photo. The name alone is not enough: an
     * edit of another app's DNG keeps that DNG as its original under a Grain name.
     */
    fun rawDng(file: File, displayName: String?): Boolean =
        displayName != null && PhotoNames.isGrainRaw(displayName) && DngReader.supports(file)

    fun validate(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        PhotoImportIo.previewSampleSize(bounds.outWidth, bounds.outHeight)
    }

    /**
     * The frame the RAW photo developed from the DNG original [uri] (named [displayName]) was cut to, read from that
     * photo beside it; null when the photo is gone or the DNG is not an original.
     */
    fun rawAspect(resolver: ContentResolver, uri: Uri, displayName: String): FrameAspect? = runCatching {
        val photo = PhotoNames.photoOfRawOriginal(displayName) ?: return null
        val folder = resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
        resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(photo, folder), null)
            ?.use { if (it.moveToFirst()) FrameAspect.closest(it.getInt(0), it.getInt(1)) else null }
    }.getOrNull()

    /** A Grain DNG is kept on the GPU for the 調整 tab, which only one photo at a time has. */
    fun keepsRawOnGpu(raw: Boolean, sourceCount: Int): Boolean = raw && AdjustTools.visible(sourceCount)

    /** Tries [primary] first; on failure or OOM (never cancellation), runs [fallback]. */
    suspend fun <T> tryPrimaryOrFallback(primary: suspend () -> T, fallback: suspend () -> T): T = try {
        primary()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        fallback()
    } catch (_: Exception) {
        fallback()
    }

    /** [aspect] crops a Grain DNG from the middle, as its photo was. */
    fun preview(file: File, rawDng: Boolean, aspect: FrameAspect? = null): EditorPreview {
        if (!rawDng) {
            val bitmap = try { decode(file) }
            catch (_: OutOfMemoryError) { error("照片無法解碼") }
            return EditorPreview(bitmap, null)
        }
        // A DNG this app cannot read, or a GPU that cannot develop it, is a photo that does not open.
        val raw = try { RawDevelop.preview(file, RAW_PREVIEW_PIXELS, aspect) }
        catch (_: Exception) { error("照片無法解碼") }
        catch (_: OutOfMemoryError) { error("照片無法解碼") }
        return EditorPreview(raw.base, raw.linear, RawShot(raw.kelvin, raw.denoise, raw.tint))
    }

    /** A Grain DNG kept on the GPU for the 調整 tab; [aspect] crops it from the middle, as its photo was. */
    suspend fun openRaw(file: File, aspect: FrameAspect?): RawEditSession =
        try { RawEditSession.open(file, RAW_PREVIEW_PIXELS, aspect) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error("照片無法解碼") }
        catch (_: OutOfMemoryError) { error("照片無法解碼") }

    /** Decode once, with the same sRGB and EXIF treatment as the full-size photo exporter. */
    private fun decode(file: File): Bitmap {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        options.inSampleSize = PhotoImportIo.previewSampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        val exif = ExifInterface(file)
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: error("照片無法解碼")
        if (exif.rotationDegrees == 0 && !exif.isFlipped) return decoded
        try {
            val matrix = Matrix().apply {
                if (exif.isFlipped) postScale(-1f, 1f)
                postRotate(exif.rotationDegrees.toFloat())
            }
            return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                .also { if (it !== decoded) decoded.recycle() }
        } catch (error: Throwable) { decoded.recycle(); throw error }
    }

    private const val RAW_PREVIEW_PIXELS = 1_500_000
}
