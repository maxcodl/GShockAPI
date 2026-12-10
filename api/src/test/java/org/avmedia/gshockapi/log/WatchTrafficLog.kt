package org.avmedia.gshockapi.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.avmedia.gshockapi.casio.CommandTable
import java.util.concurrent.atomic.AtomicLong

/**
 * Live developer telemetry for BLE traffic, button presses, and link state.
 * Always keeps a bounded in-memory ring buffer of structured [Entry] items; when
 * [developerLoggingEnabled] is true, each entry is also mirrored to [LibraryLog].
 */
object WatchTrafficLog {
    enum class Direction {
        BUTTON,
        TX,
        RX,
        LINK,
    }

    data class Entry(
        val id: Long,
        val timestampMs: Long,
        val direction: Direction,
        val code: Int?,
        val label: String,
        val hex: String,
        val success: Boolean?,
        val detail: String,
    )

    private const val MAX_ENTRIES = 600
    private val nextId = AtomicLong(1L)
    private val lock = Any()
    private val buffer = ArrayDeque<Entry>(MAX_ENTRIES)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    @Volatile var developerLoggingEnabled: Boolean = false

    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val opcodeNames: Map<Int, String> by lazy {
        CommandTable.specs.associate { it.code to it.name }
    }

    fun opcodeName(code: Int?): String? = code?.let { opcodeNames[it and 0xFF] }

    fun formatBytes(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    fun formatOpcode(code: Int?): String = code?.let { "0x%02X".format(it and 0xFF) } ?: "--"

    fun recordButton(
        code: Int?,
        label: String,
        hex: String,
        success: Boolean,
        detail: String,
    ) = record(Direction.BUTTON, code, label, hex, success, detail)

    fun recordTx(
        code: Int?,
        label: String,
        hex: String,
        success: Boolean,
        detail: String,
    ) = record(Direction.TX, code, label, hex, success, detail)

    fun recordRx(
        code: Int?,
        label: String,
        hex: String,
        success: Boolean?,
        detail: String,
    ) = record(Direction.RX, code, label, hex, success, detail)

    fun recordLink(
        label: String,
        detail: String,
        success: Boolean? = null,
    ) = record(Direction.LINK, null, label, "", success, detail)

    private fun record(
        direction: Direction,
        code: Int?,
        label: String,
        hex: String,
        success: Boolean?,
        detail: String,
    ) {
        val entry =
            Entry(
                id = nextId.getAndIncrement(),
                timestampMs = clock(),
                direction = direction,
                code = code,
                label = label,
                hex = hex.trim(),
                success = success,
                detail = detail,
            )
        synchronized(lock) {
            while (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
        if (developerLoggingEnabled) {
            val status =
                when (success) {
                    true -> "OK"
                    false -> "FAIL"
                    null -> "INFO"
                }
            val hexPart = if (entry.hex.isNotEmpty()) " [${entry.hex}]" else ""
            LibraryLog.log(
                LibraryLog.Source.Watch,
                "[DEV ${direction.name} $status] ${entry.label} (${entry.detail})$hexPart",
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }
}
