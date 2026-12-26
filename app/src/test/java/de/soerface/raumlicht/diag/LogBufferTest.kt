package de.soerface.raumlicht.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class LogBufferTest {
    private var now = 1_766_790_000_123L // 2025-12-26 23:00:00.123 UTC

    private fun buffer(lines: Int = 5, chars: Int = 10_000) = LogBuffer(lines, chars, clock = { now }, zone = ZoneOffset.UTC)

    @Test
    fun entriesHaveTimeLevelAndTag() {
        val log = buffer()
        log.add('W', "ddp", "send failed: EPERM")
        assertEquals(listOf("2025-12-26 23:00:00.123 W ddp: send failed: EPERM"), log.lines())
    }

    @Test
    fun furtherLinesAreIndented() {
        val log = buffer()
        log.add('I', "calibration", "Per frame (11 frames):\r\ntotal avg 167\n")
        assertEquals("2025-12-26 23:00:00.123 I calibration: Per frame (11 frames):\n    total avg 167", log.lines().single())
    }

    @Test
    fun keepsTheNewestLines() {
        val log = buffer(lines = 3)
        repeat(5) { log.add('I', "t", "line $it"); now += 1_000 }
        assertEquals(listOf("line 2", "line 3", "line 4"), log.lines().map { it.substringAfter("t: ") })
        assertEquals(2L, log.dropped)
        assertTrue(log.text().startsWith("(2 older entries dropped)\n"))
    }

    @Test
    fun keepsWithinTheCharacterLimit() {
        val log = buffer(lines = 1_000, chars = 200)
        repeat(20) { log.add('I', "t", "x".repeat(30)) }
        assertTrue(log.lines().sumOf { it.length + 1 } <= 200)
        assertTrue(log.lines().isNotEmpty())
    }

    @Test
    fun textHasTheHeaderFirst() {
        val log = buffer()
        log.add('I', "app", "start")
        val text = log.text(listOf("Raumlicht 0.1.160", "== Log =="))
        assertEquals("Raumlicht 0.1.160\n== Log ==\n\n2025-12-26 23:00:00.123 I app: start\n", text)
    }

    @Test
    fun secretsAreScrubbed() {
        val log = buffer()
        log.add('I', "poll", """{"wifi":{"ssid":"Flur","psk":"geheim123"},"Token" : "abc","mac":"30eda05a2fbc"}""")
        val line = log.lines().single()
        assertFalse(line, "geheim123" in line)
        assertFalse(line, "abc\"" in line)
        // what helps (SSID, MAC) stays
        assertTrue("Flur" in line && "30eda05a2fbc" in line)
    }

    @Test
    fun clearEmptiesIt() {
        val log = buffer()
        log.add('I', "t", "a")
        log.clear()
        assertEquals(0, log.size)
    }
}
