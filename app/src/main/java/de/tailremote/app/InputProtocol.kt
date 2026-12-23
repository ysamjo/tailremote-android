package de.tailremote.app

import java.nio.ByteBuffer

/**
 * Binäres Input-Protokoll des TailRemote-Hosts (siehe web/input-sender.js im
 * Upstream-Repo): Little-Endian, Koordinaten als u16-Festkomma (0..1 -> 0..65535).
 */
object InputProtocol {

    const val OP_MOUSE_MOVE = 0x01
    const val OP_MOUSE_DOWN = 0x02
    const val OP_MOUSE_UP = 0x03
    const val OP_WHEEL = 0x04
    const val OP_KEY_DOWN = 0x05
    const val OP_KEY_UP = 0x06
    const val OP_TEXT = 0x07
    const val OP_MAGNIFY = 0x08

    const val MOD_SHIFT = 1
    const val MOD_CTRL = 2
    const val MOD_ALT = 4
    const val MOD_META = 8
    const val MOD_CAPS = 16

    private var seq = 0

    private fun nextSeq(): Int {
        seq = (seq + 1) and 0x7FFFFFFF
        if (seq == 0) seq = 1
        return seq
    }

    private fun u16(norm: Float): Int =
        (norm.coerceIn(0f, 1f) * 65535f).toInt().coerceIn(0, 65535)

    /** [op][mods][u16 x][u16 y][u32 seq] */
    fun mouseMove(x: Float, y: Float, mods: Int): ByteArray {
        val b = ByteArray(10)
        b[0] = OP_MOUSE_MOVE.toByte()
        b[1] = mods.toByte()
        putU16(b, 2, u16(x))
        putU16(b, 4, u16(y))
        putU32(b, 6, nextSeq())
        return b
    }

    /** [op][mods][button][u16 x][u16 y][u32 seq] */
    fun mouseButton(down: Boolean, button: Int, x: Float, y: Float, mods: Int): ByteArray {
        val b = ByteArray(11)
        b[0] = (if (down) OP_MOUSE_DOWN else OP_MOUSE_UP).toByte()
        b[1] = mods.toByte()
        b[2] = button.toByte()
        putU16(b, 3, u16(x))
        putU16(b, 5, u16(y))
        putU32(b, 7, nextSeq())
        return b
    }

    /** [op][mods][flags][u16 x][u16 y][f32 dx][f32 dy] — flags: bit0 pixelMode, bit1 hasCoords */
    fun wheel(dx: Float, dy: Float, x: Float?, y: Float, mods: Int): ByteArray {
        val hasCoords = x != null
        val b = ByteArray(15)
        b[0] = OP_WHEEL.toByte()
        b[1] = mods.toByte()
        b[2] = ((1 or (if (hasCoords) 2 else 0)).toByte())
        putU16(b, 3, if (hasCoords) u16(x!!) else 0)
        putU16(b, 5, if (hasCoords) u16(y) else 0)
        putF32(b, 7, dx)
        putF32(b, 11, dy)
        return b
    }

    /** [op][mods][repeat][len][utf8 webCode] */
    fun key(down: Boolean, webCode: String, mods: Int, repeat: Boolean): ByteArray? {
        val utf = webCode.toByteArray(Charsets.UTF_8)
        if (utf.isEmpty() || utf.size > 255) return null
        val b = ByteArray(4 + utf.size)
        b[0] = (if (down) OP_KEY_DOWN else OP_KEY_UP).toByte()
        b[1] = mods.toByte()
        b[2] = if (repeat) 1 else 0
        b[3] = utf.size.toByte()
        utf.copyInto(b, 4)
        return b
    }

    /** [op][u16 len][utf8] */
    fun text(text: String): ByteArray? {
        val utf = text.toByteArray(Charsets.UTF_8)
        if (utf.isEmpty() || utf.size > 0xFFFF) return null
        val b = ByteArray(3 + utf.size)
        b[0] = OP_TEXT.toByte()
        putU16(b, 1, utf.size)
        utf.copyInto(b, 3)
        return b
    }

    /** [op][phase 0/1/2][hasPos][u16 x][u16 y][f32 amount] */
    fun magnify(phase: Int, x: Float?, y: Float?, amount: Float): ByteArray {
        val b = ByteArray(11)
        b[0] = OP_MAGNIFY.toByte()
        b[1] = phase.toByte()
        b[2] = if (x != null) 1 else 0
        putU16(b, 3, if (x != null) u16(x) else 0)
        putU16(b, 5, if (y != null) u16(y!!) else 0)
        putF32(b, 7, amount)
        return b
    }

    fun buffer(bytes: ByteArray) = DataChannelBuffer(ByteBuffer.wrap(bytes), binary = true)

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte()
        b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun putF32(b: ByteArray, off: Int, v: Float) {
        val bits = java.lang.Float.floatToIntBits(v)
        putU32(b, off, bits)
    }

    data class DataChannelBuffer(val data: ByteBuffer, val binary: Boolean)
}
