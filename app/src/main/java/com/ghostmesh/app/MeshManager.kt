package com.ghostmesh.app

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * Offline mesh transport + end-to-end encryption.
 *
 * Transport: Google Nearby Connections (Bluetooth LE discovery + Bluetooth /
 * Wi-Fi Direct data plane), Strategy.P2P_CLUSTER so one phone can hold many
 * simultaneous links for group chat. No internet is used; the app does not
 * even declare the INTERNET permission.
 *
 * Encryption:
 *  - Every link runs an ephemeral X25519 handshake -> pairwise AES-256-GCM key.
 *  - Every message (text/photo/voice) is encrypted per-peer with the
 *    pairwise key. Protocol 2 adds chunk acks, pacing, retry and a final
 *    delivery ack (see Reliable.kt); DELIVERED is shown only after that ack.
 *  - All keys and messages live in RAM only and are wiped on session end.
 */
class MeshManager(context: Context, private val listener: Listener) {

    interface Listener {
        fun onPeerFound(endpointId: String, name: String)
        fun onPeerLost(endpointId: String)
        fun onConnectionRequest(endpointId: String, name: String, authToken: String, accept: (Boolean) -> Unit)
        fun onPeerConnected(peer: Peer)
        fun onPeerSecure(peer: Peer)
        fun onPeerDisconnected(peer: Peer)
        fun onMessage(message: ChatMessage)
        fun onDeliveryStatus(messageId: String, status: String, delivered: Int, total: Int)
        fun onStatus(text: String)
        fun onError(text: String)
    }

    class Peer(
        val endpointId: String,
        var name: String
    ) {
        var peerId: String = ""
        var pairwiseKey: ByteArray? = null
        var protocolVersion: Int = 1 // from hello; 1 = old app that cannot ack
        val secure: Boolean get() = pairwiseKey != null
    }

    // Created lazily and guarded: phones without Google Play services must not crash on open.
    private val appContext: Context = context.applicationContext
    private var clientOrNull: ConnectionsClient? = null
    private var clientFailed = false

    private fun client(): ConnectionsClient? {
        if (clientOrNull == null && !clientFailed) {
            try {
                clientOrNull = Nearby.getConnectionsClient(appContext)
            } catch (e: Exception) {
                clientFailed = true
                listener.onError("Google Play services is required for the offline mesh on this phone.")
            }
        }
        return clientOrNull
    }

    var myId: String = Crypto.randomId()
        private set
    var myName: String = "Ghost"
    var isHost: Boolean = false
        private set
    var advertising: Boolean = false
        private set
    var discovering: Boolean = false
        private set

    private var keyPair: Crypto.KeyPair = Crypto.generateKeyPair()
    // Legacy receive-only group key (older versions). New messages are ALWAYS
    // encrypted per-peer with the pairwise key: the old shared group key raced
    // (both-host crossover, rotation while messages were in flight, stale key
    // after role switch) and the other side then showed decryption failures.
    private var groupKey: ByteArray? = null
    private val assembler = ChunkAssembler() // legacy v1.3/v1.4 chunk receive
    private val earlyEnvelopes = LinkedHashMap<String, MutableList<ByteArray>>()
    private val peers = LinkedHashMap<String, Peer>() // endpointId -> peer
    private val seen = SeenIds()
    // Protocol-2 reliable transfer state, all RAM only.
    private val lock = Any()
    private val outgoing = LinkedHashMap<String, OutgoingTransfer>() // endpointId|msgId -> transfer
    private val incoming = LinkedHashMap<String, ReliableAssembler>() // endpointId|msgId -> assembler
    private val completedIncoming = LinkedHashMap<String, Int>() // endpointId|msgId -> total chunks
    private data class LegacyItem(val endpointId: String, val messageId: String, val payload: ByteArray)
    private val legacyQueue = ArrayDeque<LegacyItem>() // paced old-format chunks
    private var lastLegacySentMs = 0L
    private val deliveryTargets = HashMap<String, Int>()
    private val deliveredCounts = HashMap<String, Int>()
    private val failedCounts = HashMap<String, Int>()
    private val legacyRemaining = HashMap<String, Int>() // msgId -> chunks still queued
    private val legacyInvolved = HashSet<String>()

    init {
        // Retry/pacing ticker: re-sends unacked chunks after timeout and
        // drips legacy chunks so the Nearby queue is never flooded.
        thread(name = "ghostmesh-reliable", isDaemon = true) {
            while (true) {
                Thread.sleep(400)
                try { tick() } catch (e: Exception) { /* ticker must never die */ }
            }
        }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val finished = mutableListOf<String>()
            for ((key, transfer) in outgoing) {
                if (transfer.finalAcked) { finished.add(key); continue }
                for (index in transfer.dueChunks(now)) {
                    sendBytes(transfer.endpointId, transfer.payloads[index]) {
                        synchronized(lock) { transfer.markSendFailed(index) }
                    }
                }
                if (transfer.failed) {
                    finished.add(key)
                    failedCounts[transfer.messageId] = (failedCounts[transfer.messageId] ?: 0) + 1
                    reportDelivery(transfer.messageId)
                }
            }
            finished.forEach { outgoing.remove(it) }
            // Legacy peers cannot ack: pace chunks ~150 ms apart instead of
            // flooding, then honestly report "unconfirmed", never delivered.
            if (legacyQueue.isNotEmpty() && now - lastLegacySentMs >= 150) {
                val item = legacyQueue.removeFirst()
                lastLegacySentMs = now
                sendBytes(item.endpointId, item.payload)
                val left = (legacyRemaining[item.messageId] ?: 1) - 1
                if (left <= 0) {
                    legacyRemaining.remove(item.messageId)
                    reportDelivery(item.messageId)
                } else legacyRemaining[item.messageId] = left
            }
        }
    }

    /** Delivery status is ack-driven only: no ack, no "delivered". */
    private fun reportDelivery(messageId: String) {
        val total = deliveryTargets[messageId] ?: return
        val delivered = deliveredCounts[messageId] ?: 0
        val failed = failedCounts[messageId] ?: 0
        val pendingTransfers = outgoing.values.count {
            it.messageId == messageId && !it.finalAcked && !it.failed
        }
        val legacyPending = (legacyRemaining[messageId] ?: 0) > 0
        val status = when {
            pendingTransfers > 0 || legacyPending -> "sending"
            failed > 0 -> "failed"
            messageId in legacyInvolved -> "unconfirmed"
            delivered >= total -> "delivered"
            else -> "sending"
        }
        listener.onDeliveryStatus(messageId, status, delivered, total)
        if (status != "sending") {
            deliveryTargets.remove(messageId)
            deliveredCounts.remove(messageId)
            failedCounts.remove(messageId)
            legacyInvolved.remove(messageId)
        }
    }

    val connectedPeers: List<Peer> get() = peers.values.toList()
    val securePeerCount: Int get() = peers.values.count { it.secure }
    val hasGroupKey: Boolean get() = groupKey != null

    // ---------------- lifecycle ----------------

    fun startHosting() {
        isHost = true
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client()?.startAdvertising(myName, Protocol.SERVICE_ID, lifecycleCallback, options)
            ?.addOnSuccessListener {
                advertising = true
                listener.onStatus("Mesh is live. Nearby ghosts can now find you.")
            }
            ?.addOnFailureListener { e ->
                listener.onError("Could not start mesh: ${friendly(e)}")
            }
        // Host also discovers, so two hosts can still link up.
        startDiscovery()
    }

    fun startJoining() {
        isHost = false
        startDiscovery()
    }

    private fun startDiscovery() {
        if (discovering) return
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client()?.startDiscovery(Protocol.SERVICE_ID, discoveryCallback, options)
            ?.addOnSuccessListener {
                discovering = true
                listener.onStatus("Scanning for nearby ghosts...")
            }
            ?.addOnFailureListener { e ->
                listener.onError("Scan failed: ${friendly(e)}")
            }
    }

    fun connect(endpointId: String, name: String) {
        listener.onStatus("Connecting to $name...")
        client()?.requestConnection(myName, endpointId, lifecycleCallback)
            ?.addOnFailureListener { e -> listener.onError("Connect failed: ${friendly(e)}") }
    }

    /** End the session: disconnect everyone and wipe every key and message id. */
    fun endSession() {
        clientOrNull?.stopAdvertising()
        clientOrNull?.stopDiscovery()
        clientOrNull?.stopAllEndpoints()
        advertising = false
        discovering = false
        isHost = false
        peers.values.forEach { Crypto.wipe(it.pairwiseKey); it.pairwiseKey = null }
        peers.clear()
        Crypto.wipe(groupKey); groupKey = null
        Crypto.wipe(keyPair.privateKey)
        keyPair = Crypto.generateKeyPair() // fresh identity for the next session
        myId = Crypto.randomId()
        seen.clear()
        assembler.clear()
        earlyEnvelopes.clear()
        synchronized(lock) {
            outgoing.clear(); incoming.clear(); completedIncoming.clear()
            legacyQueue.clear(); deliveryTargets.clear(); deliveredCounts.clear()
            failedCounts.clear(); legacyRemaining.clear(); legacyInvolved.clear()
        }
    }

    // ---------------- sending ----------------

    fun sendText(text: String): ChatMessage? =
        sendInner("text", text, null, 0, Crypto.randomId())

    fun sendPhoto(jpeg: ByteArray): ChatMessage? {
        if (jpeg.size > Wire.MAX_PHOTO_BYTES) {
            listener.onError("Photo is too large for the mesh. Try a smaller photo.")
            return null
        }
        return sendInner("photo", "", jpeg, 0, Crypto.randomId())
    }

    fun sendVoice(pcm: ByteArray, durationSec: Int): ChatMessage? =
        sendInner("voice", "", pcm, durationSec, Crypto.randomId())

    /** Re-send a failed message with the same id (receiver dedupes/acks). */
    fun resend(message: ChatMessage): Boolean {
        if (!message.mine || message.deleted) return false
        val resent = sendInner(message.kind, message.text, message.data, message.durationSec, message.id)
        return resent != null
    }

    private fun sendInner(
        kind: String,
        displayText: String,
        data: ByteArray?,
        durationSec: Int,
        msgId: String
    ): ChatMessage? {
        val targets = synchronized(lock) { peers.values.filter { it.secure } }
        if (targets.isEmpty()) {
            listener.onError("No secure link yet. Connect to a ghost first.")
            return null
        }
        seen.markIfNew(msgId)
        // Voice travels as ADPCM (8 KB/s), not raw PCM (32 KB/s): a 60 s note
        // drops from ~1.9 MB to ~480 KB before encryption. Photo bytes are
        // capped by the caller. Media is framed raw inside the encryption,
        // never base64-inside-base64.
        val wireData = if (kind == "voice" && data != null) Adpcm.encode(data) else data
        val plaintext = MessageCodec.encode(
            kind, displayText, wireData, durationSec,
            format = if (kind == "voice") "adpcm" else if (kind == "photo") "jpeg" else ""
        )
        synchronized(lock) {
            deliveryTargets[msgId] = targets.size
            deliveredCounts.remove(msgId)
            failedCounts.remove(msgId)
            for (peer in targets) {
                val sealed = Crypto.seal(peer.pairwiseKey!!, plaintext)
                if (peer.protocolVersion >= Wire.PROTOCOL_VERSION) {
                    val transfer = OutgoingTransfer(
                        msgId, peer.endpointId, Wire.chunkPayloads(msgId, sealed)
                    )
                    outgoing["${peer.endpointId}|$msgId"] = transfer
                    // Send the first window immediately; the ticker paces the
                    // rest and retries anything unacknowledged.
                    for (index in transfer.dueChunks(System.currentTimeMillis())) {
                        sendBytes(peer.endpointId, transfer.payloads[index]) {
                            synchronized(lock) { transfer.markSendFailed(index) }
                        }
                    }
                } else {
                    // Old app (v1.3/v1.4): legacy envelope + legacy chunks,
                    // paced through the queue. It cannot ack, so the status
                    // will end at "unconfirmed", never "delivered".
                    legacyInvolved.add(msgId)
                    val legacyPlain = Protocol.encode(
                        when (kind) {
                            "text" -> mapOf("kind" to "text", "text" to displayText)
                            "photo" -> mapOf("kind" to "photo", "data" to (data ?: ByteArray(0)).b64())
                            else -> mapOf(
                                "kind" to "voice", "data" to (data ?: ByteArray(0)).b64(),
                                "dur" to durationSec.toString()
                            )
                        }
                    )
                    val envelope = Protocol.encode(
                        mapOf(
                            "t" to "msg", "id" to msgId, "from" to myId, "name" to myName,
                            "scope" to "pair",
                            "body" to Crypto.seal(peer.pairwiseKey!!, legacyPlain).b64()
                        )
                    )
                    val chunks = if (envelope.size <= 30_000) listOf(envelope)
                    else Chunker.split(Crypto.randomId(), envelope)
                    legacyRemaining[msgId] = (legacyRemaining[msgId] ?: 0) + chunks.size
                    chunks.forEach { legacyQueue.addLast(LegacyItem(peer.endpointId, msgId, it)) }
                }
            }
        }
        return ChatMessage(msgId, myId, myName, true, kind, displayText, data, durationSec).apply {
            deliveryStatus = "sending"
            targetCount = targets.size
        }
    }

    private fun sendPayload(endpointId: String, bytes: ByteArray) {
        // Small control payloads only (hello). Everything here must fit the
        // conservative Nearby BYTES cap; media goes through Wire chunks.
        require(bytes.size <= Wire.SAFE_PAYLOAD_BYTES) { "Control payload over Nearby cap" }
        sendBytes(endpointId, bytes)
    }

    private fun sendBytes(endpointId: String, bytes: ByteArray, onFailure: (() -> Unit)? = null) {
        if (bytes.size > Wire.SAFE_PAYLOAD_BYTES) {
            // Never hand Nearby an oversized BYTES payload: it fails silently
            // on some devices, which is how media used to vanish.
            onFailure?.invoke()
            listener.onError("Message chunk too large for the mesh link.")
            return
        }
        val task = client()?.sendPayload(endpointId, Payload.fromBytes(bytes))
        if (task == null) {
            onFailure?.invoke()
            return
        }
        task.addOnFailureListener { e ->
            onFailure?.invoke()
            if (onFailure == null) listener.onError("Send failed: ${friendly(e)}")
        }
    }

    // ---------------- Nearby callbacks ----------------

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId == Protocol.SERVICE_ID) listener.onPeerFound(endpointId, info.endpointName)
        }

        override fun onEndpointLost(endpointId: String) = listener.onPeerLost(endpointId)
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            listener.onConnectionRequest(endpointId, info.endpointName, info.authenticationToken) { accept ->
                if (accept) {
                    peers[endpointId] = Peer(endpointId, info.endpointName)
                    client()?.acceptConnection(endpointId, payloadCallback)
                        ?.addOnFailureListener { e -> listener.onError("Accept failed: ${friendly(e)}") }
                } else {
                    client()?.rejectConnection(endpointId)
                }
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                val peer = peers.getOrPut(endpointId) { Peer(endpointId, "Ghost") }
                listener.onPeerConnected(peer)
                sendHello(endpointId)
            } else {
                peers.remove(endpointId)
                listener.onError("Connection rejected or failed (${result.status.statusMessage ?: result.status.statusCode}).")
            }
        }

        override fun onDisconnected(endpointId: String) {
            val peer = peers.remove(endpointId)
            if (peer != null) {
                Crypto.wipe(peer.pairwiseKey)
                peer.pairwiseKey = null
                listener.onPeerDisconnected(peer)
                earlyEnvelopes.remove(endpointId)
                synchronized(lock) {
                    // Anything still unacked to this endpoint has honestly
                    // failed; the user can tap the bubble to retry.
                    val dead = outgoing.entries.filter { it.value.endpointId == endpointId }
                    dead.forEach { (key, transfer) ->
                        outgoing.remove(key)
                        if (!transfer.finalAcked) {
                            failedCounts[transfer.messageId] =
                                (failedCounts[transfer.messageId] ?: 0) + 1
                            reportDelivery(transfer.messageId)
                        }
                    }
                    incoming.keys.removeAll { it.startsWith("$endpointId|") }
                    completedIncoming.keys.removeAll { it.startsWith("$endpointId|") }
                    val queued = legacyQueue.filter { it.endpointId == endpointId }
                    legacyQueue.removeAll(queued.toSet())
                    queued.groupBy { it.messageId }.forEach { (msgId, items) ->
                        val left = (legacyRemaining[msgId] ?: items.size) - items.size
                        if (left <= 0) legacyRemaining.remove(msgId)
                        else legacyRemaining[msgId] = left
                        failedCounts[msgId] = (failedCounts[msgId] ?: 0) + 1
                        reportDelivery(msgId)
                    }
                }
            }
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> payload.asBytes()?.let { handleEnvelope(endpointId, it) }
                Payload.Type.STREAM -> {
                    val stream = payload.asStream()?.asInputStream() ?: return
                    thread(name = "ghostmesh-stream") {
                        try {
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = stream.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                if (out.size() > MAX_PAYLOAD_BYTES) {
                                    listener.onError("Incoming file too large. Dropped.")
                                    return@thread
                                }
                            }
                            handleEnvelope(endpointId, out.toByteArray())
                        } catch (e: Exception) {
                            listener.onError("Incoming transfer failed.")
                        }
                    }
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Deliberately no toast here: a single payload FAILURE is retried
            // by the ack/timeout logic, and only a truly exhausted transfer
            // surfaces as FAILED on the message bubble.
        }
    }

    // ---------------- handshake + group key ----------------

    private fun sendHello(endpointId: String) {
        val hello = Protocol.encode(
            mapOf(
                "t" to "hello", "id" to myId, "name" to myName,
                "pub" to keyPair.publicKey.b64(), "host" to if (isHost) "1" else "0",
                "proto" to Wire.PROTOCOL_VERSION.toString(), "ver" to AppVersion.name(appContext)
            )
        )
        sendPayload(endpointId, hello)
    }

    private fun handleEnvelope(endpointId: String, bytes: ByteArray) {
        val env = try {
            Protocol.decode(bytes)
        } catch (e: Exception) {
            return // not a GhostMesh payload; ignore silently
        }
        when (env["t"]) {
            "hello" -> handleHello(endpointId, env)
            "chunk2" -> handleChunk2(endpointId, env)
            "cack" -> handleChunkAck(endpointId, env)
            "ack" -> handleFinalAck(endpointId, env)
            "sealed2" -> { // buffered before hello, replayed after it
                val sealed = try { (env["body"] ?: return).unb64() } catch (e: Exception) { return }
                deliverSealed(endpointId, env["id"] ?: return,
                    env["n"]?.toIntOrNull() ?: 1, sealed)
            }
            "chunk" -> { // legacy v1.3/v1.4 receive
                val full = try {
                    assembler.add(env["id"] ?: return, env["i"]?.toIntOrNull() ?: return,
                        env["n"]?.toIntOrNull() ?: return, (env["data"] ?: return).unb64())
                } catch (e: Exception) { null }
                if (full != null) handleEnvelope(endpointId, full)
            }
            "groupkey", "msg" -> {
                val peer = peers[endpointId]
                if (peer == null || !peer.secure) {
                    val list = earlyEnvelopes.getOrPut(endpointId) { mutableListOf() }
                    if (list.size < 64) list.add(bytes)
                } else if (env["t"] == "groupkey") handleGroupKey(endpointId, env)
                else handleMessage(endpointId, env)
            }
        }
    }

    // ---------------- protocol-2 reliable receive ----------------

    private fun sendControl(endpointId: String, fields: Map<String, String>) {
        val payload = Protocol.encode(fields)
        if (payload.size <= Wire.SAFE_PAYLOAD_BYTES) sendBytes(endpointId, payload)
    }

    private fun handleChunk2(endpointId: String, env: Map<String, String>) {
        val msgId = env["id"] ?: return
        val index = env["i"]?.toIntOrNull() ?: return
        val total = env["n"]?.toIntOrNull() ?: return
        if (total <= 0 || total > Wire.MAX_CHUNKS || index !in 0 until total) return
        val data = try { (env["data"] ?: return).unb64() } catch (e: Exception) { return }
        if (data.size > Wire.CHUNK_RAW_BYTES) return
        val key = "$endpointId|$msgId"
        var sealed: ByteArray? = null
        synchronized(lock) {
            val doneTotal = completedIncoming[key]
            if (doneTotal != null) {
                // Duplicate after completion (final ack was lost): re-ack both
                // levels so the sender can stop retrying and show DELIVERED.
                sendControl(endpointId, mapOf(
                    "t" to "cack", "id" to msgId,
                    "have" to Wire.bitmapEncode(BooleanArray(doneTotal) { true })
                ))
                sendControl(endpointId, mapOf("t" to "ack", "id" to msgId))
                return
            }
            val assembler2 = incoming.getOrPut(key) { ReliableAssembler(total) }
            if (assembler2.total != total) {
                incoming.remove(key)
                return
            }
            assembler2.add(index, data)
            // Ack every chunk with the full have-bitmap: the sender paces to
            // its window and re-sends exactly the missing chunks.
            sendControl(endpointId, mapOf(
                "t" to "cack", "id" to msgId,
                "have" to Wire.bitmapEncode(assembler2.haveBitmap())
            ))
            if (assembler2.complete) {
                sealed = assembler2.assemble()
                incoming.remove(key)
            }
        }
        val sealedBytes = sealed ?: return
        val peer = peers[endpointId]
        if (peer == null || !peer.secure) {
            // Chunks beat the hello handshake: buffer sealed bytes in RAM and
            // decrypt after hello. No final ack until then, so the sender
            // keeps the message at SENDING, honestly.
            val list = earlyEnvelopes.getOrPut(endpointId) { mutableListOf() }
            if (list.size < 64) {
                list.add(Protocol.encode(mapOf(
                    "t" to "sealed2", "id" to msgId, "n" to total.toString(),
                    "body" to sealedBytes.b64()
                )))
            }
            return
        }
        deliverSealed(endpointId, msgId, total, sealedBytes)
    }

    /** Decrypt + validate + hand to UI; final ack ONLY after all of that. */
    private fun deliverSealed(endpointId: String, msgId: String, total: Int, sealed: ByteArray) {
        val peer = peers[endpointId] ?: return
        val key = peer.pairwiseKey ?: return
        try {
            val decoded = MessageCodec.decode(Crypto.open(key, sealed))
            val message = buildMessage(msgId, peer, decoded)
                ?: throw IllegalArgumentException("Invalid media payload")
            synchronized(lock) {
                completedIncoming["$endpointId|$msgId"] = total
                while (completedIncoming.size > 200) {
                    completedIncoming.remove(completedIncoming.keys.first())
                }
            }
            if (seen.markIfNew(msgId)) listener.onMessage(message)
            sendControl(endpointId, mapOf("t" to "ack", "id" to msgId))
        } catch (e: Exception) {
            // No ack: sender retries, then honestly shows FAILED instead of
            // the receiver silently swallowing a broken photo/voice.
            listener.onError("Dropped a message that failed decryption.")
        }
    }

    private fun buildMessage(
        msgId: String, peer: Peer, decoded: MessageCodec.Decoded
    ): ChatMessage? {
        val data: ByteArray? = when (decoded.kind) {
            "text" -> null
            "photo" -> {
                val jpeg = decoded.data ?: return null
                // Renderable check: real JPEG magic + sane size, else no ack.
                if (jpeg.size < 4 || jpeg.size > Wire.MAX_PHOTO_BYTES + 65_536) return null
                if (jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
                jpeg
            }
            "voice" -> {
                val raw = decoded.data ?: return null
                if (raw.isEmpty()) return null
                val pcm = if (decoded.format == "adpcm") {
                    val samples = Voice.SAMPLE_RATE * maxOf(1, decoded.durationSec)
                    Adpcm.decode(raw, minOf(samples, raw.size * 2))
                } else raw
                if (pcm.size < Voice.SAMPLE_RATE) return null // < 0.5 s: not a note
                pcm
            }
            else -> return null
        }
        return ChatMessage(
            id = msgId,
            fromId = peer.peerId,
            fromName = peer.name,
            mine = false,
            kind = decoded.kind,
            text = decoded.text,
            data = data,
            durationSec = decoded.durationSec
        )
    }

    private fun handleChunkAck(endpointId: String, env: Map<String, String>) {
        val msgId = env["id"] ?: return
        synchronized(lock) {
            val transfer = outgoing["$endpointId|$msgId"] ?: return
            transfer.onChunkAck(
                Wire.bitmapDecode(env["have"] ?: "", transfer.total),
                System.currentTimeMillis()
            )
            // Window freed: immediately send the next paced chunks.
            for (index in transfer.dueChunks(System.currentTimeMillis())) {
                sendBytes(endpointId, transfer.payloads[index]) {
                    synchronized(lock) { transfer.markSendFailed(index) }
                }
            }
        }
    }

    private fun handleFinalAck(endpointId: String, env: Map<String, String>) {
        val msgId = env["id"] ?: return
        synchronized(lock) {
            val transfer = outgoing["$endpointId|$msgId"] ?: return
            if (transfer.finalAcked) return
            transfer.onFinalAck()
            deliveredCounts[msgId] = (deliveredCounts[msgId] ?: 0) + 1
            reportDelivery(msgId)
        }
    }

    private fun handleHello(endpointId: String, env: Map<String, String>) {
        val peer = peers[endpointId] ?: return
        try {
            val theirPublic = env["pub"]!!.unb64()
            val shared = Crypto.sharedSecret(keyPair.privateKey, theirPublic)
            peer.pairwiseKey = Crypto.derivePairwiseKey(shared, keyPair.publicKey, theirPublic)
            Crypto.wipe(shared)
            peer.peerId = env["id"] ?: ""
            peer.name = env["name"] ?: peer.name
            peer.protocolVersion = env["proto"]?.toIntOrNull() ?: 1
            // Simultaneous connect from both sides creates a duplicate link
            // to the same ghost; keep the first secure one only.
            val duplicate = peers.values.any {
                it !== peer && it.secure && it.peerId.isNotEmpty() && it.peerId == peer.peerId
            }
            if (duplicate) {
                client()?.disconnectFromEndpoint(endpointId)
                return
            }
            listener.onPeerSecure(peer)
            earlyEnvelopes.remove(endpointId)?.forEach { handleEnvelope(endpointId, it) }
        } catch (e: Exception) {
            listener.onError("Secure handshake failed with ${peer.name}.")
            client()?.disconnectFromEndpoint(endpointId)
        }
    }

    private fun handleGroupKey(endpointId: String, env: Map<String, String>) {
        val peer = peers[endpointId] ?: return
        val key = peer.pairwiseKey ?: return
        try {
            val newKey = Crypto.open(key, env["body"]!!.unb64())
            require(newKey.size == 32)
            Crypto.wipe(groupKey)
            groupKey = newKey
            listener.onStatus("Group key received. Chat is end-to-end encrypted.")
        } catch (e: Exception) {
            listener.onError("Group key rejected: decryption failed.")
        }
    }

    private fun handleMessage(endpointId: String, env: Map<String, String>) {
        val peer = peers[endpointId] ?: return
        val msgId = env["id"] ?: return
        val key = when (env["scope"]) {
            "group" -> groupKey
            "pair" -> peer.pairwiseKey
            else -> null
        } ?: return
        try {
            val decoded = MessageCodec.decode(Crypto.open(key, env["body"]!!.unb64()))
            val message = buildMessage(msgId, peer, decoded)
                ?: throw IllegalArgumentException("Invalid media payload")
            if (seen.markIfNew(msgId)) listener.onMessage(message)
            // Harmless for old senders (unknown type ignored); lets a v1.5
            // sender in legacy mode still learn it arrived if paths cross.
            sendControl(endpointId, mapOf("t" to "ack", "id" to msgId))
        } catch (e: Exception) {
            listener.onError("Dropped a message that failed decryption.")
        }
    }

    private fun friendly(e: Exception): String {
        val msg = e.message ?: e.javaClass.simpleName
        return when {
            msg.contains("MISSING_PERMISSION", true) -> "missing permission. Grant Bluetooth / Nearby devices."
            msg.contains("BLUETOOTH", true) -> "turn Bluetooth ON and retry."
            msg.contains("WIFI", true) -> "turn Wi-Fi ON (no internet needed) and retry."
            msg.contains("LOCATION", true) -> "turn Location ON (Android requires it for Bluetooth scan) and retry."
            else -> msg
        }
    }

    companion object {
        private const val MAX_PAYLOAD_BYTES = 24 * 1024 * 1024
    }
}
