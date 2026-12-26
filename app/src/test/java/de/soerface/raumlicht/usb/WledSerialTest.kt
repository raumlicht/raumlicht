package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WledSerialTest {
    private fun u(b: Byte) = b.toInt() and 0xFF

    @Test
    fun adalightHeaderAndPayload() {
        val frame = LedFrame(139) { if (it == 0) 0x112233 else if (it == 138) 0xAABBCC else 0 }
        val bytes = WledSerial.adalight(frame)
        assertEquals(6 + 3 * 139, bytes.size)
        assertEquals("Ada", String(bytes, 0, 3, Charsets.US_ASCII))
        // count - 1 = 138 = 0x008a, checksum 0x00 ^ 0x8a ^ 0x55
        assertEquals(0x00, u(bytes[3]))
        assertEquals(0x8A, u(bytes[4]))
        assertEquals(0x00 xor 0x8A xor 0x55, u(bytes[5]))
        assertArrayEquals(byteArrayOf(0x11, 0x22, 0x33), bytes.copyOfRange(6, 9))
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()), bytes.copyOfRange(bytes.size - 3, bytes.size))
    }

    @Test
    fun adalightCountAcrossTheHighByte() {
        val b = WledSerial.adalight(LedFrame.black(257))
        assertEquals(0x01, u(b[3]))
        assertEquals(0x00, u(b[4]))
        assertEquals(0x01 xor 0x00 xor 0x55, u(b[5]))
        val one = WledSerial.adalight(LedFrame.black(1))
        assertEquals(0, u(one[3]))
        assertEquals(0, u(one[4]))
        assertEquals(0x55, u(one[5]))
    }

    @Test
    fun versionAnswer() {
        assertEquals("2612142", WledSerial.parseVersion("WLED 2612142"))
        assertEquals("2612142", WledSerial.parseVersion("ÿ\u0012WLED 2612142"))
        assertNull(WledSerial.parseVersion("Baud is now 230400"))
        assertNull(WledSerial.parseVersion("Ada"))
    }

    @Test
    fun baudCommands() {
        assertEquals(0xB0, u(WledSerial.baudCommand(115_200)!!))
        assertEquals(0xB1, u(WledSerial.baudCommand(230_400)!!))
        assertEquals(0xB5, u(WledSerial.baudCommand(921_600)!!))
        assertEquals(0xB7, u(WledSerial.baudCommand(1_500_000)!!))
        assertNull(WledSerial.baudCommand(9_600))
    }

    @Test
    fun rateForLedCount() {
        // 139 LEDs * 3 B (+ 6) * 10 bit * 50 fps = 211500 bit/s
        assertEquals(230_400, WledSerial.rateFor(139))
        assertEquals(230_400, WledSerial.rateFor(10))
        assertEquals(460_800, WledSerial.rateFor(300))
        assertEquals(921_600, WledSerial.rateFor(600))
        assertEquals(921_600, WledSerial.rateFor(2000)) // fewer fps then
        assertEquals(19, WledSerial.wireMillis(WledSerial.frameBytes(139), 230_400))
    }

    @Test
    fun jsonCommandHasTheByteWledDiscards() {
        val b = WledSerial.jsonCommand("{\"v\":true}")
        assertEquals("{\"v\":true}\n", String(b, Charsets.UTF_8))
        assertThrows(IllegalArgumentException::class.java) { WledSerial.jsonCommand("v") }
    }

    @Test
    fun replyParsing() {
        assertNull(WledSerial.parseReply("Baud is now 230400"))
        assertNull(WledSerial.parseReply("{\"state\":{\"on\":tr")) // cut off
        val r = WledSerial.parseReply("""{"state":{"on":true,"bri":12},"info":{"name":"X","leds":{"count":42},"mac":"a8032a1b2c3d","brand":"WLED","ver":"16.1.0"}}""")!!
        assertEquals(42, r.info.leds.count)
        assertEquals("a8032a1b2c3d", r.info.mac)
        assertTrue(r.state.on)
        val e = assertThrows(UsbWledException::class.java) { WledSerial.parseReply("{\"error\":3}") }
        assertTrue(e.message!!.startsWith("USB:"))
    }

    @Test
    fun linesAcrossReads() {
        val r = LineReader()
        assertEquals(emptyList<String>(), r.feed("WLED 26".toByteArray()))
        assertEquals(listOf("WLED 2612142", "Ada"), r.feed("12142\r\nAda\nBa".toByteArray()))
        assertEquals(listOf("Baud"), r.feed("ud\n".toByteArray()))
    }
}
