package tw.luma.camera.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luma.camera.raw.DngSpec
import tw.luma.camera.raw.DngTestWriter
import tw.luma.camera.storage.ImageFormat

class ViewerDecodeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aDngGrainCanReadIsShownByGrainNotThePhonesDecoder() {
        // The phone's decoder ignores the Orientation of a DNG without a JPEG preview, as DngCreator writes them.
        val grain = folder.newFile().also { DngTestWriter.write(it, DngSpec(IntArray(48) { 200 + it })) }
        assertTrue(ViewerDecode.developsItself(ImageFormat.DNG, grain))
        val compressed = folder.newFile().also { DngTestWriter.write(it, DngSpec(IntArray(48) { 200 + it }, compression = 7)) }
        assertFalse("Another camera's DNG is left to the phone", ViewerDecode.developsItself(ImageFormat.DNG, compressed))
        assertFalse(ViewerDecode.developsItself("image/jpeg", grain))
    }
}
