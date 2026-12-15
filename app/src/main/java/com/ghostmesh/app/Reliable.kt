package com.ghostmesh.app

/**
 * Reliable media transfer over Nearby Connections BYTES payloads (protocol 2).
 *
 * Why this exists: the old code fired every chunk at Nearby at once with no
 * application-level acknowledgement, pacing or retry. If any single chunk was
 * dropped by the Bluetooth/Wi-Fi Direct queue, the receiver's assembler waited
 * forever in silence while the sender's UI already showed the photo/voice as
 * sent. That is exactly the "image and voice are not going to the recipient"
 * failure seen on real phones.
 *
 * Protocol 2:
 *  - The sealed (AES-256-GCM) message bytes are split into small chunks.
 *    Each chunk is one BYTES payload: {t:"chunk2", id, i, n, data(b64)}.
 *  - The receiver answers every chunk with {t:"cack", id, have(bitmap b64)}.
 *  - The sender keeps at most [WINDOW] unacknowledged chunks in flight
 *    (pacing, so the Nearby queue is never flooded), and re-sends any chunk
 *    whose ack does not arrive within [ACK_TIMEOUT_MS], up to
 *    [MAX_ATTEMPTS] times, after which the message is honestly FAILED.
 *  - After reassembly + successful decryption + hand-off to the UI, the
 *    receiver sends {t:"ack", id}. Only then may the sender show DELIVERED.
 *  - Duplicate chunks (lost ack) re-trigger cack/ack, so retries are safe;
 *    the receiver dedupes by message id before showing anything twice.
 *
 * Payload size: current ConnectionsClient.MAX_BYTES_DATA_SIZE is 1,047,552,
 * but older Nearby docs/devices cap BYTES at 32,768. Every payload we emit
 * stays under the conservative 32,768 cap, enforced in code and in tests.
 * All state is RAM only.
 */
object Wire {
    const val NEARBY_MAX_BYTES_DOCUMENTED = 1_047_552 // ConnectionsClient.MAX_BYTES_DATA_SIZE
    const val SAFE_PAYLOAD_BYTES = 32_768 // conservative cap honoured on every device
    const val CHUNK_RAW_BYTES = 12_000 // b64 -> 16,000 chars + JSON overhead << 32,768
    const val WINDOW = 8
    const val ACK_TIMEOUT_MS = 6_000L
    const val MAX_ATTEMPTS = 10
    const val MAX_CHUNKS = 512 // 512 * 12,000 = ~6.1 MB sealed ceiling
    const val MAX_PHOTO_BYTES = 350_000
    const val PROTOCOL_VERSION = 2

    fun chunkPayloads(id: String, sealed: ByteArray): List<ByteArray> {
        val total = maxOf(1, (sealed.size + CHUNK_RAW_BYTES - 1) / CHUNK_RAW_BYTES)
        require(total <= MAX_CHUNKS) { "Message too large for mesh transfer" }
        return (0 until total).map { i ->
            val part = sealed.copyOfRange(
                i * CHUNK_RAW_BYTES,
                minOf(sealed.size, (i + 1) * CHUNK_RAW_BYTES)
            )
            val payload = Protocol.encode(
                mapOf(
                    "t" to "chunk2", "id" to id, "i" to i.toString(),
                    "n" to total.toString(), "data" to part.b64()
                )
            )
            require(payload.size <= SAFE_PAYLOAD_BYTES) { "Chunk payload over safe Nearby cap" }
            payload
        }
    }

    fun bitmapEncode(have: BooleanArray): String {
        val bytes = ByteArray((have.size + 7) / 8)
        for (i in have.indices) if (have[i]) {
            bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte()
        }
        return bytes.b64()
    }

    fun bitmapDecode(encoded: String, total: Int): BooleanArray {
        val out = BooleanArray(total)
        val bytes = try { encoded.unb64() } catch (e: Exception) { return out }
        for (i in 0 until total) {
            val byte = bytes.getOrNull(i / 8)?.toInt() ?: 0
            out[i] = (byte shr (i % 8)) and 1 == 1
        }
        return out
    }
}

/**
 * Plaintext framing inside the encryption. Header JSON + '\n' + raw bytes, so
 * photo/voice bytes are carried raw instead of base64-inside-base64 (the old
 * format inflated media by ~78% before chunking).
 */
object MessageCodec {
    class Decoded(val kind: String, val text: String, val data: ByteArray?, val durationSec: Int, val format: String)

    fun encode(kind: String, text: String, data: ByteArray?, durationSec: Int, format: String = ""): ByteArray {
        val header = Protocol.encode(
            mapOf("kind" to kind, "dur" to durationSec.toString(), "fmt" to format)
        )
        val body = if (kind == "text") text.toByteArray(Charsets.UTF_8) else (data ?: ByteArray(0))
        return header + byteArrayOf('\n'.code.toByte()) + body
    }

    fun decode(plain: ByteArray): Decoded {
        val nl = plain.indexOf('\n'.code.toByte())
        if (nl > 0) {
            val header = try {
                Protocol.decode(plain.copyOfRange(0, nl))
            } catch (e: Exception) {
                null
            }
            if (header != null && header.containsKey("kind")) {
                val kind = header["kind"] ?: "text"
                val body = plain.copyOfRange(nl + 1, plain.size)
                return Decoded(
                    kind = kind,
                    text = if (kind == "text") String(body, Charsets.UTF_8) else "",
                    data = if (kind == "text") null else body,
                    durationSec = header["dur"]?.toIntOrNull() ?: 0,
                    format = header["fmt"] ?: ""
                )
            }
        }
        // Legacy v1.x inner JSON {kind, text?, data?(b64), dur?}
        val inner = Protocol.decode(plain)
        val kind = inner["kind"] ?: "text"
        return Decoded(
            kind = kind,
            text = inner["text"] ?: "",
            data = inner["data"]?.unb64(),
            durationSec = inner["dur"]?.toIntOrNull() ?: 0,
            format = ""
        )
    }
}

/** Receiver-side reassembly for one message. Duplicate/reordered chunks safe. */
class ReliableAssembler(val total: Int) {
    private val parts = arrayOfNulls<ByteArray>(total)
    var receivedCount: Int = 0
        private set
    val complete: Boolean get() = receivedCount >= total

    /** Returns true if this chunk was new. */
    fun add(index: Int, data: ByteArray): Boolean {
        if (index !in 0 until total) return false
        if (parts[index] != null) return false
        parts[index] = data
        receivedCount++
        return true
    }

    fun haveBitmap(): BooleanArray = BooleanArray(total) { parts[it] != null }

    fun missing(): List<Int> = (0 until total).filter { parts[it] == null }

    fun assemble(): ByteArray? {
        if (!complete) return null
        val size = parts.sumOf { it!!.size }
        val out = ByteArray(size)
        var pos = 0
        for (part in parts) {
            part!!.copyInto(out, pos)
            pos += part.size
        }
        return out
    }
}

/**
 * Sender-side state machine for one message to one endpoint. Pure logic with
 * an injected clock so loss/reorder/timeout behaviour is unit-testable.
 */
class OutgoingTransfer(
    val messageId: String,
    val endpointId: String,
    val payloads: List<ByteArray>
) {
    private val acked = BooleanArray(payloads.size)
    private val lastSentAtMs = LongArray(payloads.size) { -1L }
    private val attempts = IntArray(payloads.size)
    var finalAcked: Boolean = false
        private set
    var failed: Boolean = false
        private set
    private var finalAckWaitSinceMs: Long = -1L

    val total: Int get() = payloads.size
    val ackedCount: Int get() = acked.count { it }
    val allChunksAcked: Boolean get() = acked.all { it }

    fun onChunkAck(have: BooleanArray, nowMs: Long) {
        for (i in acked.indices) if (i < have.size && have[i]) acked[i] = true
        if (allChunksAcked && finalAckWaitSinceMs < 0) finalAckWaitSinceMs = nowMs
    }

    fun onFinalAck() {
        finalAcked = true
        for (i in acked.indices) acked[i] = true
    }

    fun markSendFailed(index: Int) {
        // Nearby refused the payload locally: make it immediately retryable.
        if (index in lastSentAtMs.indices) lastSentAtMs[index] = -1L
    }

    /**
     * Chunk indices to (re)send now: fills the window with never-sent chunks,
     * re-sends chunks whose ack timed out, and once every chunk is acked but
     * the final ack is missing, re-sends the last chunk to re-trigger it.
     * Sets [failed] when a chunk exhausts its attempts.
     */
    fun dueChunks(nowMs: Long): List<Int> {
        if (finalAcked || failed) return emptyList()
        if (allChunksAcked) {
            if (finalAckWaitSinceMs < 0) finalAckWaitSinceMs = nowMs
            if (nowMs - finalAckWaitSinceMs < Wire.ACK_TIMEOUT_MS) return emptyList()
            val last = payloads.size - 1
            if (attempts[last] >= Wire.MAX_ATTEMPTS) {
                failed = true
                return emptyList()
            }
            finalAckWaitSinceMs = nowMs
            attempts[last]++
            lastSentAtMs[last] = nowMs
            return listOf(last)
        }
        var inFlight = 0
        for (i in acked.indices) {
            if (!acked[i] && lastSentAtMs[i] >= 0 && nowMs - lastSentAtMs[i] < Wire.ACK_TIMEOUT_MS) inFlight++
        }
        val due = mutableListOf<Int>()
        for (i in acked.indices) {
            if (acked[i]) continue
            val timedOut = lastSentAtMs[i] >= 0 && nowMs - lastSentAtMs[i] >= Wire.ACK_TIMEOUT_MS
            if (lastSentAtMs[i] >= 0 && !timedOut) continue // still in flight
            if (due.size >= Wire.WINDOW) break // pacing: never burst > window per tick
            if (!timedOut && inFlight >= Wire.WINDOW) continue // pacing: window full
            if (attempts[i] >= Wire.MAX_ATTEMPTS) {
                failed = true
                return emptyList()
            }
            attempts[i]++
            lastSentAtMs[i] = nowMs
            if (!timedOut) inFlight++
            due.add(i)
        }
        return due
    }
}

/**
 * IMA ADPCM (4-bit) for voice notes: 16 kHz mono PCM is 32 KB/s raw, which
 * made a 60 s note ~1.9 MB before encryption. ADPCM carries it at 8 KB/s
 * with speech quality that is fine for voice notes, fully in RAM.
 */
object Adpcm {
    private val STEP = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
        34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
        157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
        724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
        3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )
    private val INDEX = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

    fun encode(pcm: ByteArray): ByteArray {
        val samples = pcm.size / 2
        val out = ByteArray((samples + 1) / 2)
        var predicted = 0
        var stepIndex = 0
        for (s in 0 until samples) {
            val sample = (pcm[s * 2].toInt() and 0xff) or (pcm[s * 2 + 1].toInt() shl 8)
            val step = STEP[stepIndex]
            var diff = sample - predicted
            var code = 0
            if (diff < 0) {
                code = 8
                diff = -diff
            }
            var quant = step shr 3
            if (diff >= step) {
                code = code or 4
                diff -= step
                quant += step
            }
            if (diff >= step shr 1) {
                code = code or 2
                diff -= step shr 1
                quant += step shr 1
            }
            if (diff >= step shr 2) {
                code = code or 1
                quant += step shr 2
            }
            predicted += if (code and 8 != 0) -quant else quant
            predicted = predicted.coerceIn(-32768, 32767)
            stepIndex = (stepIndex + INDEX[code and 7]).coerceIn(0, 88)
            if (s % 2 == 0) out[s / 2] = (code shl 4).toByte()
            else out[s / 2] = (out[s / 2].toInt() or code).toByte()
        }
        return out
    }

    fun decode(adpcm: ByteArray, sampleCount: Int = adpcm.size * 2): ByteArray {
        val out = ByteArray(sampleCount * 2)
        var predicted = 0
        var stepIndex = 0
        for (s in 0 until sampleCount) {
            val packed = adpcm[s / 2].toInt() and 0xff
            val code = if (s % 2 == 0) packed shr 4 else packed and 0x0f
            val step = STEP[stepIndex]
            var quant = step shr 3
            if (code and 4 != 0) quant += step
            if (code and 2 != 0) quant += step shr 1
            if (code and 1 != 0) quant += step shr 2
            predicted += if (code and 8 != 0) -quant else quant
            predicted = predicted.coerceIn(-32768, 32767)
            stepIndex = (stepIndex + INDEX[code and 7]).coerceIn(0, 88)
            out[s * 2] = (predicted and 0xff).toByte()
            out[s * 2 + 1] = (predicted shr 8).toByte()
        }
        return out
    }
}
