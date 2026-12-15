package com.ghostmesh.app

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * GhostMesh cryptography.
 *
 * - X25519 key agreement implemented in pure Kotlin (RFC 7748 Montgomery ladder)
 *   so it works on every supported Android version without a native provider.
 * - HKDF-SHA256 (RFC 5869) to derive session keys.
 * - AES-256-GCM for message encryption (random 96-bit nonce per message).
 *
 * Keys live in RAM only. Nothing in this file touches disk.
 */
object Crypto {
    private val random = SecureRandom()

    // ---------- X25519 (RFC 7748) ----------
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665) // (486662 - 2) / 4

    class KeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

    fun generateKeyPair(): KeyPair {
        val priv = ByteArray(32).also { random.nextBytes(it) }
        val pub = x25519(priv, basePoint())
        return KeyPair(priv, pub)
    }

    private fun basePoint(): ByteArray = ByteArray(32).also { it[0] = 9 }

    /** Raw X25519 function: scalar * u-coordinate, both 32-byte little-endian. */
    fun x25519(scalar: ByteArray, uCoord: ByteArray): ByteArray {
        require(scalar.size == 32 && uCoord.size == 32)
        val k = scalar.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val u = uCoord.copyOf()
        u[31] = (u[31].toInt() and 127).toByte() // mask top bit per RFC 7748

        val x1 = decodeLE(u)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = (k[t / 8].toInt() shr (t % 8)) and 1
            swap = swap xor kt
            if (swap == 1) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = (x2 + z2).mod(P)
            val aa = (a * a).mod(P)
            val b = (x2 - z2).mod(P)
            val bb = (b * b).mod(P)
            val e = (aa - bb).mod(P)
            val c = (x3 + z3).mod(P)
            val d = (x3 - z3).mod(P)
            val da = (d * a).mod(P)
            val cb = (c * b).mod(P)
            x3 = (da + cb).mod(P).let { (it * it).mod(P) }
            z3 = (x1 * (da - cb).mod(P).let { (it * it).mod(P) }).mod(P)
            x2 = (aa * bb).mod(P)
            z2 = (e * (aa + A24 * e).mod(P)).mod(P)
        }
        if (swap == 1) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val result = (x2 * z2.modInverse(P)).mod(P)
        return encodeLE(result)
    }

    private fun decodeLE(bytes: ByteArray): BigInteger {
        val reversed = bytes.reversedArray()
        return BigInteger(1, reversed)
    }

    private fun encodeLE(value: BigInteger): ByteArray {
        val out = ByteArray(32)
        var v = value
        for (i in 0 until 32) {
            out[i] = (v and BigInteger.valueOf(0xff)).toByte()
            v = v.shiftRight(8)
        }
        return out
    }

    fun sharedSecret(myPrivate: ByteArray, theirPublic: ByteArray): ByteArray {
        val secret = x25519(myPrivate, theirPublic)
        require(secret.any { it != 0.toByte() }) { "Invalid peer public key" }
        return secret
    }

    // ---------- HKDF-SHA256 (RFC 5869) ----------
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmac(effectiveSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, take)
            pos += take
            counter++
        }
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** Derive a pairwise session key. Salt binds both public keys (sorted) to the session. */
    fun derivePairwiseKey(shared: ByteArray, myPublic: ByteArray, theirPublic: ByteArray): ByteArray {
        val (first, second) = if (compareBytes(myPublic, theirPublic) <= 0)
            myPublic to theirPublic else theirPublic to myPublic
        val salt = MessageDigest.getInstance("SHA-256").digest(first + second)
        return hkdf(shared, salt, "GhostMesh pairwise session v1".toByteArray(Charsets.UTF_8))
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return 0
    }

    // ---------- AES-256-GCM ----------
    /** Returns nonce(12) || ciphertext+tag. */
    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return nonce + cipher.doFinal(plaintext)
    }

    fun open(key: ByteArray, sealed: ByteArray): ByteArray {
        require(sealed.size > 12) { "Ciphertext too short" }
        val nonce = sealed.copyOfRange(0, 12)
        val body = sealed.copyOfRange(12, sealed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return cipher.doFinal(body)
    }

    fun randomKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }
    fun randomId(): String = ByteArray(9).also { random.nextBytes(it) }.b64()

    fun wipe(bytes: ByteArray?) {
        bytes?.fill(0)
    }
}

fun ByteArray.b64(): String = Base64.getEncoder().withoutPadding().encodeToString(this)
fun String.unb64(): ByteArray {
    val clean = trim()
    val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
    return Base64.getDecoder().decode(padded)
}
