package org.ushastoe.atvremote.adb

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * A live ADB connection to the box, able to run several shell streams at once.
 *
 * One background reader pumps the socket and routes each message to the stream it belongs
 * to, because the device interleaves stream data with its own acknowledgements.
 */
class AdbConnection(private val keyPair: AdbKeyPair) {

    class AuthRequiredException : IOException(
        "Приставка ждёт подтверждения отладки — разрешите подключение на её экране"
    )

    private var socket: Socket? = null
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val nextStreamId = AtomicInteger(1)
    private val connected = CompletableDeferred<Unit>()
    private var readerJob: Job? = null
    private var sentSignature = false

    val isConnected: Boolean
        get() = socket?.isConnected == true && socket?.isClosed == false

    suspend fun connect(scope: CoroutineScope, host: String, port: Int = ADB_PORT) {
        withContext(Dispatchers.IO) {
            val s = Socket()
            s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            s.tcpNoDelay = true
            socket = s

            readerJob = scope.launch(Dispatchers.IO) { readLoop() }

            send(
                AdbProtocol.Message(
                    AdbProtocol.CNXN,
                    AdbProtocol.VERSION,
                    AdbProtocol.MAX_PAYLOAD,
                    // Only the plain `shell:` service is implemented here. Advertising
                    // shell_v2 would invite the daemon to use its framed protocol, which
                    // this client cannot parse.
                    AdbProtocol.cstring("host::"),
                )
            )
            withTimeout(HANDSHAKE_TIMEOUT_MS) { connected.await() }
        }
    }

    /** Opens a stream, e.g. `shell:` for an interactive shell or `shell:cmd` for one command. */
    suspend fun open(destination: String): AdbStream = withContext(Dispatchers.IO) {
        val localId = nextStreamId.getAndIncrement()
        val stream = AdbStream(localId, this@AdbConnection)
        streams[localId] = stream
        send(AdbProtocol.Message(AdbProtocol.OPEN, localId, 0, AdbProtocol.cstring(destination)))
        withTimeout(OPEN_TIMEOUT_MS) { stream.awaitReady() }
        stream
    }

    /**
     * Runs one command and returns everything it printed.
     *
     * The timeout matters: a command that produces its output but never exits — `getevent -p`
     * with no argument does exactly that — would otherwise hold the session forever.
     */
    suspend fun shell(command: String, timeoutMs: Long = SHELL_TIMEOUT_MS): String {
        val stream = open("shell:$command")
        return try {
            withTimeoutOrNull(timeoutMs) { stream.readUntilClosed() }
                ?: throw IOException("Команда не завершилась: ${command.take(40)}")
        } finally {
            stream.close()
        }
    }

    internal fun send(message: AdbProtocol.Message) {
        val out = socket?.getOutputStream() ?: throw IOException("ADB socket is closed")
        AdbProtocol.write(out, message)
    }

    fun close() {
        readerJob?.cancel()
        streams.values.forEach { it.onRemoteClose() }
        streams.clear()
        runCatching { socket?.close() }
        socket = null
    }

    private suspend fun readLoop() {
        val input = socket?.getInputStream() ?: return
        try {
            while (true) {
                val message = AdbProtocol.read(input)
                when (message.command) {
                    AdbProtocol.CNXN -> {
                        // The banner is NUL-terminated on the wire.
                        Log.i(TAG, "connected: ${String(message.payload).trimEnd('\u0000')}")
                        connected.complete(Unit)
                    }

                    AdbProtocol.AUTH -> handleAuth(message)

                    AdbProtocol.OKAY -> streams[message.arg1]?.onReady(message.arg0)

                    AdbProtocol.WRTE -> {
                        val stream = streams[message.arg1]
                        stream?.onData(message.payload)
                        // Every WRTE has to be acknowledged or the device stops sending.
                        send(AdbProtocol.Message(AdbProtocol.OKAY, message.arg1, message.arg0, ByteArray(0)))
                    }

                    // The peer closing a stream needs no reply: adbd treats an extra CLSE
                    // as a protocol error and drops the whole connection.
                    AdbProtocol.CLSE -> streams.remove(message.arg1)?.onRemoteClose()
                }
            }
        } catch (e: IOException) {
            Log.d(TAG, "reader stopped: ${e.message}")
            if (!connected.isCompleted) connected.completeExceptionally(e)
            streams.values.forEach { it.onRemoteClose() }
        }
    }

    private fun handleAuth(message: AdbProtocol.Message) {
        if (message.arg0 != AdbProtocol.AUTH_TOKEN) return

        if (!sentSignature) {
            sentSignature = true
            send(
                AdbProtocol.Message(
                    AdbProtocol.AUTH,
                    AdbProtocol.AUTH_SIGNATURE,
                    0,
                    keyPair.sign(message.payload),
                )
            )
        } else {
            // The device does not know this key yet: offer it, which makes the box show
            // its "allow debugging?" dialog.
            send(
                AdbProtocol.Message(
                    AdbProtocol.AUTH,
                    AdbProtocol.AUTH_RSAPUBLICKEY,
                    0,
                    keyPair.adbPublicKey(),
                )
            )
            if (!connected.isCompleted) {
                connected.completeExceptionally(AuthRequiredException())
            }
        }
    }

    private companion object {
        const val TAG = "AdbConnection"
        const val ADB_PORT = 5555
        const val CONNECT_TIMEOUT_MS = 6_000
        const val HANDSHAKE_TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 8_000L
        const val SHELL_TIMEOUT_MS = 10_000L
    }
}

/** One multiplexed stream inside an [AdbConnection]. */
class AdbStream(
    private val localId: Int,
    private val connection: AdbConnection,
) {
    private var remoteId = 0
    private val ready = CompletableDeferred<Unit>()
    private val data = Channel<ByteArray>(Channel.UNLIMITED)

    /** OKAY doubles as the write acknowledgement once the stream is open. */
    private val writeAcks = Channel<Unit>(Channel.CONFLATED)
    private val writeMutex = Mutex()

    @Volatile
    private var closed = false

    internal suspend fun awaitReady() = ready.await()

    internal fun onReady(remote: Int) {
        remoteId = remote
        if (!ready.isCompleted) {
            ready.complete(Unit)
        } else {
            writeAcks.trySend(Unit)
        }
    }

    internal fun onData(payload: ByteArray) {
        data.trySend(payload)
    }

    internal fun onRemoteClose() {
        closed = true
        ready.completeExceptionally(IOException("stream closed by device"))
        data.close()
    }

    /**
     * Writes a command line and waits for the acknowledgement.
     *
     * ADB allows only one unacknowledged write per stream; firing the next one early makes
     * the daemon drop the whole connection, which showed up as a remote that looked
     * connected but did nothing.
     */
    suspend fun writeLine(line: String): Unit = withContext(Dispatchers.IO) {
        if (closed) throw IOException("stream is closed")
        writeMutex.withLock {
            connection.send(
                AdbProtocol.Message(
                    AdbProtocol.WRTE,
                    localId,
                    remoteId,
                    (line + "\n").toByteArray(Charsets.UTF_8),
                )
            )
            val acked = withTimeoutOrNull(WRITE_ACK_TIMEOUT_MS) { writeAcks.receive() }
            if (acked == null) throw IOException("приставка не подтвердила запись")
        }
    }

    /** Collects output until the device closes the stream. */
    suspend fun readUntilClosed(): String = withContext(Dispatchers.IO) {
        val text = StringBuilder()
        for (chunk in data) {
            text.append(String(chunk, Charsets.UTF_8))
        }
        text.toString()
    }

    /**
     * Throws away whatever the shell has echoed back so far.
     *
     * The key stream's output is never read otherwise, and an unread channel would grow
     * for as long as the app stays connected.
     */
    fun discardPending() {
        while (data.tryReceive().isSuccess) {
            // nothing to do with it
        }
    }

    /** Waits for [marker] to come back from the shell. False means it never arrived. */
    suspend fun awaitMarker(marker: String, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) {
            val seen = StringBuilder()
            for (chunk in data) {
                seen.append(String(chunk, Charsets.UTF_8))
                if (seen.contains(marker)) return@withTimeoutOrNull true
            }
            false
        } ?: false

    fun close() {
        if (closed) return
        closed = true
        runCatching {
            connection.send(AdbProtocol.Message(AdbProtocol.CLSE, localId, remoteId, ByteArray(0)))
        }
        data.close()
    }

    private companion object {
        const val WRITE_ACK_TIMEOUT_MS = 8_000L
    }
}
