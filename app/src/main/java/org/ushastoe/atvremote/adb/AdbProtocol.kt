package org.ushastoe.atvremote.adb

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The ADB wire protocol: 24-byte little-endian header followed by an optional payload.
 *
 * Speaking it directly means the phone needs no adb binary — it just opens a TCP socket
 * to port 5555 on the box.
 */
object AdbProtocol {

    const val CNXN = 0x4e584e43
    const val AUTH = 0x48545541
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val CLSE = 0x45534c43
    const val WRTE = 0x45545257

    /** AUTH sub-types. */
    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    const val VERSION = 0x01000000
    const val MAX_PAYLOAD = 256 * 1024

    private const val HEADER_SIZE = 24

    data class Message(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray,
    ) {
        /** Data classes compare arrays by identity, which is never what we want here. */
        override fun equals(other: Any?): Boolean =
            this === other || (other is Message &&
                command == other.command && arg0 == other.arg0 && arg1 == other.arg1 &&
                payload.contentEquals(other.payload))

        override fun hashCode(): Int =
            (((command * 31 + arg0) * 31 + arg1) * 31) + payload.contentHashCode()
    }

    fun write(out: OutputStream, message: Message) {
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(message.command)
        header.putInt(message.arg0)
        header.putInt(message.arg1)
        header.putInt(message.payload.size)
        header.putInt(checksum(message.payload))
        header.putInt(message.command.inv())
        synchronized(out) {
            out.write(header.array())
            if (message.payload.isNotEmpty()) out.write(message.payload)
            out.flush()
        }
    }

    fun read(input: InputStream): Message {
        val header = ByteBuffer.wrap(readFully(input, HEADER_SIZE)).order(ByteOrder.LITTLE_ENDIAN)
        val command = header.int
        val arg0 = header.int
        val arg1 = header.int
        val length = header.int
        header.int // checksum, not verified: modern adb leaves it unchecked
        val magic = header.int

        if (magic != command.inv()) {
            throw IllegalStateException("bad ADB header magic")
        }
        if (length < 0 || length > MAX_PAYLOAD) {
            throw IllegalStateException("implausible ADB payload length $length")
        }

        val payload = if (length == 0) ByteArray(0) else readFully(input, length)
        return Message(command, arg0, arg1, payload)
    }

    /** The header carries a plain byte sum rather than a real CRC. */
    private fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) sum += (b.toInt() and 0xFF)
        return sum
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(buffer, offset, size - offset)
            if (read < 0) throw EOFException("ADB connection closed")
            offset += read
        }
        return buffer
    }

    /** Payloads that are strings are NUL-terminated on the wire. */
    fun cstring(value: String): ByteArray = value.toByteArray(Charsets.UTF_8) + 0
}
