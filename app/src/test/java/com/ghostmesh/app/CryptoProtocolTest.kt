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
}
