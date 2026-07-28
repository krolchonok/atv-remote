package org.ushastoe.atvremote.adb

import android.content.Context
import android.util.Log
import org.ushastoe.atvremote.RemoteAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Drives the box over ADB.
 *
 * Key presses go in as raw Linux input events through `sendevent`. The obvious
 * `input keyevent` costs a full second per press on this hardware because it starts a JVM
 * every time; writing to the input device directly costs about a tenth of that.
 */
class AdbRemote(context: Context) {

    enum class Status { Disconnected, Connecting, Connected, AuthRequired, Failed }

    enum class Outcome { AuthRequired, GaveUp }

    data class State(
        val status: Status = Status.Disconnected,
        val deviceName: String? = null,
        val inputDevice: String? = null,
        /** Null when the box has no alphabetic keyboard, so typing has to go the slow way. */
        val typingDevice: String? = null,
        /** Set when characters had to be dropped because the box cannot produce them. */
        val droppedCharacters: Boolean = false,
        val error: String? = null,
    )

    private val keyPair = AdbKeyPair(context)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var connection: AdbConnection? = null

    @Volatile
    private var keyStream: AdbStream? = null

    @Volatile
    private var inputDevice: String? = null

    /** Android key label -> scan code, read from the chosen device's own key layout. */
    @Volatile
    private var keyLayout: Map<String, Int> = emptyMap()

    @Volatile
    private var typingDevice: String? = null

    /**
     * Whether the typing device can hold shift. On this hardware the only device with a
     * character map does not declare KEY_LEFTSHIFT, and the kernel drops key codes a
     * device never advertised — so capitals and symbols have to take the slow path.
     */
    @Volatile
    private var typingCanShift = false

    @Volatile
    private var allDevices: List<InputDevice> = emptyList()

    /** Device path -> numeric key codes the kernel will accept for it. */
    @Volatile
    private var capabilities: Map<String, Set<Int>> = emptyMap()

    private val pendingLock = Any()
    private var pendingDelete = 0
    private val pendingInsert = StringBuilder()
    private var flushJob: Job? = null

    /** Keeps the connection up until cancelled. */
    suspend fun run(scope: CoroutineScope, host: String): Outcome {
        var backoffMs = MIN_BACKOFF_MS
        var failures = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(status = Status.Connecting, error = null) }
            try {
                session(scope, host)
                failures = 0
                backoffMs = MIN_BACKOFF_MS
                _state.update { it.copy(status = Status.Disconnected) }
            } catch (e: AdbConnection.AuthRequiredException) {
                _state.update { it.copy(status = Status.AuthRequired, error = e.message) }
                return Outcome.AuthRequired
            } catch (e: IOException) {
                failures++
                Log.d(TAG, "session with $host ended", e)
                _state.update {
                    it.copy(status = Status.Failed, error = describe(e))
                }
                if (failures >= MAX_FAILURES) return Outcome.GaveUp
            } finally {
                teardown()
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private suspend fun session(scope: CoroutineScope, host: String) {
        val adb = AdbConnection(keyPair)
        adb.connect(scope, host)
        connection = adb

        val model = adb.shell("getprop ro.product.model").trim().ifBlank { null }
        resolveInputDevice(adb)
        resolveTypingDevice()

        // One long-lived shell carries every key press; opening a stream per press would
        // add a round trip each time.
        keyStream = adb.open("shell:")
        Log.d(TAG, "control shell opened")

        _state.update {
            it.copy(
                status = Status.Connected,
                deviceName = model,
                inputDevice = inputDevice,
                typingDevice = typingDevice,
                error = null,
            )
        }

        heartbeat(adb)
    }

    /**
     * Keeps proving the link actually works.
     *
     * A TCP socket whose peer has vanished still reports itself as connected — Java only
     * ever sets that flag once, at connect time — so a phone that slept through a Wi-Fi
     * reconnect would sit there showing "connected" while every key press fell into a dead
     * socket. Asking the shell to echo something back is the only honest check.
     */
    private suspend fun heartbeat(adb: AdbConnection): Nothing {
        val stream = keyStream ?: throw IOException("Нет управляющего потока")
        while (true) {
            currentCoroutineContext().ensureActive()
            delay(HEARTBEAT_INTERVAL_MS)

            stream.discardPending()
            Log.d(TAG, "heartbeat: writing")
            stream.writeLine("echo $HEARTBEAT_MARKER")
            Log.d(TAG, "heartbeat: written, waiting for marker")
            if (!stream.awaitMarker(HEARTBEAT_MARKER, HEARTBEAT_TIMEOUT_MS)) {
                throw IOException("Приставка перестала отвечать")
            }
            Log.d(TAG, "heartbeat: ok")
            if (!adb.isConnected) throw IOException("Соединение с приставкой закрыто")
        }
    }

    /**
     * Works out where to inject and which scan codes to use.
     *
     * Scan codes are not portable: this box maps HOME to 102 and play/pause to 119, where
     * the generic layout uses 172 and 164. So rather than guessing, the device's own key
     * layout file is read and the mapping is built from it. Everything is resolved afresh on
     * each connection — /dev/input numbering shifts between reboots and the node belonging
     * to a Bluetooth remote disappears along with that remote.
     */
    private suspend fun resolveInputDevice(adb: AdbConnection) {
        val devices = parseInputDevices(adb.shell("dumpsys input"))
        val layouts = readKeyLayouts(adb, devices.mapNotNull { it.keyLayoutFile }.distinct())

        // Each device is queried by name: `getevent -p` with no argument prints everything
        // and then keeps the stream open, which stalls the whole session.
        capabilities = parseCapabilities(
            adb.shell(devices.joinToString("; ") { "getevent -p '${it.path}'" })
        )

        // A device needs both halves to be useful: its layout has to name the key, and the
        // kernel has to accept that code — undeclared codes are dropped silently. Several
        // devices here share one layout file, so the layout alone cannot tell them apart.
        fun usableKeys(device: InputDevice): Int {
            val layout = layouts[device.keyLayoutFile] ?: return 0
            val supported = capabilities[device.path].orEmpty()
            return ACTION_LABELS.values.count { label -> layout[label] in supported }
        }

        val best = devices.maxWithOrNull(
            compareBy<InputDevice> { usableKeys(it) }.thenByDescending { it.index }
        )

        allDevices = devices
        inputDevice = best?.path
        keyLayout = best?.let { layouts[it.keyLayoutFile] }.orEmpty()
        Log.i(
            TAG,
            "injecting into ${inputDevice} using ${best?.keyLayoutFile} " +
                "(${best?.let(::usableKeys)} of ${ACTION_LABELS.size} keys)",
        )
    }

    /** Numeric key codes each device actually reports, from `getevent -p`. */
    private fun parseCapabilities(output: String): Map<String, Set<Int>> {
        val result = mutableMapOf<String, MutableSet<Int>>()
        var path: String? = null
        var inKeySection = false

        for (line in output.lineSequence()) {
            ADD_DEVICE.find(line)?.let {
                path = it.groupValues[1]
                inKeySection = false
                return@let
            }
            when {
                KEY_SECTION.containsMatchIn(line) -> inKeySection = true
                // Any other section header ends the key list.
                SECTION.containsMatchIn(line) -> inKeySection = false
            }
            if (!inKeySection) continue

            val codes = result.getOrPut(path ?: continue) { mutableSetOf() }
            HEX_CODE.findAll(line).forEach { codes.add(it.value.toInt(16)) }
        }
        return result
    }

    private fun parseInputDevices(dump: String): List<InputDevice> {
        val devices = mutableListOf<InputDevice>()
        var classes = 0L
        var path: String? = null

        for (line in dump.lineSequence()) {
            CLASSES.find(line)?.let { classes = it.groupValues[1].toLong(16) }
            PATH.find(line)?.let { path = it.groupValues[1] }
            // KeyLayoutFile closes a device block: everything needed has been seen by then.
            KEY_LAYOUT.find(line)?.let { match ->
                path?.let { devices += InputDevice(it, classes, match.groupValues[1]) }
                path = null
                classes = 0
            }
        }
        return devices
    }

    /** Reads the referenced layout files in one round trip and parses `key <code> <LABEL>`. */
    private suspend fun readKeyLayouts(
        adb: AdbConnection,
        files: List<String>,
    ): Map<String, Map<String, Int>> {
        if (files.isEmpty()) return emptyMap()

        val command = files.joinToString("; ") { "echo '$LAYOUT_SEPARATOR$it'; cat '$it' 2>/dev/null" }
        val output = adb.shell(command)

        val result = mutableMapOf<String, Map<String, Int>>()
        var current: String? = null
        var entries = mutableMapOf<String, Int>()

        for (line in output.lineSequence()) {
            val header = line.trim().removePrefix(LAYOUT_SEPARATOR)
            if (header != line.trim()) {
                current?.let { result[it] = entries }
                current = header
                entries = mutableMapOf()
                continue
            }
            KEY_ENTRY.find(line)?.let { match ->
                val code = match.groupValues[1].toIntOrNull() ?: return@let
                // Layouts often list several codes for one label; the first one wins.
                entries.putIfAbsent(match.groupValues[2], code)
            }
        }
        current?.let { result[it] = entries }
        return result
    }

    private data class InputDevice(
        val path: String,
        val classes: Long,
        val keyLayoutFile: String?,
    ) {
        val index: Int = path.substringAfter("event", "").toIntOrNull() ?: Int.MAX_VALUE
        val isAlphabetic: Boolean = classes and CLASS_ALPHAKEY != 0L
    }

    /** A character as the keyboard produces it: a key, possibly with shift held. */
    private data class KeyStroke(val code: Int, val shift: Boolean)

    /**
     * Finds a device Android treats as a real keyboard.
     *
     * Letter key codes only become characters if the device carries the ALPHAKEY class —
     * it is what gives it a character map. An infrared or D-pad style keypad accepts the
     * same key codes happily and silently produces no text, which is exactly what went
     * wrong before.
     */
    private fun resolveTypingDevice() {
        val found = allDevices.firstOrNull { it.isAlphabetic }?.path
        typingDevice = found

        // The kernel silently drops key codes a device never advertised, so whether shift
        // is usable has to come from the device's own capability list.
        typingCanShift = KEY_LEFTSHIFT in capabilities[found].orEmpty()

        Log.i(
            TAG,
            "typing through ${found ?: "input text (no alphabetic keyboard present)"}" +
                if (found != null) ", shift=${if (typingCanShift) "keys" else "input text"}" else "",
        )
    }

    /** A character can be injected raw only if the typing device can actually produce it. */
    private fun isMappable(ch: Char): Boolean {
        val key = CHAR_KEYS[ch] ?: return false
        return typingCanShift || !key.shift
    }

    fun sendAction(scope: CoroutineScope, action: RemoteAction) {
        val stream = keyStream ?: return
        val device = inputDevice
        val scanCode = ACTION_LABELS[action]?.let { keyLayout[it] }

        val command = if (device != null && scanCode != null) {
            "sendevent $device 1 $scanCode 1; sendevent $device 0 0 0; " +
                "sendevent $device 1 $scanCode 0; sendevent $device 0 0 0"
        } else {
            // This device's layout has no scan code for the key: fall back to the slow but
            // universal path.
            "input keyevent ${ANDROID_CODES[action]}"
        }

        scope.launch(Dispatchers.IO) {
            runCatching { stream.writeLine(command) }
                .onFailure { onTransportFailure("key press", it) }
        }
    }

    /**
     * A failed write means the link is gone, whatever the socket claims. Dropping the
     * connection makes the session loop notice and reconnect, instead of leaving the user
     * with a remote that looks connected and does nothing.
     */
    private fun onTransportFailure(what: String, cause: Throwable) {
        Log.d(TAG, "$what failed, dropping connection: ${cause.message}")
        runCatching { connection?.close() }
    }

    /**
     * Applies one editing step: delete [deleteCount] characters, then type [insert].
     *
     * Everything is packed into a single shell line so that a burst of typing costs one
     * round trip rather than one per character.
     */
    fun type(scope: CoroutineScope, deleteCount: Int, insert: String) {
        if (deleteCount == 0 && insert.isEmpty()) return

        val fastPath = synchronized(pendingLock) {
            // Backspaces cancel out characters still waiting to be sent.
            var remaining = deleteCount
            while (remaining > 0 && pendingInsert.isNotEmpty()) {
                pendingInsert.deleteCharAt(pendingInsert.length - 1)
                remaining--
            }
            pendingDelete += remaining
            pendingInsert.append(insert)
            pendingInsert.all(::isMappable)
        }

        flushJob?.cancel()
        flushJob = scope.launch(Dispatchers.IO) {
            // Key codes are cheap, so send them as they come. Anything that needs
            // `input text` costs about a second per call, so let the typist finish a word
            // first and send it in one go.
            if (!fastPath) delay(SLOW_TYPING_DELAY_MS)
            flushTyping()
        }
    }

    private suspend fun flushTyping() {
        val stream = keyStream ?: return
        val (deleteCount, insert) = synchronized(pendingLock) {
            val snapshot = pendingDelete to pendingInsert.toString()
            pendingDelete = 0
            pendingInsert.setLength(0)
            snapshot
        }
        if (deleteCount == 0 && insert.isEmpty()) return

        val keyboard = typingDevice

        // Neither raw key codes nor `input text` can produce anything outside the box's
        // key character map — `input text` actually throws on non-ASCII — so those
        // characters are dropped rather than silently swallowed by a failing command.
        val typable = insert.filter { it.code in PRINTABLE_ASCII || it in CHAR_KEYS }
        if (typable.length != insert.length) {
            _state.update { it.copy(droppedCharacters = true) }
        }
        if (typable.isEmpty() && deleteCount == 0) return

        val mappable = typable.all(::isMappable)
        val insertText = typable

        val command = buildString {
            if (keyboard != null) {
                repeat(deleteCount) { appendTap(keyboard, KEY_BACKSPACE) }
            } else {
                repeat(deleteCount) {
                    if (isNotEmpty()) append("; ")
                    append("input keyevent 67")
                }
            }
            if (keyboard != null && mappable) {
                for (ch in insertText) {
                    val key = CHAR_KEYS.getValue(ch)
                    if (key.shift) appendShiftedTap(keyboard, key.code) else appendTap(keyboard, key.code)
                }
            } else if (insertText.isNotEmpty()) {
                if (isNotEmpty()) append("; ")
                append("input text \"${escapeForInputText(insertText)}\"")
            }
        }

        if (command.isBlank()) return
        // Deliberately logs sizes only — this stream can carry passwords.
        Log.d(TAG, "type: delete=$deleteCount insert=${insertText.length} raw=${keyboard != null && mappable}")
        runCatching { stream.writeLine(command) }
            .onFailure { onTransportFailure("typing", it) }
    }

    private fun StringBuilder.appendTap(device: String, code: Int) {
        if (isNotEmpty()) append("; ")
        append("sendevent $device 1 $code 1; sendevent $device 0 0 0")
        append("; sendevent $device 1 $code 0; sendevent $device 0 0 0")
    }

    private fun StringBuilder.appendShiftedTap(device: String, code: Int) {
        if (isNotEmpty()) append("; ")
        append("sendevent $device 1 $KEY_LEFTSHIFT 1; sendevent $device 0 0 0")
        append("; sendevent $device 1 $code 1; sendevent $device 0 0 0")
        append("; sendevent $device 1 $code 0; sendevent $device 0 0 0")
        append("; sendevent $device 1 $KEY_LEFTSHIFT 0; sendevent $device 0 0 0")
    }

    private fun escapeForInputText(text: String): String = text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("$", "\\$")
        .replace(" ", "%s")

    /** Runs an arbitrary shell command on the box; handy for the extra tasks to come. */
    suspend fun shell(command: String): String =
        connection?.shell(command) ?: throw IOException("Нет соединения с приставкой")

    private fun teardown() {
        runCatching { keyStream?.close() }
        keyStream = null
        runCatching { connection?.close() }
        connection = null
    }

    private fun describe(e: IOException): String = when {
        e.message?.contains("ECONNREFUSED") == true ->
            "Приставка не принимает adb-подключение. Проверьте, что включена отладка по сети."

        else -> e.message ?: "Нет связи с приставкой"
    }

    private companion object {
        const val TAG = "AdbRemote"
        const val MIN_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val MAX_FAILURES = 5
        const val HEARTBEAT_INTERVAL_MS = 12_000L
        const val HEARTBEAT_TIMEOUT_MS = 6_000L
        const val HEARTBEAT_MARKER = "atv-alive"

        val ADD_DEVICE = Regex("""add device \d+: (\S+)""")
        val KEY_SECTION = Regex("""^\s+KEY \(0001\):""")
        val SECTION = Regex("""^\s+(?!KEY \(0001\))[A-Z]+ \(\d+\):|^\s+input props:""")
        val HEX_CODE = Regex("""\b[0-9a-f]{4}\b""")
        val CLASSES = Regex("""Classes:\s*0x([0-9a-fA-F]+)""")
        val PATH = Regex("""Path:\s*(/dev/input/\S+)""")
        val KEY_LAYOUT = Regex("""KeyLayoutFile:\s*(\S+)""")
        val KEY_ENTRY = Regex("""^\s*key\s+(\d+)\s+([A-Z0-9_]+)""")
        const val LAYOUT_SEPARATOR = "###LAYOUT###"

        /** INPUT_DEVICE_CLASS_ALPHAKEY — the bit that gives a device a character map. */
        const val CLASS_ALPHAKEY = 0x2L

        /** How long to wait for the typist to pause before paying for an `input text` call. */
        const val SLOW_TYPING_DELAY_MS = 450L

        /** What `input text` can actually deliver on this box. */
        val PRINTABLE_ASCII = 32..126

        const val KEY_BACKSPACE = 14
        const val KEY_LEFTSHIFT = 42

        /** Linux key codes for a US layout, which is what the box's keypad reports. */
        private val UNSHIFTED = mapOf(
            '1' to 2, '2' to 3, '3' to 4, '4' to 5, '5' to 6,
            '6' to 7, '7' to 8, '8' to 9, '9' to 10, '0' to 11,
            '-' to 12, '=' to 13, '\t' to 15,
            'q' to 16, 'w' to 17, 'e' to 18, 'r' to 19, 't' to 20,
            'y' to 21, 'u' to 22, 'i' to 23, 'o' to 24, 'p' to 25,
            '[' to 26, ']' to 27, '\n' to 28,
            'a' to 30, 's' to 31, 'd' to 32, 'f' to 33, 'g' to 34,
            'h' to 35, 'j' to 36, 'k' to 37, 'l' to 38,
            ';' to 39, '\'' to 40, '`' to 41, '\\' to 43,
            'z' to 44, 'x' to 45, 'c' to 46, 'v' to 47, 'b' to 48,
            'n' to 49, 'm' to 50, ',' to 51, '.' to 52, '/' to 53,
            ' ' to 57,
        )

        /** Symbols that need shift on the same physical key. */
        private val SHIFTED = mapOf(
            '!' to 2, '@' to 3, '#' to 4, '$' to 5, '%' to 6,
            '^' to 7, '&' to 8, '*' to 9, '(' to 10, ')' to 11,
            '_' to 12, '+' to 13, '{' to 26, '}' to 27,
            ':' to 39, '"' to 40, '~' to 41, '|' to 43,
            '<' to 51, '>' to 52, '?' to 53,
        )

        val CHAR_KEYS: Map<Char, KeyStroke> = buildMap {
            UNSHIFTED.forEach { (char, code) -> put(char, KeyStroke(code, shift = false)) }
            UNSHIFTED.forEach { (char, code) ->
                if (char.isLetter()) put(char.uppercaseChar(), KeyStroke(code, shift = true))
            }
            SHIFTED.forEach { (char, code) -> put(char, KeyStroke(code, shift = true)) }
        }

        /**
         * Android key labels as they appear in `.kl` files. The scan code behind each label
         * is read from the device, because vendors pick their own: this box puts HOME on
         * 102 and play/pause on 119, where the generic layout uses 172 and 164.
         */
        val ACTION_LABELS = mapOf(
            RemoteAction.Up to "DPAD_UP",
            RemoteAction.Down to "DPAD_DOWN",
            RemoteAction.Left to "DPAD_LEFT",
            RemoteAction.Right to "DPAD_RIGHT",
            RemoteAction.Ok to "DPAD_CENTER",
            RemoteAction.Back to "BACK",
            RemoteAction.Home to "HOME",
            RemoteAction.Menu to "MENU",
            RemoteAction.Apps to "APP_SWITCH",
            RemoteAction.Search to "SEARCH",
            RemoteAction.Settings to "SETTINGS",
            RemoteAction.Power to "POWER",
            RemoteAction.VolumeUp to "VOLUME_UP",
            RemoteAction.VolumeDown to "VOLUME_DOWN",
            RemoteAction.Mute to "VOLUME_MUTE",
            RemoteAction.PlayPause to "MEDIA_PLAY_PAUSE",
            RemoteAction.Rewind to "MEDIA_REWIND",
            RemoteAction.Forward to "MEDIA_FAST_FORWARD",
        )

        /** Android key codes for the fallback path, including keys with no Linux name. */
        val ANDROID_CODES = mapOf(
            RemoteAction.Up to 19,
            RemoteAction.Down to 20,
            RemoteAction.Left to 21,
            RemoteAction.Right to 22,
            RemoteAction.Ok to 23,
            RemoteAction.Back to 4,
            RemoteAction.Home to 3,
            RemoteAction.Menu to 82,
            RemoteAction.Apps to 187,
            RemoteAction.Search to 84,
            RemoteAction.Settings to 176,
            RemoteAction.Power to 26,
            RemoteAction.VolumeUp to 24,
            RemoteAction.VolumeDown to 25,
            RemoteAction.Mute to 164,
            RemoteAction.PlayPause to 85,
            RemoteAction.Rewind to 89,
            RemoteAction.Forward to 90,
        )
    }
}
