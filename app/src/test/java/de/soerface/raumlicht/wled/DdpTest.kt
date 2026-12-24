package de.soerface.raumlicht.wled

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DdpTest {
    private fun header(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun singlePacketFor150Leds() {
        val frame = LedFrame(150) { i -> rgb(i, 0x80, 255 - i) }
        val packets = Ddp.encode(frame, sequence = 3)
        assertEquals(1, packets.size)
        val p = packets[0]
        assertEquals(10 + 450, p.size)
        // flags ver1+push, seq 3, RGB 8 bit, dest 1, offset 0, length 450 (0x01C2)
        assertArrayEquals(header(0x41, 0x03, 0x0B, 0x01, 0, 0, 0, 0, 0x01, 0xC2), p.copyOfRange(0, 10))
        assertArrayEquals(header(0, 0x80, 255, 1, 0x80, 254), p.copyOfRange(10, 16))
        assertArrayEquals(header(149, 0x80, 106), p.copyOfRange(457, 460))
    }

    @Test
    fun splits1000LedsInto480LedPackets() {
        val frame = LedFrame(1000) { i -> i }
        val packets = Ddp.encode(frame, sequence = 15)
        assertEquals(3, packets.size)
        // 480 LEDs = 1440 bytes (0x05A0), offsets in bytes; push only on the last packet
        assertArrayEquals(header(0x40, 0x0F, 0x0B, 0x01, 0, 0, 0, 0, 0x05, 0xA0), packets[0].copyOfRange(0, 10))
        assertArrayEquals(header(0x40, 0x0F, 0x0B, 0x01, 0, 0, 0x05, 0xA0, 0x05, 0xA0), packets[1].copyOfRange(0, 10))
        // 40 LEDs = 120 bytes at offset 2880 (0x0B40)
        assertArrayEquals(header(0x41, 0x0F, 0x0B, 0x01, 0, 0, 0x0B, 0x40, 0x00, 0x78), packets[2].copyOfRange(0, 10))
        assertEquals(1450, packets[0].size)
        assertEquals(1450, packets[1].size)
        assertEquals(130, packets[2].size)
        // LED 480 is the first LED of the second packet: 0x0001E0
        assertArrayEquals(header(0x00, 0x01, 0xE0), packets[1].copyOfRange(10, 13))
    }

    @Test
    fun exactly480LedsIsOnePacket() {
        val packets = Ddp.encode(LedFrame.black(480), 1)
        assertEquals(1, packets.size)
        assertEquals(0x41, packets[0][0].toInt())
    }

    @Test
    fun emptyFrameIsOnePushPacket() {
        val packets = Ddp.encode(LedFrame.black(0), 1)
        assertEquals(1, packets.size)
        assertArrayEquals(header(0x41, 0x01, 0x0B, 0x01, 0, 0, 0, 0, 0, 0), packets[0])
    }

    @Test
    fun sequenceCycles1To15() {
        var s = 0
        val seen = (1..16).map { s = Ddp.nextSequence(s); s }
        assertEquals((1..15).toList() + 1, seen)
    }

    @Test
    fun decodeRoundTripAndAssemble() {
        val frame = LedFrame(1000) { i -> rgb(i % 256, i / 4 % 256, 7) }
        val assembler = DdpFrameAssembler(1000)
        val decoded = Ddp.encode(frame, 5).map { Ddp.decode(it)!! }
        assertNull(assembler.accept(decoded[0]))
        assertNull(assembler.accept(decoded[1]))
        assertTrue(decoded[2].push)
        assertEquals(5, decoded[2].sequence)
        assertEquals(frame, assembler.accept(decoded[2]))
    }

    @Test
    fun decodeRejectsGarbage() {
        assertNull(Ddp.decode(ByteArray(5)))
        assertNull(Ddp.decode(header(0x00, 1, 1, 1, 0, 0, 0, 0, 0, 0))) // version 0
        assertNull(Ddp.decode(header(0x41, 1, 1, 1, 0, 0, 0, 0, 0, 9))) // length beyond packet
    }

    @Test
    fun ledFrameRgbBytesRoundTrip() {
        val frame = LedFrame(3) { listOf(0xFF0000, 0x00FF00, 0x0000FF)[it] }
        assertArrayEquals(header(255, 0, 0, 0, 255, 0, 0, 0, 255), frame.toRgbBytes())
        assertEquals(frame, LedFrame.fromRgbBytes(frame.toRgbBytes()))
    }
}

class DdpRgbwTest {
    @org.junit.Test
    fun rgbwPacketsUseType0x1bAndFourBytesPerLed() {
        val frame = LedFrame(400) { if (it % 2 == 0) 0xFFA040 else 0x00FF00 }
        val packets = Ddp.encode(frame, 1, rgbw = true)
        // 1600 bytes: 1440 + 160
        org.junit.Assert.assertEquals(2, packets.size)
        org.junit.Assert.assertEquals(0x1B, packets[0][2].toInt())
        val first = Ddp.decode(packets[0])!!
        org.junit.Assert.assertEquals(1440, first.data.size)
        // white = min(r, g, b) = 0x40, taken out of each channel
        org.junit.Assert.assertEquals(listOf(0xBF, 0x60, 0x00, 0x40), first.data.take(4).map { it.toInt() and 0xFF })
        org.junit.Assert.assertEquals(listOf(0x00, 0xFF, 0x00, 0x00), first.data.drop(4).take(4).map { it.toInt() and 0xFF })
        org.junit.Assert.assertEquals(4, Ddp.channelsOf(0x1B))
        org.junit.Assert.assertEquals(3, Ddp.channelsOf(0x0B))
        org.junit.Assert.assertEquals(3, Ddp.channelsOf(0x01)) // WLED reads other types as RGB
    }

    @org.junit.Test
    fun assemblerReadsRgbwLikeWled() {
        val frame = LedFrame(400) { (it * 2654435761L).toInt() and 0xFFFFFF }
        val asm = DdpFrameAssembler(400)
        var out: LedFrame? = null
        for (p in Ddp.encode(frame, 3, rgbw = true)) out = asm.accept(Ddp.decode(p)!!) ?: out
        org.junit.Assert.assertEquals(frame, out) // white added back = the original colour
        org.junit.Assert.assertEquals(4, asm.lastChannels)
    }
}
