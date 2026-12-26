package de.soerface.raumlicht.usb

import java.io.Closeable
import java.io.IOException

/**
 * Keeps reading a port in the background, like a tty driver does, and keeps what arrives until
 * [read] takes it.
 *
 * WLED's answers (the `v` after every frame) are taken off the ESP as they come: on the
 * ESP32-C3/S3 USB-Serial/JTAG a full send buffer makes WLED's `Serial.print` wait, which stalls
 * its loop. Newer Arduino cores (3.x) also count the port as open only while the host polls it,
 * and WLED ignores serial input while it is not (`if (!(serialCanRX && Serial)) return`).
 * [capacity]: older bytes are dropped when nobody reads.
 */
class InputPump(
    private val readRaw: (ByteArray, Int) -> Int,
    name: String = "usb-serial-in",
    private val capacity: Int = 64 * 1024,
) : Closeable {
    private val lock = Object()
    private val ring = ByteArray(capacity)
    private var head = 0
    private var size = 0
    @Volatile private var error: IOException? = null
    @Volatile private var closed = false

    private val thread = Thread({
        val buf = ByteArray(4096)
        while (!closed) {
            val n = try {
                readRaw(buf, 100)
            } catch (e: IOException) {
                synchronized(lock) {
                    if (!closed) error = e
                    lock.notifyAll()
                }
                break
            } catch (e: Exception) {
                synchronized(lock) {
                    if (!closed) error = IOException(e.message ?: e.toString(), e)
                    lock.notifyAll()
                }
                break
            }
            if (n > 0) synchronized(lock) {
                for (i in 0 until n) {
                    if (size == capacity) {
                        head = (head + 1) % capacity
                        size--
                    }
                    ring[(head + size) % capacity] = buf[i]
                    size++
                }
                lock.notifyAll()
            }
        }
    }, name).apply {
        isDaemon = true
        start()
    }

    /** Takes what has arrived into [dest], waiting up to [timeoutMillis] for the first byte; 0 on timeout. */
    fun read(dest: ByteArray, timeoutMillis: Int): Int = synchronized(lock) {
        val end = System.nanoTime() + timeoutMillis * 1_000_000L
        while (size == 0) {
            error?.let { throw it }
            if (closed) throw IOException("port closed")
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return 0
            lock.wait(left)
        }
        val n = minOf(size, dest.size)
        for (i in 0 until n) dest[i] = ring[(head + i) % capacity]
        head = (head + n) % capacity
        size -= n
        n
    }

    /** Drops what has arrived and not been read. */
    fun clear() = synchronized(lock) {
        head = 0
        size = 0
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
        thread.interrupt()
    }
}
