package tw.luma.camera.gallery

import android.app.Application
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tw.luma.camera.performance.grainTrace
import tw.luma.camera.raw.RawDevelop
import tw.luma.camera.storage.ImageFormat
import tw.luma.camera.storage.SaveTarget
import tw.luma.camera.storage.VideoStorage
import tw.luma.camera.ui.NO_FILTER_LABEL
import androidx.exifinterface.media.ExifInterface
import java.io.File

data class GalleryItem(val uri: Uri, val name: String, val video: Boolean, val addedSeconds: Long, val durationMs: Long, val id: Long,
    val original: Uri? = null, val originalName: String? = null) {
    /** A RAW photo's DNG original when present; null for any other photo. */
    val rawOriginal: Uri? get() = original?.takeIf { originalName?.endsWith(".dng", ignoreCase = true) == true }
}
data class GalleryState(val items: List<GalleryItem> = emptyList(), val loading: Boolean = true, val error: String? = null,
    val edits: List<GalleryItem> = emptyList())

class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val _state = MutableStateFlow(GalleryState())
    val state = _state.asStateFlow()
    private var refreshJob: Job? = null
    private val thumbnails = bitmapCache(12 * 1024 * 1024)
    private val photos = bitmapCache(32 * 1024 * 1024)
    private val thumbnailSlots = Semaphore(2)
    private val photoSlots = Semaphore(1)
    private val filmFile = File(application.filesDir, "film-index.txt")
    private var filmsLoaded = false
    private var filmJob: Job? = null
    private val _films = MutableStateFlow<Map<Long, String>>(emptyMap())
    /** Photo id to the film it was made with; an empty title means no film is known. Fills in while the gallery is open. */
    val films = _films.asStateFlow()

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            try {
                val (items, edits) = withContext(Dispatchers.IO) {
                    grainTrace("Grain.gallery.query") {
                        (query(false) + query(true)).sortedWith(newestFirst) to
                            (queryEdits() + query(true, VideoStorage.EDIT_QUERY_PATH)).sortedWith(newestFirst)
                    }
                }
                _state.value = GalleryState(items, loading = false, edits = edits)
                indexFilms(items)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _state.value = _state.value.copy(loading = false, error = "無法讀取相簿，請重試") }
        }
    }

    private val newestFirst = compareByDescending<GalleryItem> { it.addedSeconds }.thenByDescending { it.id }

    private fun query(video: Boolean, path: String = if (video) "Movies/Grain/" else "Pictures/Grain/"): List<GalleryItem> {
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = listOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED) +
            if (video) listOf(MediaStore.Video.VideoColumns.DURATION) else emptyList()
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        return resolver.query(collection, columns.toTypedArray(), selection,
            arrayOf(path, getApplication<Application>().packageName),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC")?.use { cursor ->
            val result = ArrayList<GalleryItem>()
            while (cursor.moveToNext()) {
                result += GalleryItem(ContentUris.withAppendedId(collection, cursor.getLong(0)), cursor.getString(1) ?: "Grain", video,
                    cursor.getLong(2), if (video) cursor.getLong(3) else 0, cursor.getLong(0))
            }
            if (video) result else {
                // A RAW photo's DNG original rides on the photo instead of showing as a second item.
                val byId = result.associateBy { it.id }
                EditPairing.attachRawOriginals(result.map { EditRow(it.id, it.name, it.addedSeconds) }).map { pair ->
                    byId.getValue(pair.edited.id).copy(original = pair.original?.let { ContentUris.withAppendedId(collection, it.id) },
                        originalName = pair.original?.name)
                }
            }
        }.orEmpty()
    }

    /** Reads the film of every photo not indexed yet from its EXIF comment, in the background, and remembers it on disk. */
    private fun indexFilms(items: List<GalleryItem>) {
        filmJob?.cancel()
        filmJob = viewModelScope.launch(Dispatchers.IO) {
            if (!filmsLoaded) {
                _films.value = runCatching { FilmIndex.decode(filmFile.readText()) }.getOrDefault(emptyMap())
                filmsLoaded = true
            }
            val missing = items.filter { !it.video && it.id !in _films.value }
            if (missing.isEmpty()) return@launch
            val updated = LinkedHashMap(_films.value)
            for ((count, item) in missing.withIndex()) {
                ensureActive()
                // A failed read is skipped, not remembered, so it is tried again next time; an empty title means "read, no film".
                readFilm(item.uri)?.let { updated[item.id] = it }
                if ((count + 1) % 40 == 0) _films.value = LinkedHashMap(updated)
            }
            _films.value = updated
            runCatching {
                val temporary = File(filmFile.path + "." + System.nanoTime() + ".tmp")
                temporary.writeText(FilmIndex.encode(updated))
                check(temporary.renameTo(filmFile))
            }
        }
    }

    /** The film's title, an empty string when the photo has no film information, or null when it could not be read. */
    private fun readFilm(uri: Uri): String? = try {
        val comment = resolver.openInputStream(uri)?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_USER_COMMENT) }
        if (comment == null) "" else FilmIndex.filmOf(comment, NO_FILTER_LABEL).orEmpty()
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    /** Edited photos live in their own folder; each one carries the Uri of its original copy when that still exists. Converted videos are added beside them. */
    private fun queryEdits(): List<GalleryItem> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val rows = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED),
            selection, arrayOf(SaveTarget.EDIT.queryPath, getApplication<Application>().packageName),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC")?.use { cursor ->
            val result = ArrayList<EditRow>()
            while (cursor.moveToNext()) result += EditRow(cursor.getLong(0), cursor.getString(1) ?: "Grain", cursor.getLong(2))
            result
        }.orEmpty()
        return EditPairing.pair(rows).map { pair ->
            GalleryItem(ContentUris.withAppendedId(collection, pair.edited.id), pair.edited.name, false, pair.edited.addedSeconds, 0, pair.edited.id,
                pair.original?.let { ContentUris.withAppendedId(collection, it.id) }, pair.original?.name)
        }
    }

    /** Never recycle evicted bitmaps: a visible composable can still hold a reference. */
    suspend fun thumbnail(item: GalleryItem): Bitmap = thumbnails.get(item.uri.toString()) ?: thumbnailSlots.withPermit {
        withContext(Dispatchers.IO) {
            ensureActive()
            thumbnails.get(item.uri.toString()) ?: grainTrace("Grain.gallery.thumbnail") {
                try { resolver.loadThumbnail(item.uri, Size(256, 256), null) }
                catch (e: OutOfMemoryError) { thumbnails.evictAll(); throw IllegalStateException("無法讀取", e) }
            }.also { thumbnails.put(item.uri.toString(), it) }
        }
    }

    suspend fun photo(item: GalleryItem): Bitmap = photos.get(item.uri.toString()) ?: photoSlots.withPermit {
        withContext(Dispatchers.IO) {
            ensureActive()
            photos.get(item.uri.toString()) ?: grainTrace("Grain.gallery.photoDecode") { decodePhoto(item.uri) }
                .also { photos.put(item.uri.toString(), it) }
        }
    }

    private fun decodePhoto(uri: Uri): Bitmap {
        val mime = resolver.getType(uri)
        if (mime == ImageFormat.DNG) developedDng(uri, mime)?.let { return it }
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(PhotoViewport.sampleSize(info.size.width, info.size.height, VIEWER_MAX_PIXELS.toLong()))
            }
        } catch (e: OutOfMemoryError) {
            photos.evictAll()
            throw IllegalStateException("照片無法讀取", e)
        }
    }

    /** A DNG Grain can read, developed upright as the editor shows it before any film; null leaves it to the phone. */
    private fun developedDng(uri: Uri, mime: String): Bitmap? = ViewerDecode.developOrNull(onOutOfMemory = { photos.evictAll() }) {
        val copy = File.createTempFile("view-", ".dng", getApplication<Application>().cacheDir)
        try {
            requireNotNull(resolver.openInputStream(uri)) { "照片無法讀取" }.use { input -> copy.outputStream().use { input.copyTo(it) } }
            if (ViewerDecode.developsItself(mime, copy)) RawDevelop.bitmap(copy, VIEWER_MAX_PIXELS) else null
        } finally { copy.delete() }
    }

    fun releasePhotos() { photos.evictAll() }
    override fun onCleared() { photos.evictAll(); thumbnails.evictAll(); super.onCleared() }

    private fun bitmapCache(bytes: Int) = object : LruCache<String, Bitmap>(bytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private companion object {
        const val VIEWER_MAX_PIXELS = 8_000_000
    }
}
