package tw.luma.camera.raw

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * RAW photos waiting to be developed, one at a time, oldest first. Each is `<time>.dng` plus its `<time>.json` job in
 * [dir], so the queue survives the process: [resume] picks up whatever is left. The camera writes the DNG to
 * [captureFile] and calls [enqueue] once it is complete; a job file therefore vouches for its capture.
 *
 * A failed development is tried again after [RETRY_DELAY_MS]; each try is counted before it starts, so one that takes
 * the process down counts too. After [MAX_ATTEMPTS] tries, for a DNG the reader refuses, or without a readable job, the
 * DNG goes to the gallery through [orphan] so a photo is never lost. [T] is what a saved photo is known by (a MediaStore
 * Uri in the app).
 */
class RawQueue<T : Any>(
    private val dir: File,
    private val scope: CoroutineScope,
    private val develop: suspend (RawJob, File) -> T,
    private val orphan: suspend (File, String) -> T,
    // A folder that does not exist yet reports 0 usable bytes.
    private val usableBytes: () -> Long = { dir.mkdirs(); dir.usableSpace },
    /** Checks whether [time] was already published before a crash, finishing any missing original copy. */
    private val adopted: suspend (String, File) -> T? = { _, _ -> null },
    /** Waits for prerequisites (such as the LUT library) before counting an attempt; false re-queues later. */
    private val ready: suspend (RawJob) -> Boolean = { true },
) {
    sealed interface Event<out T> {
        data class Saved<T>(val uri: T) : Event<T>
        /** The DNG was kept undeveloped after repeated failures. */
        data class Kept<T>(val uri: T) : Event<T>
    }

    private val _pending = MutableStateFlow(0)
    /** Jobs queued or developing in this process. */
    val pending: StateFlow<Int> = _pending.asStateFlow()
    private val _events = MutableSharedFlow<Event<T>>(extraBufferCapacity = 64)
    val events: SharedFlow<Event<T>> = _events.asSharedFlow()
    private val queued = HashSet<String>()
    private val work = Channel<String>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (time in work) {
                var again = false
                try { again = process(time) }
                catch (e: CancellationException) { throw e }
                // Its files stay for the next start; one broken photo must not stop the others or the app.
                catch (_: Throwable) { }
                if (again) scope.launch { delay(RETRY_DELAY_MS); work.send(time) }
                else {
                    synchronized(queued) { queued.remove(time) }
                    _pending.update { it - 1 }
                }
            }
        }
    }

    /** Room for another RAW photo: the queue is not full and the phone keeps [MIN_FREE_BYTES] free. */
    fun canAccept(): Boolean = _pending.value < MAX_PENDING && usableBytes() >= MIN_FREE_BYTES

    /** Where the camera writes a new DNG before its job exists. */
    fun captureFile(time: String): File = File(dir.apply { mkdirs() }, "$time.dng.part")

    fun dngFile(time: String): File = File(dir, "$time.dng")

    private fun jobFile(time: String) = File(dir, "$time.json")

    /** Records [job] for its complete capture and starts it. */
    fun enqueue(job: RawJob) {
        writeJob(job)
        val capture = captureFile(job.time)
        if (capture.exists()) check(capture.renameTo(dngFile(job.time))) { "無法保存 RAW 檔" }
        run(job.time)
    }

    /**
     * Starts everything left from before, oldest first. Only at process start, before any capture: CameraX writes a
     * capture to a temporary file and renames it into place, so a temporary file left over was cut off and goes, while a
     * capture file is always whole and is kept, undeveloped when its job was never written.
     */
    fun resume() {
        val files = dir.listFiles().orEmpty()
        for (file in files) if (file.name.startsWith("CameraX") || file.name.endsWith(".json.tmp")) file.deleteRecursively()
        for (part in files.filter { it.name.endsWith(".dng.part") }) part.renameTo(dngFile(part.name.removeSuffix(".dng.part")))
        for (json in files.filter { it.extension == "json" }) if (!dngFile(json.nameWithoutExtension).exists()) json.delete()
        dir.listFiles().orEmpty().filter { it.extension == "dng" }.map { it.nameWithoutExtension }.sorted().forEach(::run)
    }

    private fun run(time: String) {
        synchronized(queued) { if (!queued.add(time)) return }
        _pending.update { it + 1 }
        work.trySend(time)
    }

    /** Develops [time]; true when it failed or is waiting for prerequisites and is to be tried again. */
    private suspend fun process(time: String): Boolean {
        val dng = dngFile(time)
        if (!dng.exists()) { jobFile(time).delete(); return false }
        // If a previous run already published the developed photo before the queue files were removed, adopt it instead of duplicating.
        adopted(time, dng)?.let { uri ->
            dng.delete()
            jobFile(time).delete()
            _events.emit(Event.Saved(uri))
            return false
        }
        val job = runCatching { jobFile(time).takeIf { it.isFile }?.readText() }.getOrNull()?.let(RawJob::fromJson)
        if (job == null || job.attempts >= MAX_ATTEMPTS) { keep(dng, time); return false }
        if (!ready(job)) return true
        val attempt = job.copy(attempts = job.attempts + 1)
        writeJob(attempt)
        try {
            val uri = develop(job, dng)
            dng.delete()
            jobFile(time).delete()
            _events.emit(Event.Saved(uri))
            return false
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnsupportedDngException) {
            keep(dng, time)
            return false
        } catch (_: Throwable) {
            if (attempt.attempts < MAX_ATTEMPTS) return true
            keep(dng, time)
            return false
        }
    }

    private suspend fun keep(dng: File, time: String) {
        val uri = try { orphan(dng, time) } catch (e: CancellationException) { throw e } catch (_: Throwable) { return }
        dng.delete()
        jobFile(time).deleteRecursively()
        _events.emit(Event.Kept(uri))
    }

    private fun writeJob(job: RawJob) {
        dir.mkdirs()
        val temporary = File(dir, "${job.time}.json.tmp")
        temporary.writeText(job.toJson())
        check(temporary.renameTo(jobFile(job.time))) { "無法保存 RAW 工作" }
    }

    companion object {
        const val MAX_PENDING = 8
        const val MAX_ATTEMPTS = 3
        const val MIN_FREE_BYTES = 200L shl 20
        /** How long a failed development waits before its next try. */
        const val RETRY_DELAY_MS = 5_000L
    }
}
