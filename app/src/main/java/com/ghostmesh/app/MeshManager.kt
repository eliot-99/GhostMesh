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
 *  - The mesh host generates a random group key and distributes it to each
 *    member wrapped in that member's pairwise key. Group messages use the
 *    group key; the key is rotated whenever a member joins or leaves.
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
        fun onStatus(text: String)
        fun onError(text: String)
    }

    class Peer(
        val endpointId: String,
        var name: String
    ) {
        var peerId: String = ""
        var pairwiseKey: ByteArray? = null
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
    private var groupKey: ByteArray? = null
    private val peers = LinkedHashMap<String, Peer>() // endpointId -> peer
    private val seen = SeenIds()

    val connectedPeers: List<Peer> get() = peers.values.toList()
    val securePeerCount: Int get() = peers.values.count { it.secure }
    val hasGroupKey: Boolean get() = groupKey != null

    // ---------------- lifecycle ----------------

    fun startHosting() {
        isHost = true
        if (groupKey == null) groupKey = Crypto.randomKey()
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
    }

    // ---------------- sending ----------------

    fun sendText(text: String): ChatMessage? = sendInner(
        mapOf("kind" to "text", "text" to text), "text", text, null, 0
    )

    fun sendPhoto(jpeg: ByteArray): ChatMessage? = sendInner(
        mapOf("kind" to "photo", "data" to jpeg.b64()), "photo", "", jpeg, 0
    )

    fun sendVoice(pcm: ByteArray, durationSec: Int): ChatMessage? = sendInner(
        mapOf("kind" to "voice", "data" to pcm.b64(), "dur" to durationSec.toString()),
        "voice", "", pcm, durationSec
    )

    private fun sendInner(
        inner: Map<String, String>,
        kind: String,
        displayText: String,
        data: ByteArray?,
        durationSec: Int
    ): ChatMessage? {
        val targets = peers.values.filter { it.secure }
        if (targets.isEmpty()) {
            listener.onError("No secure link yet. Connect to a ghost first.")
            return null
        }
        val msgId = Crypto.randomId()
        seen.markIfNew(msgId)
        val plaintext = Protocol.encode(inner)
        val gk = groupKey
        if (gk != null) {
            val envelope = Protocol.encode(
                mapOf(
                    "t" to "msg", "id" to msgId, "from" to myId, "name" to myName,
                    "scope" to "group", "body" to Crypto.seal(gk, plaintext).b64()
                )
            )
            targets.forEach { sendPayload(it.endpointId, envelope) }
        } else {
            // No group key (should not happen once host distributes): pairwise fan-out.
            targets.forEach { peer ->
                val envelope = Protocol.encode(
                    mapOf(
                        "t" to "msg", "id" to msgId, "from" to myId, "name" to myName,
                        "scope" to "pair", "body" to Crypto.seal(peer.pairwiseKey!!, plaintext).b64()
                    )
                )
                sendPayload(peer.endpointId, envelope)
            }
        }
        return ChatMessage(msgId, myId, myName, true, kind, displayText, data, durationSec)
    }

    private fun sendPayload(endpointId: String, bytes: ByteArray) {
        // Bytes payloads are capped (~32 KB); larger envelopes go as streams.
        val payload = if (bytes.size <= 30_000) Payload.fromBytes(bytes)
        else Payload.fromStream(ByteArrayInputStream(bytes))
        client()?.sendPayload(endpointId, payload)
            ?.addOnFailureListener { e -> listener.onError("Send failed: ${friendly(e)}") }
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
                if (isHost && peers.isNotEmpty()) rotateGroupKey("A ghost left. Group key rotated.")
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

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    // ---------------- handshake + group key ----------------

    private fun sendHello(endpointId: String) {
        val hello = Protocol.encode(
            mapOf(
                "t" to "hello", "id" to myId, "name" to myName,
                "pub" to keyPair.publicKey.b64(), "host" to if (isHost) "1" else "0"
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
            "groupkey" -> handleGroupKey(endpointId, env)
            "msg" -> handleMessage(endpointId, env)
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
            listener.onPeerSecure(peer)
            if (isHost) {
                // New member: rotate so they cannot read anything sent before they joined.
                rotateGroupKey(null)
            }
        } catch (e: Exception) {
            listener.onError("Secure handshake failed with ${peer.name}.")
            client()?.disconnectFromEndpoint(endpointId)
        }
    }

    private fun rotateGroupKey(status: String?) {
        Crypto.wipe(groupKey)
        groupKey = Crypto.randomKey()
        peers.values.filter { it.secure }.forEach { peer ->
            val wrapped = Crypto.seal(peer.pairwiseKey!!, groupKey!!)
            val envelope = Protocol.encode(
                mapOf(
                    "t" to "groupkey", "id" to Crypto.randomId(), "from" to myId,
                    "to" to peer.peerId, "body" to wrapped.b64()
                )
            )
            sendPayload(peer.endpointId, envelope)
        }
        if (status != null) listener.onStatus(status)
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
        if (!seen.markIfNew(msgId)) return
        val key = when (env["scope"]) {
            "group" -> groupKey
            "pair" -> peer.pairwiseKey
            else -> null
        } ?: return
        try {
            val inner = Protocol.decode(Crypto.open(key, env["body"]!!.unb64()))
            val kind = inner["kind"] ?: "text"
            val message = ChatMessage(
                id = msgId,
                fromId = env["from"] ?: peer.peerId,
                fromName = env["name"] ?: peer.name,
                mine = false,
                kind = kind,
                text = inner["text"] ?: "",
                data = inner["data"]?.unb64(),
                durationSec = inner["dur"]?.toIntOrNull() ?: 0
            )
            listener.onMessage(message)
        } catch (e: Exception) {
            // Wrong key or tampered ciphertext: drop without leaking anything.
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
