package ly.anoma.hex.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HexBackupTest {
    private fun roundTrip(contents: BackupContents): BackupContents {
        val out = ByteArrayOutputStream()
        HexBackup.write(out, contents)
        return HexBackup.read(ByteArrayInputStream(out.toByteArray()))
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test fun everyKindOfSettingComesBackAsItWas() {
        val speech = mapOf("words" to "Hex\nAnomaly", "count" to 3, "seen" to 1_700_000_000_000L, "scale" to 1.25f,
            "learnFixes" to true, "languages" to setOf("en", "ja"), "empty" to "", "long" to "あ".repeat(70_000))
        val read = roundTrip(BackupContents(mapOf("speech" to speech, "typing" to mapOf("layout" to "en")), emptyMap()))
        assertEquals(speech, read.settings["speech"])
        assertEquals(mapOf("layout" to "en"), read.settings["typing"])
    }

    @Test fun keptFilesAndMozcsProfileComeBack() {
        val files = mapOf("files/imported-words.txt" to "Hex\n".toByteArray(),
            "nobackup/writing-samples.json" to "[]".toByteArray(),
            "nobackup/mozc/profile/user_history.db" to byteArrayOf(0, 1, 2, -1),
            "nobackup/mozc/profile/sub/segment.db" to byteArrayOf(9))
        val read = roundTrip(BackupContents(emptyMap(), files))
        assertEquals(files.keys, read.files.keys)
        files.forEach { (name, bytes) -> assertArrayEquals(bytes, read.files[name]) }
    }

    @Test fun onlyKeptPlacesAreAllowed() {
        assertTrue(HexBackup.allowedFile("files/imported-words.txt"))
        assertTrue(HexBackup.allowedFile("nobackup/mozc/profile/user_history.db"))
        assertFalse(HexBackup.allowedFile("nobackup/mozc/profile/../mozc.data"))
        assertFalse(HexBackup.allowedFile("nobackup/mozc/profile//x"))
        assertFalse(HexBackup.allowedFile("nobackup/mozc/mozc.data"))
        assertFalse(HexBackup.allowedFile("nobackup/clipboard-history.json"))
        assertFalse(HexBackup.allowedFile("files/../shared_prefs/speech.xml"))
    }

    @Test(expected = HexBackup.NotABackup::class) fun aZipWithoutTheManifestIsNotABackup() {
        HexBackup.read(zip("files/imported-words.txt" to "Hex".toByteArray()))
    }

    @Test(expected = HexBackup.NotABackup::class) fun aBackupThatWritesOutsideItsPlacesIsRefused() {
        HexBackup.read(zip("hex-backup" to "Hex backup 1\n".toByteArray(), "nobackup/mozc/profile/../../evil" to byteArrayOf(1)))
    }

    @Test(expected = HexBackup.NotABackup::class) fun aSettingsFileNotInTheListIsRefused() {
        HexBackup.read(zip("hex-backup" to "Hex backup 1\n".toByteArray(), "settings/feedback" to HexBackup.encode(mapOf("install_id" to "x"))))
    }

    @Test(expected = HexBackup.NotABackup::class) fun somethingThatIsntAZipIsNotABackup() {
        HexBackup.read(ByteArrayInputStream("Hex, not a backup".toByteArray()))
    }

    @Test(expected = HexBackup.NotABackup::class) fun cutShortSettingsAreRefused() {
        val bytes = HexBackup.encode(mapOf("words" to "Hex"))
        HexBackup.read(zip("hex-backup" to "Hex backup 1\n".toByteArray(), "settings/speech" to bytes.copyOf(bytes.size - 1)))
    }
}
