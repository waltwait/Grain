package tw.luma.camera.raw

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.lut.LutEncoding
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class RawQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private fun job(time: String) = RawJob(time, null, 1f, LutEncoding.SRGB, 0f, 0f, 0f, "RATIO_4_3", null, 0)

    /** A queue whose develop and orphan steps record their calls and answer with the job's time. */
    private class Harness(scope: TestScope, val dir: File, var fail: Boolean = false, val gate: CompletableDeferred<Unit>? = null,
        free: Long = 1L shl 40, var failures: Int = 0, val failure: () -> Throwable = { IllegalStateException("develop failed") }) {
        val developed = mutableListOf<String>()
        val kept = mutableListOf<String>()
        val events = mutableListOf<RawQueue.Event<String>>()
        val queue = RawQueue(dir, scope.backgroundScope,
            develop = { job, dng ->
                developed += job.time; check(dng.exists()); gate?.await()
                if (fail || failures-- > 0) throw failure()
                job.time
            },
            orphan = { dng, time -> check(dng.exists()); kept += time; "kept-$time" },
            usableBytes = { free })
        init { scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { queue.events.toList(events) } }

        /** What the camera does: the DNG is written to the capture file, then the job is queued. */
        fun shoot(time: String, job: RawJob) { queue.captureFile(time).writeText("dng $time"); queue.enqueue(job) }
    }

    private fun harness(scope: TestScope, fail: Boolean = false, gate: CompletableDeferred<Unit>? = null, free: Long = 1L shl 40,
        failures: Int = 0, failure: () -> Throwable = { IllegalStateException("develop failed") }) =
        Harness(scope, folder.newFolder(), fail, gate, free, failures, failure)

    @Test fun successDeletesTheJobFiles() = runTest {
        val h = harness(this)
        h.shoot("t1", job("t1"))
        runCurrent()
        assertEquals(listOf("t1"), h.developed)
        assertEquals(listOf<RawQueue.Event<String>>(RawQueue.Event.Saved("t1")), h.events)
        assertTrue(h.dir.listFiles()!!.isEmpty())
        assertEquals(0, h.queue.pending.value)
    }

    @Test fun failureKeepsFilesAndCountsAnAttempt() = runTest {
        val h = harness(this, fail = true)
        h.shoot("t1", job("t1"))
        runCurrent()
        assertEquals(listOf("t1"), h.developed)
        assertTrue(h.queue.dngFile("t1").exists())
        assertEquals(1, RawJob.fromJson(File(h.dir, "t1.json").readText())!!.attempts)
        assertTrue(h.events.isEmpty())
        assertEquals("Still waiting for its next try", 1, h.queue.pending.value)
    }

    @Test fun aFailedDevelopmentIsRetriedSoon() = runTest {
        val h = harness(this, failures = 1)
        h.shoot("t1", job("t1"))
        runCurrent()
        assertTrue(h.events.isEmpty())
        advanceTimeBy(RawQueue.RETRY_DELAY_MS); runCurrent()
        assertEquals(listOf("t1", "t1"), h.developed)
        assertEquals(listOf<RawQueue.Event<String>>(RawQueue.Event.Saved("t1")), h.events)
        assertTrue(h.dir.listFiles()!!.isEmpty())
        assertEquals(0, h.queue.pending.value)
    }

    @Test fun aDevelopmentThatNeverEndsHasAlreadyCountedAnAttempt() = runTest {
        // A development that takes the process down must not be retried at every start for ever.
        val h = harness(this, gate = CompletableDeferred())
        h.shoot("t1", job("t1"))
        runCurrent()
        assertEquals(1, RawJob.fromJson(File(h.dir, "t1.json").readText())!!.attempts)
    }

    @Test fun anUnsupportedDngIsKeptAtOnce() = runTest {
        val h = harness(this, fail = true, failure = { UnsupportedDngException("compressed") })
        h.shoot("t1", job("t1"))
        runCurrent()
        assertEquals(listOf("t1"), h.developed)
        assertEquals(listOf("t1"), h.kept)
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun aBrokenJobDoesNotStopTheQueue() = runTest {
        val h = harness(this)
        // t1's job cannot be read, t2's cannot be rewritten; t3 still develops.
        h.queue.dngFile("t1").writeText("dng"); File(h.dir, "t1.json").mkdirs()
        h.queue.dngFile("t2").writeText("dng"); File(h.dir, "t2.json").writeText(job("t2").toJson())
        h.queue.dngFile("t3").writeText("dng"); File(h.dir, "t3.json").writeText(job("t3").toJson())
        h.queue.resume()
        // Planted after resume() has cleared leftovers, so t2's job cannot be rewritten when its turn comes.
        File(h.dir, "t2.json.tmp/x").apply { parentFile!!.mkdirs(); writeText("x") }
        runCurrent()
        assertEquals(listOf("t1"), h.kept)
        assertEquals(listOf("t3"), h.developed)
        assertEquals(0, h.queue.pending.value)
    }

    @Test fun thirdFailureKeepsTheDngInTheGallery() = runTest {
        val h = harness(this, fail = true)
        h.shoot("t1", job("t1"))
        runCurrent()
        advanceTimeBy(RawQueue.RETRY_DELAY_MS); runCurrent()
        assertTrue(h.kept.isEmpty())
        advanceTimeBy(RawQueue.RETRY_DELAY_MS); runCurrent()
        assertEquals(listOf("t1", "t1", "t1"), h.developed)
        assertEquals(listOf("t1"), h.kept)
        assertEquals(listOf<RawQueue.Event<String>>(RawQueue.Event.Kept("kept-t1")), h.events)
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun resumeRunsOldestFirst() = runTest {
        val h = harness(this)
        for (time in listOf("20261207_120000_000", "20261207_090000_000", "20261207_100000_000")) {
            h.queue.dngFile(time).writeText("dng")
            File(h.dir, "$time.json").writeText(job(time).toJson())
        }
        h.queue.resume()
        runCurrent()
        assertEquals(listOf("20261207_090000_000", "20261207_100000_000", "20261207_120000_000"), h.developed)
    }

    @Test fun resumeTreatsADngWithoutJsonAsAnOrphan() = runTest {
        val h = harness(this)
        h.queue.dngFile("t1").writeText("dng")
        File(h.dir, "t2.json").writeText("{broken")
        h.queue.dngFile("t2").writeText("dng")
        h.queue.resume()
        runCurrent()
        assertTrue(h.developed.isEmpty())
        assertEquals(listOf("t1", "t2"), h.kept)
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun resumeKeepsACaptureWhoseJobWasNeverWritten() = runTest {
        // CameraX renames a finished DNG into place, so a capture file is always whole.
        val h = harness(this)
        h.queue.captureFile("t1").writeText("dng")
        File(h.dir, "t3.json").writeText(job("t3").toJson())
        h.queue.resume()
        runCurrent()
        assertTrue(h.developed.isEmpty())
        assertEquals(listOf("t1"), h.kept)
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun resumeClearsTemporaryFilesCutOffMidWrite() = runTest {
        val h = harness(this)
        File(h.dir, "CameraX0b7d4c1e-2f3a-4d5b-9c6e-7f8091a2b3c4.part").writeText("half a dng")
        File(h.dir, "t9.json.tmp").writeText("{")
        h.queue.resume()
        runCurrent()
        assertTrue(h.developed.isEmpty())
        assertTrue(h.kept.isEmpty())
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun resumeFinishesACaptureWhoseJobWasWritten() = runTest {
        val h = harness(this)
        h.queue.captureFile("t1").writeText("dng")
        File(h.dir, "t1.json").writeText(job("t1").toJson())
        h.queue.resume()
        runCurrent()
        assertEquals(listOf("t1"), h.developed)
        assertTrue(h.dir.listFiles()!!.isEmpty())
    }

    @Test fun refusesWhenFullOrLowOnSpace() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = harness(this, gate = gate)
        assertTrue(h.queue.canAccept())
        repeat(RawQueue.MAX_PENDING) { h.shoot("t$it", job("t$it")) }
        runCurrent()
        assertFalse(h.queue.canAccept())
        gate.complete(Unit)
        runCurrent()
        assertTrue(h.queue.canAccept())
        assertFalse(harness(this, free = 100L shl 20).queue.canAccept())
        assertTrue(harness(this, free = 300L shl 20).queue.canAccept())
    }

    @Test fun aFreshInstallWithNoQueueFolderYetAcceptsAPhoto() = runTest {
        // File.usableSpace is 0 for a folder that does not exist, which read as a full phone on the first RAW shot.
        val dir = File(folder.root, "raw-queue")
        val queue = RawQueue<String>(dir, backgroundScope, develop = { job, _ -> job.time }, orphan = { _, time -> time })
        assertTrue(queue.canAccept())
    }

    @Test fun pendingCountsQueuedAndRunningJobs() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = harness(this, gate = gate)
        h.shoot("t1", job("t1"))
        h.shoot("t2", job("t2"))
        runCurrent()
        assertEquals(2, h.queue.pending.value)
        assertEquals(listOf("t1"), h.developed)
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, h.queue.pending.value)
        assertEquals(listOf("t1", "t2"), h.developed)
    }

    @Test fun aJobAlreadyQueuedIsNotRunTwice() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = harness(this, gate = gate)
        h.shoot("t1", job("t1"))
        h.queue.resume()
        runCurrent()
        assertEquals(1, h.queue.pending.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("t1"), h.developed)
    }

    @Test fun adoptedPhotoSkipsDevelopAndDeletesFiles() = runTest {
        val dir = folder.newFolder()
        val developed = mutableListOf<String>()
        val kept = mutableListOf<String>()
        val events = mutableListOf<RawQueue.Event<String>>()
        val queue = RawQueue(dir, backgroundScope,
            develop = { job, _ -> developed += job.time; job.time },
            orphan = { _, time -> kept += time; "kept-$time" },
            adopted = { time, _ -> "adopted-$time" })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { queue.events.toList(events) }
        queue.dngFile("t1").writeText("dng")
        File(dir, "t1.json").writeText(job("t1").toJson())
        queue.resume()
        runCurrent()
        assertTrue(developed.isEmpty())
        assertTrue(kept.isEmpty())
        assertEquals(listOf<RawQueue.Event<String>>(RawQueue.Event.Saved("adopted-t1")), events)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(0, queue.pending.value)
    }

    @Test fun adoptedPhotoRescuesEvenAfterMaxAttemptsOrMissingJob() = runTest {
        val dir = folder.newFolder()
        val kept = mutableListOf<String>()
        val events = mutableListOf<RawQueue.Event<String>>()
        val queue = RawQueue(dir, backgroundScope,
            develop = { job, _ -> job.time },
            orphan = { _, time -> kept += time; "kept-$time" },
            adopted = { time, _ -> "adopted-$time" })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { queue.events.toList(events) }
        queue.dngFile("t1").writeText("dng")
        File(dir, "t1.json").writeText(job("t1").copy(attempts = RawQueue.MAX_ATTEMPTS).toJson())
        queue.dngFile("t2").writeText("dng") // Missing json
        queue.resume()
        runCurrent()
        assertTrue(kept.isEmpty())
        assertEquals(listOf<RawQueue.Event<String>>(RawQueue.Event.Saved("adopted-t1"), RawQueue.Event.Saved("adopted-t2")), events)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun waitingUntilReadyDoesNotCountAnAttempt() = runTest {
        val dir = folder.newFolder()
        val gate = CompletableDeferred<Unit>()
        val developed = mutableListOf<String>()
        val queue = RawQueue(dir, backgroundScope,
            develop = { job, _ -> developed += job.time; job.time },
            orphan = { _, time -> time },
            ready = { gate.await(); true })
        queue.captureFile("t1").writeText("dng")
        queue.enqueue(job("t1"))
        runCurrent()
        assertTrue(developed.isEmpty())
        assertEquals("Waiting for ready must not count an attempt", 0, RawJob.fromJson(File(dir, "t1.json").readText())!!.attempts)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("t1"), developed)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun notReadyRetriesLaterWithoutBurningAttemptsAndUnblocksNextJob() = runTest {
        val dir = folder.newFolder()
        val developed = mutableListOf<String>()
        var filmReady = false
        val queue = RawQueue(dir, backgroundScope,
            develop = { job, _ -> developed += job.time; job.time },
            orphan = { _, time -> time },
            ready = { job -> job.lutId == null || filmReady })
        // t1 needs a film that is not ready yet; t2 has no film.
        queue.dngFile("t1").writeText("dng"); File(dir, "t1.json").writeText(job("t1").copy(lutId = "film").toJson())
        queue.dngFile("t2").writeText("dng"); File(dir, "t2.json").writeText(job("t2").toJson())
        queue.resume()
        runCurrent()
        assertEquals("Plain photo must not block behind missing film", listOf("t2"), developed)
        assertEquals(0, RawJob.fromJson(File(dir, "t1.json").readText())!!.attempts)

        // Repeat timeouts do not burn t1 into an orphan.
        repeat(4) {
            advanceTimeBy(RawQueue.RETRY_DELAY_MS)
            runCurrent()
        }
        assertEquals(0, RawJob.fromJson(File(dir, "t1.json").readText())!!.attempts)
        assertTrue(queue.dngFile("t1").exists())

        filmReady = true
        advanceTimeBy(RawQueue.RETRY_DELAY_MS)
        runCurrent()
        assertEquals(listOf("t2", "t1"), developed)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(0, queue.pending.value)
    }

    @Test fun awaitLutsSkipsWaitWithoutFilterAndTimesOutWithFilter() = runTest {
        val luts = MutableStateFlow<((String) -> CubeLut?)?>(null)
        assertTrue("No-filter photo returns immediately without LUTs", awaitLuts(null, luts, timeoutMs = 1_000L))
        assertFalse("Filmed photo times out when LUTs stay null", awaitLuts("fuji", luts, timeoutMs = 500L))

        val resolve: (String) -> CubeLut? = { null }
        backgroundScope.launch {
            kotlinx.coroutines.delay(200L)
            luts.value = resolve
        }
        assertTrue("Filmed photo resumes as soon as LUTs arrive", awaitLuts("fuji", luts, timeoutMs = 1_000L))
    }
}
