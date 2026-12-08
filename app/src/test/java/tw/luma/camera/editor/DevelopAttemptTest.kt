package tw.luma.camera.editor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevelopAttemptTest {
    @Test fun outOfMemoryBecomesAFailureInsteadOfACrash() = runTest {
        val result = attempt<Int> { throw OutOfMemoryError("develop") }
        assertTrue(result.exceptionOrNull() is OutOfMemoryError)
    }

    @Test fun workRejectedByAClosedSessionIsAFailure() = runTest {
        // A closed dispatcher cancels the work it refuses, while the caller itself carries on.
        val result = attempt<Int> { throw CancellationException("The task was rejected") }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test fun aCancelledCallerStopsThere() = runTest {
        var carriedOn = false
        val job = launch { attempt { awaitCancellation() }; carriedOn = true }
        runCurrent()
        job.cancel()
        job.join()
        assertFalse(carriedOn)
    }

    @Test fun successIsPassedOn() = runTest {
        assertEquals(7, attempt { 7 }.getOrThrow())
    }
}
