package tw.luma.camera.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.gl.LutRenderer
import tw.luma.camera.performance.grainTrace
import tw.luma.camera.raw.DngPreview
import tw.luma.camera.raw.RawDevelop
import tw.luma.camera.raw.RawOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PhotoStorage {
    private val exifTags = listOf(ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_FLASH, ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_MODE)

    /** The time part of a saved photo's name; the outputs of one photo share it. */
    fun timeStamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    /**
     * [time] and [index] name the output: the first output of a photo is GRAIN_EDIT_<time>.jpg, later ones get -2, -3, …
     * and share the one original, which only the first call for a photo writes ([saveOriginal]). Returns the edited photo's Uri.
     * An edit target is never saved without its original unless an earlier call for the same photo already wrote it, which the
     * caller says by passing [saveOriginal] = false together with a [time] it has used before. An [aspect] cuts the
     * edited photo from the middle of the upright source, as iOS does; the original keeps the whole frame.
     * With [raw], [source] is a Grain DNG: the photo is developed from it and the original is the DNG itself.
     * With [dngOriginal], [source] is the JPEG the camera took with that DNG: the photo is filmed from the JPEG, as the
     * viewfinder showed it, and the DNG is kept as the original instead of the JPEG.
     */
    fun processAndSave(context: Context, source: File, filter: FilterSettings, target: SaveTarget,
        saveOriginal: Boolean = target.alwaysSaveOriginal, time: String = timeStamp(), index: Int = 1, aspect: FrameAspect? = null,
        raw: RawOptions? = null, dngOriginal: File? = null): Uri {
        if (raw != null) return saveRaw(context, source, filter, target, saveOriginal, time, index, aspect, raw)
        val exif = ExifInterface(source)
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        BitmapFactory.decodeFile(source.absolutePath, options)
        require(options.outWidth > 0 && options.outHeight > 0) { "照片無法解碼" }
        val sourceType = options.outMimeType
        // Bound CPU bitmap memory too; tiling alone only bounds GPU allocations.
        while ((options.outWidth.toLong() / options.inSampleSize) * (options.outHeight / options.inSampleSize) > 12_000_000L) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        val decoded = grainTrace("Grain.photo.decode") { BitmapFactory.decodeFile(source.absolutePath, options) } ?: error("照片無法解碼")
        var oriented: Bitmap? = null
        var filtered: Bitmap? = null
        val encoded = File.createTempFile("luma-output-", ".jpg", context.cacheDir)
        try {
            val rotation = exif.rotationDegrees
            val matrix = Matrix().apply { if (exif.isFlipped) postScale(-1f, 1f); postRotate(rotation.toFloat()) }
            oriented = if (rotation != 0 || exif.isFlipped) Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true) else decoded
            if (oriented !== decoded) decoded.recycle()
            if (dngOriginal != null) grainTrace("Grain.raw.preview") { runCatching { DngPreview.embedFromUpright(dngOriginal, oriented) } }
            val crop = aspect?.centerCrop(oriented.width, oriented.height)
            if (crop != null && (crop.width != oriented.width || crop.height != oriented.height)) {
                val cut = Bitmap.createBitmap(oriented, crop.left, crop.top, crop.width, crop.height)
                oriented.recycle()
                oriented = cut
            }
            filtered = grainTrace("Grain.photo.filter") { LutRenderer.apply(oriented, filter) }
            writeJpeg(filtered, encoded, exif, PhotoComment.jpeg(filter))
            if (dngOriginal != null) return publish(context, encoded, target, time, index, dngOriginal, ImageFormat.DNG)
            return publish(context, encoded, target, time, index, if (saveOriginal) source else null, ImageFormat.mimeType(sourceType))
        } finally {
            encoded.delete()
            if (filtered != null && filtered !== oriented && filtered !== decoded) filtered.recycle()
            if (oriented != null && oriented !== decoded) oriented.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private fun saveRaw(context: Context, source: File, filter: FilterSettings, target: SaveTarget, saveOriginal: Boolean,
        time: String, index: Int, aspect: FrameAspect?, raw: RawOptions): Uri {
        val needPreview = saveOriginal && !DngPreview.hasPreview(source)
        val developed = grainTrace("Grain.raw.develop") { RawDevelop.render(source, filter, aspect, raw, includePreview = needPreview) }
        val encoded = File.createTempFile("luma-output-", ".jpg", context.cacheDir)
        try {
            if (needPreview && developed.preview != null) {
                grainTrace("Grain.raw.preview") { runCatching { DngPreview.embedFromUpright(source, developed.preview) } }
            }
            writeJpeg(developed.bitmap, encoded, ExifInterface(source), PhotoComment.raw(filter, developed.kelvin, raw.tint, developed.denoise,
                edited = target == SaveTarget.EDIT))
            return publish(context, encoded, target, time, index, if (saveOriginal) source else null, ImageFormat.DNG)
        } finally {
            encoded.delete()
            developed.preview?.recycle()
            developed.bitmap.recycle()
        }
    }

    /** JPEG 95, upright, with the source's capture EXIF and how Grain made it. */
    private fun writeJpeg(bitmap: Bitmap, encoded: File, exif: ExifInterface, comment: String) {
        grainTrace("Grain.photo.jpeg") { encoded.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "照片編碼失敗" } } }
        ExifInterface(encoded).apply {
            for (tag in exifTags) exif.getAttribute(tag)?.let { setAttribute(tag, it) }
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            setAttribute(ExifInterface.TAG_COLOR_SPACE, "1")
            setAttribute(ExifInterface.TAG_SOFTWARE, "Grain")
            setAttribute(ExifInterface.TAG_USER_COMMENT, comment)
            saveAttributes()
        }
    }

    /** Publishes the photo and its [original] only after both files have been written successfully; a failure leaves neither. */
    private fun publish(context: Context, encoded: File, target: SaveTarget, time: String, index: Int, original: File?, originalType: String): Uri {
        val pending = mutableListOf<Uri>()
        try {
            val finalUri = writePending(context, encoded, PhotoNames.edited(target, time, index), target.relativePath, "image/jpeg").also { pending += it }
            if (original != null) pending += writePending(context, original,
                PhotoNames.original(target, time, ImageFormat.extension(originalType)), target.relativePath, originalType)
            for (uri in pending) context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return finalUri
        } catch (e: Throwable) { pending.forEach { runCatching { context.contentResolver.delete(it, null, null) } }; throw e }
    }

    /** Publishes [original] if it is not already in MediaStore; idempotent across retries after a crash. */
    fun publishOriginal(context: Context, original: File, target: SaveTarget, time: String, originalType: String): Uri {
        val name = PhotoNames.original(target, time, ImageFormat.extension(originalType))
        findPublished(context, target, name)?.let { return it }
        val uri = writePending(context, original, name, target.relativePath, originalType)
        try { context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) }
        catch (e: Throwable) { runCatching { context.contentResolver.delete(uri, null, null) }; throw e }
        return uri
    }

    /** A RAW photo that could not be developed, kept in the camera album under the plain photo name so it is never lost. */
    fun publishOrphanDng(context: Context, dng: File, time: String): Uri {
        val name = PhotoNames.rawOnly(time)
        findPublished(context, SaveTarget.CAMERA, name)?.let { return it }
        val uri = writePending(context, dng, name, SaveTarget.CAMERA.relativePath, ImageFormat.DNG)
        try { context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) }
        catch (e: Throwable) { runCatching { context.contentResolver.delete(uri, null, null) }; throw e }
        return uri
    }

    /** The Uri of an already published photo with exactly this name, so a repeated job can adopt it instead of rendering it twice. */
    fun findPublished(context: Context, target: SaveTarget, name: String): Uri? = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
        arrayOf(name, target.queryPath, context.packageName), null)?.use {
        if (it.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null
    }

    /** Whether the original of the photo with this time part is already saved, whatever its extension. */
    fun originalExists(context: Context, target: SaveTarget, time: String): Boolean = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
        arrayOf(target.prefix + time + "_original.%", target.queryPath, context.packageName), null)?.use { it.moveToFirst() } ?: false

    private fun writePending(context: Context, file: File, name: String, relativePath: String, mimeType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("無法建立相簿照片")
        try { grainTrace("Grain.photo.mediaStore") { requireNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } } } }
        catch (e: Throwable) { resolver.delete(uri, null, null); throw e }
        return uri
    }
}
