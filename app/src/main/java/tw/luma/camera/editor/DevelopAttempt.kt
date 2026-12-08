package tw.luma.camera.editor

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Runs [block] and keeps whatever it throws, out of memory included, so one failed development shows a message
 * instead of ending the app. Only the caller itself being cancelled goes on up; work a closed session refused comes
 * back as a failure like any other.
 */
internal suspend fun <T> attempt(block: suspend () -> T): Result<T> =
    try { Result.success(block()) }
    catch (error: Throwable) {
        currentCoroutineContext().ensureActive()
        Result.failure(error)
    }
