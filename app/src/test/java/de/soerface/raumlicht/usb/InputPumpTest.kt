package de.soerface.raumlicht.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class InputPumpTest {
    /** A port whose reads return what the test queues (and keep polling meanwhile). */
    private class Port {
        val queue = LinkedBlockingQueue<ByteArray>()
        @Volatile var reads = 0
        @Volatile var gone = false
        fun read(buf: ByteArray, timeout: Int): Int {
            reads++
            if (gone) throw IOException("USB device gone")
            val b = queue.poll(timeout.toLong(), TimeUnit.MILLISECONDS) ?: return 0
            b.copyInto(buf)
            return b.size
        }
    }

    @Test
    fun keepsReadingWhileNobodyAsks() {
        // the C3's USB-Serial/JTAG takes our data only while the host polls it
        val port = Port()
        InputPump(port::read).use {
            Thread.sleep(350)
            assertEquals(true, port.reads >= 3)
        }
    }

    @Test
    fun keepsWhatArrivesUntilRead() {
        val port = Port()
        InputPump(port::read).use { pump ->
            port.queue.put("WLED ".toByteArray())
            port.queue.put("2612142\r\n".toByteArray())
            Thread.sleep(100)
            val buf = ByteArray(64)
            var text = ""
            while (true) {
                val n = pump.read(buf, 200)
                if (n == 0) break
                text += String(buf, 0, n)
            }
            assertEquals("WLED 2612142\r\n", text)
        }
    }

    @Test
    fun clearDropsUnreadInputAndATimeoutReadsNothing() {
        val port = Port()
        InputPump(port::read).use { pump ->
            port.queue.put("old".toByteArray())
            Thread.sleep(100)
            pump.clear()
            assertEquals(0, pump.read(ByteArray(16), 50))
        }
    }

    @Test
    fun aPortErrorReachesTheReader() {
        val port = Port()
        InputPump(port::read).use { pump ->
            port.gone = true
            assertThrows(IOException::class.java) { pump.read(ByteArray(16), 1_000) }
        }
    }
}
