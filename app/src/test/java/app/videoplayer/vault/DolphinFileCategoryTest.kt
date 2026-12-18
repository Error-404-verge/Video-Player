package app.videoplayer.vault

import org.junit.Assert.assertEquals
import org.junit.Test

class DolphinFileCategoryTest {
    @Test
    fun newExtensionsMapToTheirDedicatedCategories() {
        assertEquals(DolphinFileCategory.VIDEO, DolphinFileCategory.fromEncryptedName("12.div"))
        assertEquals(DolphinFileCategory.IMAGE, DolphinFileCategory.fromEncryptedName("4.gmi"))
        assertEquals(DolphinFileCategory.AUDIO, DolphinFileCategory.fromEncryptedName("9.dua"))
        assertEquals(DolphinFileCategory.DOCUMENT, DolphinFileCategory.fromEncryptedName("2.cod"))
        assertEquals(DolphinFileCategory.OTHER, DolphinFileCategory.fromEncryptedName("3.hto"))
    }

    @Test
    fun legacyPvidFilesRemainInTheVideoCategory() {
        assertEquals(DolphinFileCategory.VIDEO, DolphinFileCategory.fromEncryptedName("old-backup.pvid"))
    }
}
