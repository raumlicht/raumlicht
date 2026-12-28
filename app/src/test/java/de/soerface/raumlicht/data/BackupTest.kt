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
        File(dir, "photos").mkdirs()
        File(dir, "photos/192.168.1.20.jpg").writeBytes(ByteArray(3000) { (it * 7).toByte() })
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
        Backup.collect(dir).associateWith { File(dir, Backup.diskPath(it)).readBytes() }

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
    fun photosAreKeptOutsideLedmapsButNextToTheirMapsInTheZip() {
        val src = tmp.newFolder("src").also(::sampleFiles)
        assertTrue("ledmaps/192.168.1.20.jpg" in Backup.collect(src))
        val contents = Backup.read(ByteArrayInputStream(export(src)))
        assertTrue("ledmaps/192.168.1.20.jpg" in contents.files.keys)
        val dst = tmp.newFolder("dst")
        File(dst, "photos").mkdirs()
        File(dst, "photos/old.jpg").writeText("old photo")
        Backup.restore(contents, dst)
        assertTrue(File(dst, "photos/192.168.1.20.jpg").exists())
        assertFalse(File(dst, "ledmaps/192.168.1.20.jpg").exists())
        assertFalse(File(dst, "photos/old.jpg").exists())
        assertEquals("old photo", File(dst, "${Backup.PREVIOUS}/photos/old.jpg").readText())
    }

    @Test
    fun photosOfOlderVersionsAreMovedOutOfLedmaps() {
        val dir = tmp.newFolder("old")
        File(dir, "ledmaps").mkdirs()
        File(dir, "ledmaps/a.json").writeText("{}")
        File(dir, "ledmaps/a.jpg").writeText("legacy a")
        File(dir, "ledmaps/b.jpg").writeText("legacy b")
        File(dir, "photos").mkdirs()
        File(dir, "photos/b.jpg").writeText("new b")
        assertEquals(listOf("ledmaps/a.jpg", "ledmaps/a.json", "ledmaps/b.jpg"), Backup.collect(dir))
        val contents = Backup.read(ByteArrayInputStream(export(dir)))
        assertEquals("legacy a", contents.files.getValue("ledmaps/a.jpg").decodeToString())
        assertEquals("new b", contents.files.getValue("ledmaps/b.jpg").decodeToString())
        assertEquals("legacy a", File(dir, "photos/a.jpg").readText())
        assertFalse(File(dir, "ledmaps/a.jpg").exists())
        assertFalse(File(dir, "ledmaps/b.jpg").exists())
        assertTrue(File(dir, "ledmaps/a.json").exists())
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

    @Test
    fun theZipHoldsNoPasswordsOfWledAccessPoints() {
        val src = tmp.newFolder("src").also(::sampleFiles)
        File(src, "rooms.json").writeText(
            """{"rooms":[{"id":"a1","devices":[{"id":"a8032a000001","host":"4.3.2.1","ap":{"ssid":"Kitchen","password":"secret99","open":false,"bssid":"aa:bb:cc:dd:ee:01"},"future":1}]}],"version":1}""",
        )
        val contents = Backup.read(ByteArrayInputStream(export(src)))
        val text = contents.files[Backup.ROOMS]!!.decodeToString()
        assertFalse(text, "secret99" in text)
        val d = contents.rooms!!.rooms.single().devices.single()
        // name, "open" and BSSID stay; the password is unknown after an import
        assertEquals(de.soerface.raumlicht.rooms.ApLink("Kitchen", null, open = false, bssid = "aa:bb:cc:dd:ee:01"), d.ap)
        // fields this version does not know are kept
        assertTrue(text, "\"future\"" in text)
        // the file on the phone keeps it
        assertTrue("secret99" in File(src, "rooms.json").readText())
    }

    @Test
    fun roomsWithoutAnApPasswordAreExportedAsTheyAre() {
        val plain = roomsJson.encodeToByteArray()
        assertArrayEquals(plain, Backup.withoutApPasswords(plain))
        val broken = "{not json".encodeToByteArray()
        assertArrayEquals(broken, Backup.withoutApPasswords(broken))
    }
}
