package com.ghostmesh.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CryptoProtocolTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun x25519Rfc7748Vector1() {
        val scalar = hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")
        val u = hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
        assertEquals(
            "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
            Crypto.x25519(scalar, u).hex()
        )
    }

    @Test
    fun x25519AliceBobRfc7748() {
        val alicePriv = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val alicePub = hex("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a")
        val bobPub = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        val shared = hex("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742")
        assertArrayEquals(alicePub, Crypto.x25519(alicePriv, ByteArray(32).also { it[0] = 9 }))
        assertArrayEquals(shared, Crypto.sharedSecret(alicePriv, bobPub))
    }

    @Test
    fun pairwiseKeySymmetryAndMessageRoundTrip() {
        val alice = Crypto.generateKeyPair()
        val bob = Crypto.generateKeyPair()
        val keyA = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(alice.privateKey, bob.publicKey), alice.publicKey, bob.publicKey
        )
        val keyB = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(bob.privateKey, alice.publicKey), bob.publicKey, alice.publicKey
        )
        assertArrayEquals(keyA, keyB)

        val plaintext = "Meet at the old bridge. Bring nothing.".toByteArray(Charsets.UTF_8)
        val sealed = Crypto.seal(keyA, plaintext)
        assertFalse(sealed.contentEquals(plaintext))
        assertArrayEquals(plaintext, Crypto.open(keyB, sealed))

        val tampered = sealed.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 1).toByte()
        try {
            Crypto.open(keyB, tampered)
            fail("Tampered ciphertext must not decrypt")
        } catch (expected: Exception) {
            // pass: AES-GCM tag rejected the tampered ciphertext
        }

        try {
            Crypto.open(Crypto.randomKey(), sealed)
            fail("Wrong key must not decrypt")
        } catch (expected: Exception) {
            // pass
        }
    }

    @Test
    fun hkdfRfc5869Case1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            Crypto.hkdf(ikm, salt, info, 42).hex()
        )
    }

    @Test
    fun groupKeyWrapAndGroupMessage() {
        val host = Crypto.generateKeyPair()
        val member = Crypto.generateKeyPair()
        val hostPairKey = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(host.privateKey, member.publicKey), host.publicKey, member.publicKey
        )
        val memberPairKey = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(member.privateKey, host.publicKey), member.publicKey, host.publicKey
        )
        val groupKey = Crypto.randomKey()
        val wrapped = Crypto.seal(hostPairKey, groupKey)
        assertArrayEquals(groupKey, Crypto.open(memberPairKey, wrapped))

        val inner = Protocol.encode(mapOf("kind" to "text", "text" to "Group secret"))
        val envelope = Protocol.decode(
            Protocol.encode(
                mapOf(
                    "t" to "msg", "id" to "x1", "from" to "host", "name" to "Ghost-A",
                    "scope" to "group", "body" to Crypto.seal(groupKey, inner).b64()
                )
            )
        )
        val opened = Protocol.decode(Crypto.open(groupKey, envelope["body"]!!.unb64()))
        assertEquals("Group secret", opened["text"])
    }

    @Test
    fun protocolRoundTripUnicodeAndEscapes() {
        val fields = mapOf(
            "t" to "msg",
            "text" to "Quote \" backslash \\ newline\n Bengali secret text",
            "empty" to ""
        )
        assertEquals(fields, Protocol.decode(Protocol.encode(fields)))
    }

    @Test
    fun seenIdsDedupeAndBound() {
        val seen = SeenIds(capacity = 3)
        assertTrue(seen.markIfNew("a"))
        assertFalse(seen.markIfNew("a"))
        assertTrue(seen.markIfNew("b"))
        assertTrue(seen.markIfNew("c"))
        assertTrue(seen.markIfNew("d")) // evicts a
        assertEquals(3, seen.size)
        assertTrue(seen.markIfNew("a"))
        seen.clear()
        assertEquals(0, seen.size)
    }

    @Test
    fun photoWipeClearsBytes() {
        val data = byteArrayOf(1, 2, 3, 4)
        val message = ChatMessage("1", "me", "Ghost", true, "photo", "", data, 0)
        message.wipe()
        assertTrue(message.deleted)
        assertNull(message.data)
        assertTrue(data.all { it == 0.toByte() })
    }

    @Test
    fun twoPeerTextPhotoVoiceChunkedRoundTrip() {
        val alice = Crypto.generateKeyPair(); val bob = Crypto.generateKeyPair()
        val keyA = Crypto.derivePairwiseKey(Crypto.sharedSecret(alice.privateKey, bob.publicKey), alice.publicKey, bob.publicKey)
        val keyB = Crypto.derivePairwiseKey(Crypto.sharedSecret(bob.privateKey, alice.publicKey), bob.publicKey, alice.publicKey)
        val cases = listOf(
            mapOf("kind" to "text", "text" to "hello ghost"),
            mapOf("kind" to "photo", "data" to ByteArray(180_000) { (it % 251).toByte() }.b64()),
            mapOf("kind" to "voice", "data" to ByteArray(320_000) { (it % 241).toByte() }.b64(), "dur" to "10")
        )
        for (inner in cases) {
            val envelope = Protocol.encode(mapOf("t" to "msg", "id" to "m1", "scope" to "pair",
                "body" to Crypto.seal(keyA, Protocol.encode(inner)).b64()))
            // Simulate wire: chunk if large, deliver chunks reversed (reordering)
            val wire = if (envelope.size <= 30_000) listOf(envelope) else Chunker.split("c1", envelope)
            wire.forEach { assertTrue(it.size <= 32_768) }
            val assembler = ChunkAssembler(); var full: ByteArray? = null
            if (wire.size == 1) full = wire[0] else for (chunk in wire.reversed()) {
                val env = Protocol.decode(chunk)
                assembler.add(env["id"]!!, env["i"]!!.toInt(), env["n"]!!.toInt(), env["data"]!!.unb64())?.let { full = it }
            }
            val opened = Protocol.decode(Crypto.open(keyB, Protocol.decode(full!!)["body"]!!.unb64()))
            assertEquals(inner["kind"], opened["kind"])
            assertEquals(inner["text"] ?: inner["data"], opened["text"] ?: opened["data"])
        }
    }

    @Test
    fun everyWirePayloadFitsConservativeNearbyCap() {
        // Current ConnectionsClient.MAX_BYTES_DATA_SIZE is 1,047,552, but older
        // Nearby caps BYTES at 32,768. Every payload we emit must fit the
        // conservative cap even for a max-size photo and a 60 s voice note.
        val alice = Crypto.generateKeyPair(); val bob = Crypto.generateKeyPair()
        val key = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(alice.privateKey, bob.publicKey), alice.publicKey, bob.publicKey)
        val photo = ByteArray(Wire.MAX_PHOTO_BYTES) { (it % 251).toByte() }
        val voicePcm = ByteArray(16_000 * 2 * 60) { (it % 241).toByte() }
        val voiceWire = Adpcm.encode(voicePcm)
        assertTrue("ADPCM must quarter voice size", voiceWire.size <= voicePcm.size / 4 + 1)
        for ((kind, data, dur, fmt) in listOf(
            listOf("photo", photo, 0, "jpeg"),
            listOf("voice", voiceWire, 60, "adpcm")
        )) {
            @Suppress("UNCHECKED_CAST")
            val plain = MessageCodec.encode(kind as String, "", data as ByteArray, dur as Int, fmt as String)
            val sealed = Crypto.seal(key, plain)
            val payloads = Wire.chunkPayloads("m-cap", sealed)
            assertTrue(payloads.size <= Wire.MAX_CHUNKS)
            payloads.forEach {
                assertTrue("payload ${it.size} over safe cap", it.size <= Wire.SAFE_PAYLOAD_BYTES)
                assertTrue(it.size <= Wire.NEARBY_MAX_BYTES_DOCUMENTED)
            }
            // Raw framing: sealed size stays close to media size, no double b64.
            assertTrue(sealed.size < (data as ByteArray).size + 512)
        }
    }

    @Test
    fun reliableTransferSurvivesLossReorderAndLostAcks() {
        val alice = Crypto.generateKeyPair(); val bob = Crypto.generateKeyPair()
        val keyA = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(alice.privateKey, bob.publicKey), alice.publicKey, bob.publicKey)
        val keyB = Crypto.derivePairwiseKey(
            Crypto.sharedSecret(bob.privateKey, alice.publicKey), bob.publicKey, alice.publicKey)
        val photo = ByteArray(200_000) { (it * 7 % 253).toByte() }
        val sealed = Crypto.seal(keyA, MessageCodec.encode("photo", "", photo, 0, "jpeg"))
        val payloads = Wire.chunkPayloads("m-loss", sealed)
        val sender = OutgoingTransfer("m-loss", "endpoint-b", payloads)
        val receiver = ReliableAssembler(payloads.size)
        var now = 0L
        var round = 0
        val droppedOnce = mutableSetOf(1, 5, payloads.size - 1) // chunk loss
        var dropCackOnce = true // ack loss
        while (!sender.allChunksAcked && round < 40) {
            round++
            val due = sender.dueChunks(now)
            assertTrue("window pacing violated", due.size <= Wire.WINDOW)
            // Deliver reordered (reversed), dropping some chunks first time.
            for (index in due.reversed()) {
                if (index in droppedOnce) { droppedOnce.remove(index); continue }
                val env = Protocol.decode(payloads[index])
                receiver.add(env["i"]!!.toInt(), env["data"]!!.unb64())
                if (dropCackOnce) { dropCackOnce = false; continue }
                sender.onChunkAck(
                    Wire.bitmapDecode(Wire.bitmapEncode(receiver.haveBitmap()), payloads.size), now)
            }
            now += Wire.ACK_TIMEOUT_MS + 1 // force timeout retries of the lost
        }
        assertTrue("all chunks must eventually ack", sender.allChunksAcked)
        assertTrue(receiver.complete)
        assertFalse("not delivered before final ack", sender.finalAcked)
        val opened = MessageCodec.decode(Crypto.open(keyB, receiver.assemble()!!))
        assertEquals("photo", opened.kind)
        assertArrayEquals(photo, opened.data)
        sender.onFinalAck()
        assertTrue(sender.finalAcked)
    }

    @Test
    fun reliableTransferFailsHonestlyWhenPeerVanishes() {
        val payloads = Wire.chunkPayloads("m-dead", ByteArray(50_000) { 1 })
        val sender = OutgoingTransfer("m-dead", "endpoint-x", payloads)
        var now = 0L
        var guard = 0
        while (!sender.failed && guard < 100) {
            sender.dueChunks(now) // nobody ever acks
            now += Wire.ACK_TIMEOUT_MS + 1
            guard++
        }
        assertTrue("must fail after max attempts, never fake-deliver", sender.failed)
        assertFalse(sender.finalAcked)
    }

    @Test
    fun adpcmVoiceRoundTripKeepsSpeechShape() {
        val samples = 16_000 * 4
        val pcm = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = (kotlin.math.sin(i * 0.05) * 12000).toInt()
            pcm[i * 2] = (v and 0xff).toByte()
            pcm[i * 2 + 1] = (v shr 8).toByte()
        }
        val encoded = Adpcm.encode(pcm)
        assertEquals(samples / 2, encoded.size)
        val decoded = Adpcm.decode(encoded, samples)
        assertEquals(pcm.size, decoded.size)
        var error = 0L
        for (i in 0 until samples) {
            val a = (pcm[i * 2].toInt() and 0xff) or (pcm[i * 2 + 1].toInt() shl 8)
            val b = (decoded[i * 2].toInt() and 0xff) or (decoded[i * 2 + 1].toInt() shl 8)
            error += kotlin.math.abs(a - b)
        }
        assertTrue("ADPCM average error too high: ${error / samples}", error / samples < 800)
    }

    @Test
    fun messageCodecRawFramingAndLegacyDecode() {
        val data = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 10, 13, 0)
        val decoded = MessageCodec.decode(MessageCodec.encode("photo", "", data, 0, "jpeg"))
        assertEquals("photo", decoded.kind)
        assertArrayEquals(data, decoded.data)
        val text = MessageCodec.decode(MessageCodec.encode("text", "line1\nline2", null, 0))
        assertEquals("line1\nline2", text.text)
        val legacy = MessageCodec.decode(Protocol.encode(
            mapOf("kind" to "voice", "data" to data.b64(), "dur" to "4")))
        assertEquals("voice", legacy.kind)
        assertEquals(4, legacy.durationSec)
        assertArrayEquals(data, legacy.data)
    }
}
