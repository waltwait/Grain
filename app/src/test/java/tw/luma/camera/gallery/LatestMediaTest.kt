package tw.luma.camera.gallery

import org.junit.Assert.*
import org.junit.Test

class LatestMediaTest {
    private val photo = MediaRow(id = 10, addedSeconds = 100, video = false)
    private val video = MediaRow(id = 11, addedSeconds = 200, video = true)

    @Test fun theNewestOfPhotosAndVideosWins() {
        assertEquals(video, LatestMedia.newest(listOf(photo, video)))
        assertEquals(photo, LatestMedia.newest(listOf(photo, video.copy(addedSeconds = 50))))
    }

    @Test fun aTieIsBrokenByTheHigherId() {
        val sameSecond = photo.copy(id = 12, addedSeconds = 200)
        assertEquals(sameSecond, LatestMedia.newest(listOf(video, sameSecond)))
    }

    @Test fun nothingSavedYetGivesNoThumbnail() {
        assertNull(LatestMedia.newest(emptyList()))
    }

    @Test fun aSingleKindStillWorks() {
        assertEquals(photo, LatestMedia.newest(listOf(photo)))
        assertEquals(video, LatestMedia.newest(listOf(video)))
    }

    @Test fun firstPhotoSkipsOriginalCopiesToPickTheFilmedShot() {
        val rawOriginal = MediaRow(id = 104, addedSeconds = 200, video = false, name = "GRAIN_20270101_000000_000_original.dng")
        val dupOriginal = MediaRow(id = 103, addedSeconds = 200, video = false, name = "GRAIN_20270101_000000_000_original (1).dng")
        val jpgOriginal = MediaRow(id = 102, addedSeconds = 200, video = false, name = "GRAIN_20270101_000000_000_original.jpg")
        val filmed = MediaRow(id = 101, addedSeconds = 200, video = false, name = "GRAIN_20270101_000000_000.jpg")
        assertEquals(filmed, LatestMedia.firstPhoto(sequenceOf(rawOriginal, dupOriginal, jpgOriginal, filmed)))
    }

    @Test fun firstPhotoKeepsOrphanDngAndFallsBackOnlyWhenAllAreOriginals() {
        val orphan = MediaRow(id = 102, addedSeconds = 200, video = false, name = "GRAIN_20270101_000000_000.dng")
        val older = MediaRow(id = 101, addedSeconds = 199, video = false, name = "GRAIN_20261231_235959_000.jpg")
        assertEquals(orphan, LatestMedia.firstPhoto(sequenceOf(orphan, older)))

        val onlyOriginal = MediaRow(id = 201, addedSeconds = 300, video = false, name = "GRAIN_20270101_000000_000_original.dng")
        assertEquals(onlyOriginal, LatestMedia.firstPhoto(sequenceOf(onlyOriginal)))
        assertNull(LatestMedia.firstPhoto(emptySequence()))
    }
}
