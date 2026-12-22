package de.soerface.ledstrip.wled

/**
 * Distributed Display Protocol (http://www.3waylabs.com/ddp/), as received by WLED on UDP 4048.
 *
 * Header (10 bytes):
 * ```
 * 0      flags: 0x40 = version 1, 0x01 = push (display now; only on the last packet of a frame)
 * 1      sequence number in the low nibble, 1..15 (0 = unused)
 * 2      data type: 0x0B = RGB, 8 bit per channel (WLED reads 0x1B as RGBW, anything else as RGB)
 * 3      destination id: 0x01 = default output device
 * 4..7   data offset in bytes, big endian
 * 8..9   data length in bytes, big endian
 * ```
 */
object Ddp {
    const val PORT = 4048
    const val HEADER_SIZE = 10
    const val FLAG_VERSION_1 = 0x40
    const val FLAG_PUSH = 0x01
    const val TYPE_RGB8 = 0x0B
    const val DESTINATION_DEFAULT = 0x01

    /** 480 RGB LEDs per packet: 1440 data + 10 header + 28 IP/UDP bytes fit a 1500 byte MTU. */
    const val MAX_LEDS_PER_PACKET = 480
    const val MAX_DATA_PER_PACKET = MAX_LEDS_PER_PACKET * 3

    /** Next sequence number after [sequence], cycling through 1..15. */
    fun nextSequence(sequence: Int): Int = sequence % 15 + 1

    /** Splits [frame] into DDP packets that all carry [sequence]; the last one has the push flag. */
    fun encode(frame: LedFrame, sequence: Int): List<ByteArray> = encodeRgb(frame.toRgbBytes(), sequence)

    fun encodeRgb(data: ByteArray, sequence: Int): List<ByteArray> {
        require(sequence in 1..15) { "sequence must be 1..15, was $sequence" }
        val packets = ArrayList<ByteArray>(data.size / MAX_DATA_PER_PACKET + 1)
        var offset = 0
        do {
            val length = minOf(MAX_DATA_PER_PACKET, data.size - offset)
            val last = offset + length >= data.size
            val p = ByteArray(HEADER_SIZE + length)
            p[0] = (FLAG_VERSION_1 or if (last) FLAG_PUSH else 0).toByte()
            p[1] = sequence.toByte()
            p[2] = TYPE_RGB8.toByte()
            p[3] = DESTINATION_DEFAULT.toByte()
            p[4] = (offset ushr 24).toByte()
            p[5] = (offset ushr 16).toByte()
            p[6] = (offset ushr 8).toByte()
            p[7] = offset.toByte()
            p[8] = (length ushr 8).toByte()
            p[9] = length.toByte()
            System.arraycopy(data, offset, p, HEADER_SIZE, length)
            packets += p
            offset += length
        } while (offset < data.size)
        return packets
    }

    /** A decoded DDP packet. */
    class Packet(
        val flags: Int,
        val sequence: Int,
        val dataType: Int,
        val destination: Int,
        val offset: Int,
        val data: ByteArray,
    ) {
        val push: Boolean get() = flags and FLAG_PUSH != 0
    }

    /** Decodes a DDP packet, or returns null if it is not one we understand. */
    fun decode(bytes: ByteArray, length: Int = bytes.size): Packet? {
        if (length < HEADER_SIZE) return null
        fun u(i: Int) = bytes[i].toInt() and 0xFF
        val flags = u(0)
        if (flags and 0xC0 != FLAG_VERSION_1) return null
        // 0x10 = timecode present: 4 extra header bytes
        val headerSize = if (flags and 0x10 != 0) HEADER_SIZE + 4 else HEADER_SIZE
        val offset = (u(4) shl 24) or (u(5) shl 16) or (u(6) shl 8) or u(7)
        val dataLength = (u(8) shl 8) or u(9)
        if (offset < 0 || headerSize + dataLength > length) return null
        return Packet(
            flags = flags,
            sequence = u(1) and 0x0F,
            dataType = u(2),
            destination = u(3),
            offset = offset,
            data = bytes.copyOfRange(headerSize, headerSize + dataLength),
        )
    }
}

/**
 * Reassembles DDP packets into frames, like WLED does: data is written into a pixel buffer at its
 * offset, and a frame is complete when a packet with the push flag arrives.
 */
class DdpFrameAssembler(val ledCount: Int) {
    private val buffer = ByteArray(ledCount * 3)

    /** Applies [packet]; returns the complete frame if it had the push flag, else null. */
    fun accept(packet: Ddp.Packet): LedFrame? {
        if (packet.offset < buffer.size) {
            val n = minOf(packet.data.size, buffer.size - packet.offset)
            System.arraycopy(packet.data, 0, buffer, packet.offset, n)
        }
        return if (packet.push) LedFrame.fromRgbBytes(buffer, ledCount) else null
    }
}
