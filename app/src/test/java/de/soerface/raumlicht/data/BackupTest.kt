package de.soerface.raumlicht.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val roomsJson = """{"rooms":[{"id":"a1","name":"Living room","devices":[{"id":"d1","host":"192.168.1.20","ledCount":60}],"storageKey":"room-a1"}],"currentRoomId":"a1","version":1}"""

    private fun sampleFiles(dir: File) {
        File(dir, "rooms.json").writeText(roomsJson)
        File(dir, "colors.json").writeText("""{"colors":[16711680]}""")
        File(dir, "ledmaps").mkdirs()
        File(dir, "ledmaps/192.168.1.20.json").writeText("""{"ledCount":60}""")
        File(dir, "ledmaps/192.168.1.20.3d.json").writeText("""{"x":NaN}""")
        File(dir, "ledmaps/192.168.1.20.jpg").writeBytes(ByteArray(3000) { (it * 7).toByte() })
        File(dir, "paint").mkdirs()
        File(dir, "paint/room-a1.json").writeText("""{"colors":[1,2,3]}""")
        File(dir, "paint/room-a1~d1.json").writeText("""{"colors":[4]}""")
        File(dir, "paths").mkdirs()
        File(dir, "paths/room-a1.json").writeText("""{"paths":[]}""")
        File(dir, "presets").mkdirs()
        File(dir, "presets/room-a1.json").writeText("""{"presets":[]}""")
        // not backed up
        File(dir, "rooms.json.tmp").writeText("x")
        File(dir, "presets/room-a1.json.bad").writeText("x")
        File(dir, "datastore").mkdirs()
        File(dir, "datastore/settings.preferences_pb").writeText("x")
    }

    private fun export(dir: File, manifest: BackupManifest = BackupManifest(app = "test", appVersion = "0.1.1-abc", createdAt = 1234)): ByteArray =
        ByteArrayOutputStream().also { Backup.write(dir, manifest, it) }.toByteArray()

    private fun tree(dir: File): Map<String, ByteArray> =
        Backup.collect(dir).associateWith { File(dir, it).readBytes() }

    @Test
    fun roundTripRestoresAllFilesAndSettings() {
        val src = tmp.newFolder("src").also(::sampleFiles)
        val settings = BackupSettings(host = "10.0.0.5", musicLatencyMs = 120, colorCorrection = false)
        val bytes = export(src, BackupManifest(app = "de.soerface.ledstrip", appVersion = "0.1.95-abc", createdAt = 42, settings = settings))

        val contents = Backup.read(ByteArrayInputStream(bytes))
        assertEquals(settings, contents.manifest.settings)
        assertEquals(Backup.VERSION, contents.manifest.version)
        assertEquals("de.soerface.ledstrip", contents.manifest.app)
        assertEquals(listOf("Living room"), contents.rooms!!.rooms.map { it.name })
        assertEquals(2, contents.mapCount)

        val dst = tmp.newFolder("dst")
        Backup.restore(contents, dst)
        val expected = tree(src)
        val actual = tree(dst)
        assertEquals(expected.keys, actual.keys)
        expected.forEach { (k, v) -> assertArrayEquals(k, v, actual.getValue(k)) }
        assertEquals(9, expected.size)
        assertFalse(File(dst, "rooms.json.tmp").exists())
    }

    @Test
    fun restoreReplacesAndKeepsThePreviousFilesAside() {
        val src = tmp.newFolder("src").also(::sampleFiles)
        val contents = Backup.read(ByteArrayInputStream(export(src)))

        val dst = tmp.newFolder("dst")
        File(dst, "rooms.json").writeText("old rooms")
        File(dst, "paint").mkdirs()
        File(dst, "paint/old.json").writeText("old paint")
        File(dst, "settings-unrelated.txt").writeText("stays")
        Backup.restore(contents, dst)

        assertEquals(roomsJson, File(dst, "rooms.json").readText())
        assertFalse("parts are replaced, not merged", File(dst, "paint/old.json").exists())
        assertEquals("old rooms", File(dst, "${Backup.PREVIOUS}/rooms.json").readText())
        assertEquals("old paint", File(dst, "${Backup.PREVIOUS}/paint/old.json").readText())
        assertEquals("stays", File(dst, "settings-unrelated.txt").readText())
        assertFalse(File(dst, "import-staging").exists())
    }

    @Test
    fun emptyAppExportsAnEmptyBackup() {
        val src = tmp.newFolder("src")
        val contents = Backup.read(ByteArrayInputStream(export(src)))
        assertTrue(contents.files.isEmpty())
        assertEquals(null, contents.rooms)
        val dst = tmp.newFolder("dst")
        File(dst, "rooms.json").writeText("old")
        Backup.restore(contents, dst)
        assertFalse(File(dst, "rooms.json").exists())
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.encodeToByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun assertInvalid(bytes: ByteArray, contains: String) {
        try {
            Backup.read(ByteArrayInputStream(bytes))
            fail("expected InvalidBackup")
        } catch (e: Backup.InvalidBackup) {
            assertTrue(e.message, e.message!!.contains(contains))
        }
    }

    @Test
    fun rejectsWhatIsNotABackup() {
        assertInvalid("hello".encodeToByteArray(), "Raumlicht backup")
        assertInvalid(zip("files/rooms.json" to "{}"), "no manifest")
        assertInvalid(zip("manifest.json" to """{"format":"other","version":1}"""), "format")
        assertInvalid(zip("manifest.json" to """{"format":"raumlicht-backup","version":99}"""), "newer version")
        assertInvalid(zip("manifest.json" to "{{"), "damaged")
    }

    @Test
    fun rejectsPathsOutsideTheBackedUpParts() {
        val m = "manifest.json" to """{"format":"raumlicht-backup","version":1}"""
        assertInvalid(zip(m, "files/../evil.json" to "x"), "unexpected file")
        assertInvalid(zip(m, "files/ledmaps/../../evil" to "x"), "unexpected file")
        assertInvalid(zip(m, "files/datastore/settings.preferences_pb" to "x"), "unexpected file")
        assertInvalid(zip(m, "files//abs" to "x"), "unexpected file")
        assertInvalid(zip(m, "files/rooms.json/x" to "x"), "unexpected file")
        assertInvalid(zip(m, "files/ledmaps" to "x"), "unexpected file")
        // unknown entries outside files/ (a later version's extras) are ignored
        assertEquals(1, Backup.read(ByteArrayInputStream(zip(m, "extra.txt" to "x", "files/colors.json" to "{}"))).files.size)
    }

    @Test
    fun allowedPaths() {
        assertTrue(Backup.isAllowed("rooms.json"))
        assertTrue(Backup.isAllowed("ledmaps/a_b.3d.json"))
        assertTrue(Backup.isAllowed("paint/room-x~d1.json"))
        assertFalse(Backup.isAllowed("/rooms.json"))
        assertFalse(Backup.isAllowed("ledmaps\\x"))
        assertFalse(Backup.isAllowed("paint/./x"))
        assertFalse(Backup.isAllowed("other.json"))
    }
}
