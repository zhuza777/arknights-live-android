package com.arknightslive.android.capture

import java.io.ByteArrayOutputStream

data class CapturedFrame(
    val timestampMs: Long,
    val dir: String, // "c2s" | "s2c"
    val msg: Int,
    val payload: ByteArray,
    val port: Int
)

/**
 * Slices ordered TCP byte streams into Arknights Stronghold Protocol frames:
 *   [4B big-endian length <= 65536][4B big-endian msg][length bytes payload]
 * Mirrors c-x-b/arknights-live `src/live/flows.ts`.
 */
class FrameSlicer(
    val dir: String,
    val port: Int
) {
    private var buf = ByteArray(0)
    var resets: Int = 0
        private set

    fun feed(chunk: ByteArray, timestampMs: Long): List<CapturedFrame> {
        if (chunk.isEmpty()) return emptyList()
        buf = if (buf.isEmpty()) {
            chunk.copyOf()
        } else {
            val out = ByteArrayOutputStream(buf.size + chunk.size)
            out.write(buf)
            out.write(chunk)
            out.toByteArray()
        }

        val frames = mutableListOf<CapturedFrame>()
        var offset = 0
        while (buf.size - offset >= 8) {
            val len = readUInt32BE(buf, offset)
            if (len < 0 || len > MAX_FRAME_LEN) {
                resets += 1
                buf = ByteArray(0)
                return frames
            }
            if (buf.size - offset < 8 + len) {
                break
            }
            val msg = readUInt32BE(buf, offset + 4)
            val payload = buf.copyOfRange(offset + 8, offset + 8 + len)
            frames.add(
                CapturedFrame(
                    timestampMs = timestampMs,
                    dir = dir,
                    msg = msg,
                    payload = payload,
                    port = port
                )
            )
            offset += 8 + len
        }
        buf = if (offset == 0) buf else buf.copyOfRange(offset, buf.size)
        return frames
    }

    fun reset() {
        buf = ByteArray(0)
    }

    companion object {
        const val MAX_FRAME_LEN = 65536

        private fun readUInt32BE(arr: ByteArray, off: Int): Int {
            return ((arr[off].toInt() and 0xFF) shl 24) or
                ((arr[off + 1].toInt() and 0xFF) shl 16) or
                ((arr[off + 2].toInt() and 0xFF) shl 8) or
                (arr[off + 3].toInt() and 0xFF)
        }
    }
}
