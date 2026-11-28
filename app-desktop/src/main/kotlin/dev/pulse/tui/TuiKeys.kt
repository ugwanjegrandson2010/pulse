package dev.pulse.tui

/** A decoded key press. [Press.text] is non-empty for printable input (filter typing). */
enum class Key {
    UP, DOWN, LEFT, RIGHT, TAB, SHIFT_TAB, ENTER, ESC, BACKSPACE,
    HOME, END, PGUP, PGDN, CTRL_C, CTRL_L, OTHER
}

data class Press(val key: Key, val text: String = "")

/**
 * Incremental decoder: bytes from the terminal in, key presses out. Handles escape sequences
 * that arrive split across reads (arrows as `ESC [ A` in one read or three), lone `Esc` via a
 * 60 ms timeout, and multi-byte UTF-8 input. Pure logic — the selftest drives it directly.
 */
class KeyDecoder(private val nowMs: () -> Long = System::currentTimeMillis) {

    private var pending = ByteArray(0)
    private var escAtMs = Long.MIN_VALUE

    fun feed(data: ByteArray, len: Int): List<Press> {
        if (len <= 0) return emptyList()
        pending += data.copyOf(len)
        if (pending[0] == ESC) {
            if (escAtMs == Long.MIN_VALUE) escAtMs = nowMs()
        } else {
            escAtMs = Long.MIN_VALUE
        }
        return parse(force = false)
    }

    /** Called by the loop after a read timeout: a lone ESC held this long is a real Esc key. */
    fun flush(): List<Press> = parse(force = true)

    private fun parse(force: Boolean): List<Press> {
        val out = ArrayList<Press>()
        var i = 0
        while (i < pending.size) {
            val b = pending[i]
            if (b == ESC) {
                val consumed = parseEsc(i, force, out)
                if (consumed < 0) break // incomplete sequence, wait for more bytes or timeout
                i += consumed
                continue
            }
            when (b.toInt()) {
                0x03 -> { out += Press(Key.CTRL_C); i++ }
                0x0C -> { out += Press(Key.CTRL_L); i++ }
                0x09 -> { out += Press(Key.TAB); i++ }
                0x0D, 0x0A -> { out += Press(Key.ENTER); i++ }
                0x7F, 0x08 -> { out += Press(Key.BACKSPACE); i++ }
                else -> {
                    // Compare unsigned: a Byte is signed, so `b < 0x20` would swallow every byte
                    // with the high bit set and drop all non-ASCII input.
                    if ((b.toInt() and 0xFF) < 0x20) { i++; continue } // other control bytes: ignore
                    val n = utf8Len(b)
                    if (n < 0) { i++; continue } // stray continuation byte
                    if (i + n > pending.size) {
                        if (force) i = pending.size else break
                        continue
                    }
                    out += Press(Key.OTHER, String(pending, i, n, Charsets.UTF_8))
                    i += n
                }
            }
        }
        // Trim exactly once, here: [parseEsc] only reports how many bytes it consumed.
        pending = if (i == 0) pending else pending.copyOfRange(i, pending.size)
        // The ESC-timeout clock only applies while an ESC still leads the buffer.
        if (pending.isEmpty() || pending[0] != ESC) escAtMs = Long.MIN_VALUE
        return out
    }

    /**
     * Parses an escape sequence at [i]. Returns bytes consumed, or -1 when the sequence is
     * incomplete and still worth waiting for. Never mutates [pending]: [parse] trims once, so a
     * lone ESC and a half-arrived CSI cannot both consume the same byte.
     */
    private fun parseEsc(i: Int, force: Boolean, out: MutableList<Press>): Int {
        val timedOut = force && nowMs() - escAtMs >= ESC_LONE_MS
        if (i + 1 >= pending.size) {
            if (timedOut) { out += Press(Key.ESC); return 1 }
            return -1
        }
        when (pending[i + 1].toInt().toChar()) {
            '[' -> {
                var j = i + 2
                while (j < pending.size && isCsiParam(pending[j])) j++
                if (j >= pending.size) {
                    if (timedOut) { out += Press(Key.ESC); return 1 }
                    return -1 // CSI still arriving
                }
                val finalByte = pending[j].toInt().toChar()
                val params = String(pending, i + 2, j - (i + 2), Charsets.US_ASCII)
                out += csiKey(finalByte, params)
                return j + 1 - i
            }
            'O' -> {
                if (i + 3 > pending.size) {
                    if (timedOut) { out += Press(Key.ESC); return 1 }
                    return -1
                }
                out += when (pending[i + 2].toInt().toChar()) {
                    'A' -> Press(Key.UP); 'B' -> Press(Key.DOWN)
                    'C' -> Press(Key.RIGHT); 'D' -> Press(Key.LEFT)
                    'H' -> Press(Key.HOME); 'F' -> Press(Key.END)
                    else -> Press(Key.OTHER, "")
                }
                return 3
            }
            else -> {
                // Alt + key: the ESC is its own key, and the next byte parses normally.
                out += Press(Key.ESC)
                return 1
            }
        }
    }

    private fun csiKey(finalByte: Char, params: String): Press = when (finalByte) {
        'A' -> Press(Key.UP); 'B' -> Press(Key.DOWN)
        'C' -> Press(Key.RIGHT); 'D' -> Press(Key.LEFT)
        'Z' -> Press(Key.SHIFT_TAB)
        'H' -> Press(Key.HOME); 'F' -> Press(Key.END)
        '~' -> when (params.substringBefore(';')) {
            "1", "7" -> Press(Key.HOME)
            "4", "8" -> Press(Key.END)
            "5" -> Press(Key.PGUP)
            "6" -> Press(Key.PGDN)
            else -> Press(Key.OTHER, "")
        }
        else -> Press(Key.OTHER, "")
    }

    /** CSI parameter bytes: digits, ';' and '?' — stop at the final byte. */
    private fun isCsiParam(b: Byte): Boolean {
        val c = b.toInt().toChar()
        return c in '0'..'9' || c == ';' || c == '?'
    }

    /** UTF-8 sequence length from the lead byte; -1 for a stray continuation/invalid byte. */
    private fun utf8Len(b: Byte): Int = when (val c = b.toInt() and 0xFF) {
        in 0x00..0x7F -> 1
        in 0xC2..0xDF -> 2
        in 0xE0..0xEF -> 3
        in 0xF0..0xF4 -> 4
        else -> -1
    }

    companion object {
        private const val ESC: Byte = 0x1B
        private const val ESC_LONE_MS = 60L
    }
}
