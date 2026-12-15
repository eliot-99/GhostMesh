package com.ghostmesh.app

/**
 * Wire protocol. Every payload is a flat JSON object with string values only,
 * encoded/decoded by hand so the exact same code runs in JVM tests.
 *
 * Envelope types:
 *  - "hello"    : plaintext handshake {id, name, pub}  (ephemeral X25519 public key)
 *  - "groupkey" : group key wrapped with the pairwise key {id, from, to, body}
 *  - "msg"      : encrypted chat message {id, from, name, scope, body}
 *                 scope = "group" (group key) or "pair" (pairwise key)
 *                 body  = base64( AES-256-GCM( innerJson ) )
 * Inner JSON (inside encryption): {kind: text|photo|voice, text?, data? (b64), dur?}
 */
object Protocol {
    const val SERVICE_ID = "com.ghostmesh.app.mesh.v1"

    fun encode(fields: Map<String, String>): ByteArray {
        val sb = StringBuilder("{")
        var first = true
        for ((k, v) in fields) {
            if (!first) sb.append(',')
            first = false
            sb.append('"').append(escape(k)).append("\":\"").append(escape(v)).append('"')
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): Map<String, String> {
        val s = String(bytes, Charsets.UTF_8).trim()
        require(s.startsWith("{") && s.endsWith("}")) { "Not a GhostMesh payload" }
        val out = LinkedHashMap<String, String>()
        var i = 1
        while (i < s.length) {
            i = skipWs(s, i)
            if (i < s.length && s[i] == '}') break
            val (key, afterKey) = readString(s, i)
            i = skipWs(s, afterKey)
            require(i < s.length && s[i] == ':') { "Malformed payload" }
            i = skipWs(s, i + 1)
            val (value, afterValue) = readString(s, i)
            out[key] = value
            i = skipWs(s, afterValue)
            if (i < s.length && s[i] == ',') i++
        }
        return out
    }

    private fun skipWs(s: String, from: Int): Int {
        var i = from
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    private fun readString(s: String, from: Int): Pair<String, Int> {
        require(from < s.length && s[from] == '"') { "Expected string" }
        val sb = StringBuilder()
        var i = from + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> return sb.toString() to (i + 1)
                c == '\\' && i + 1 < s.length -> {
                    when (val e = s[i + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            sb.append(s.substring(i + 2, i + 6).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(e)
                    }
                    i += 2
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }
}

/** Bounded seen-message set for dedupe. RAM only, wiped with the session. */
class SeenIds(private val capacity: Int = 2000) {
    private val ids = LinkedHashSet<String>()
    fun markIfNew(id: String): Boolean {
        if (!ids.add(id)) return false
        while (ids.size > capacity) {
            val it = ids.iterator()
            it.next()
            it.remove()
        }
        return true
    }

    fun clear() = ids.clear()
    val size: Int get() = ids.size
}

/** One chat message held in RAM. Photo/voice bytes are wiped on delete/session end. */
class ChatMessage(
    val id: String,
    val fromId: String,
    val fromName: String,
    val mine: Boolean,
    val kind: String, // text | photo | voice | system
    var text: String = "",
    var data: ByteArray? = null, // photo JPEG bytes or voice PCM bytes
    var durationSec: Int = 0,
    val timeMs: Long = System.currentTimeMillis()
) {
    var photoViewedAtMs: Long = 0L
    var deleted: Boolean = false
    // Outgoing delivery honesty: "sending" until the recipient's final ack,
    // then "delivered"; "failed" after retries are exhausted (tap to retry);
    // "unconfirmed" only for old-version peers that cannot ack.
    var deliveryStatus: String = if (mine) "sending" else "delivered"
    var deliveredCount: Int = 0
    var targetCount: Int = 0

    fun wipe() {
        data?.fill(0)
        data = null
        text = ""
        deleted = true
    }
}

/** Splits a large envelope into Nearby BYTES-sized chunks and reassembles it.
 *  Stream payloads proved unreliable for photo/voice; chunked BYTES are
 *  acknowledged by Nearby and arrive reliably. RAM only. */
object Chunker {
    const val RAW_CHUNK = 18_000 // base64 -> 24,000 chars, safely under the 32 KB BYTES cap
    fun split(id: String, bytes: ByteArray): List<ByteArray> {
        val total = (bytes.size + RAW_CHUNK - 1) / RAW_CHUNK
        return (0 until total).map { i ->
            val part = bytes.copyOfRange(i * RAW_CHUNK, minOf(bytes.size, (i + 1) * RAW_CHUNK))
            Protocol.encode(mapOf("t" to "chunk", "id" to id, "i" to i.toString(),
                "n" to total.toString(), "data" to part.b64()))
        }
    }
}

class ChunkAssembler(private val maxBytes: Int = 24 * 1024 * 1024) {
    private class Partial(val total: Int) {
        val parts = arrayOfNulls<ByteArray>(total)
        var received = 0
        var bytes = 0
    }
    private val pending = LinkedHashMap<String, Partial>()
    /** Returns the full envelope when the last missing chunk arrives, else null. */
    fun add(id: String, index: Int, total: Int, data: ByteArray): ByteArray? {
        if (total <= 0 || total > 4096 || index !in 0 until total) return null
        val part = pending.getOrPut(id) { Partial(total) }
        if (part.total != total) { pending.remove(id); return null }
        if (part.parts[index] == null) {
            part.parts[index] = data; part.received++; part.bytes += data.size
            if (part.bytes > maxBytes) { pending.remove(id); return null }
        }
        if (part.received < total) return null
        pending.remove(id)
        val out = ByteArray(part.bytes); var pos = 0
        for (chunk in part.parts) { chunk!!.copyInto(out, pos); pos += chunk.size }
        return out
    }
    fun clear() = pending.clear()
}
