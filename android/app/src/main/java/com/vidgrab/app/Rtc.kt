package com.vidgrab.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One transfer between two phones over the internet, carried by a WebRTC data channel.
 *
 * Data only: there is no camera and no microphone here, so no media tracks and no permission is asked for. The channel is
 * DTLS-encrypted end to end, and it uses the STUN and TURN servers that [Relay] reads from settings, which is what makes a
 * transfer work behind the carrier NAT that mobile data puts in the way.
 *
 * Pairing is by hand on purpose: with no signalling service, the offer and answer travel as one line of text (see
 * [Signal]) that a person moves between the two phones. Nothing to sign up for and nothing that can see who is talking to
 * whom; the cost is one paste each way.
 *
 * Everything here runs on the WebRTC threads; the suspend functions return on the caller's coroutine.
 */
class Rtc(private val ctx: Context) {

    /** What the caller shows on screen. */
    enum class State { NEW, CONNECTING, OPEN, CLOSED, FAILED }

    class Progress(val sent: Long, val total: Long) {
        val percent: Int get() = if (total <= 0) 0 else ((sent * 100) / total).toInt()
    }

    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var channel: DataChannel? = null

    @Volatile
    var state: State = State.NEW
        private set(value) { field = value; onState?.invoke(value) }

    var onState: ((State) -> Unit)? = null
    var onProgress: ((Progress) -> Unit)? = null

    /** The receiving side's bytes, in the order they arrived. Set before [acceptOffer]. */
    var onFile: ((name: String, size: Long) -> OutputStream?)? = null

    /** Called once the last byte of a file has been written. */
    var onFileDone: ((name: String) -> Unit)? = null

    var onError: ((String) -> Unit)? = null

    private var incoming: OutputStream? = null
    private var incomingName = ""
    private var incomingSize = 0L
    private var incomingWritten = 0L

    /** Chunk size: well under the 64 KB a data channel message can carry, and a round number for the progress. */
    private val chunk = 16 * 1024

    private fun iceServers(): List<PeerConnection.IceServer> =
        Relay.servers(ctx).map { s ->
            val b = PeerConnection.IceServer.builder(s.urls)
            if (s.username.isNotEmpty()) b.setUsername(s.username)
            if (s.credential.isNotEmpty()) b.setPassword(s.credential)
            b.createIceServer()
        }

    private fun ensureFactory() {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(ctx)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
    }

    private fun newPeer(): PeerConnection {
        ensureFactory()
        val cfg = PeerConnection.RTCConfiguration(iceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // A relay is the fallback, not the first choice: this is what keeps a direct path when one exists.
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                when (s) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> if (state != State.OPEN) state = State.CONNECTING
                    PeerConnection.IceConnectionState.FAILED -> {
                        state = State.FAILED
                        onError?.invoke("The two phones could not reach each other.")
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.CLOSED -> if (state != State.OPEN) state = State.CLOSED
                    else -> {}
                }
            }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(dc: DataChannel?) { attach(dc) }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        }
        val p: PeerConnection? = factory?.createPeerConnection(cfg, observer)
        val made = p ?: throw IllegalStateException("The connection could not be created.")
        pc = made
        return made
    }

    private fun attach(dc: DataChannel?) {
        if (dc == null) return
        channel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                when (dc.state()) {
                    DataChannel.State.OPEN -> state = State.OPEN
                    DataChannel.State.CLOSED -> if (state != State.FAILED) state = State.CLOSED
                    else -> {}
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                receive(buffer)
            }
        })
    }

    // ---- pairing

    /** Sender side: create the channel and the offer, and wait for the network addresses to be gathered. */
    suspend fun offer(): Signal.Blob {
        val p = newPeer()
        attach(p.createDataChannel("wagha-file", DataChannel.Init().apply { ordered = true }))
        val sdp = createAndSet(p, isOffer = true)
        return Signal.Blob("offer", sdp, emptyList())
    }

    /** Receiver side: take the sender's offer and answer it. */
    suspend fun answer(offer: Signal.Blob): Signal.Blob {
        if (offer.type != "offer") throw Signal.Bad("That is an answer, not an offer.")
        val p = newPeer()
        setRemote(p, offer)
        val sdp = createAndSet(p, isOffer = false)
        return Signal.Blob("answer", sdp, emptyList())
    }

    /** Sender side: take the receiver's answer and let the connection come up. */
    suspend fun acceptAnswer(answer: Signal.Blob) {
        if (answer.type != "answer") throw Signal.Bad("That is an offer, not an answer.")
        val p = pc ?: throw IllegalStateException("No connection was started.")
        setRemote(p, answer)
    }

    /**
     * Non-trickle on purpose: the whole session description with its addresses is in the one string that is exchanged, so
     * there is no second channel needed to trickle candidates. That is what makes a server-free pairing possible at all.
     */
    private suspend fun createAndSet(p: PeerConnection, isOffer: Boolean): String {
        val constraints = MediaConstraints()
        val created = suspendCancellableCoroutine<SessionDescription> { cont ->
            val obs = object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) { if (cont.isActive) cont.resume(sdp) }
                override fun onSetSuccess() {}
                override fun onCreateFailure(e: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Could not create the session: $e"))
                }
                override fun onSetFailure(e: String?) {}
            }
            if (isOffer) p.createOffer(obs, constraints) else p.createAnswer(obs, constraints)
        }
        val set = suspendCancellableCoroutine<Unit> { cont ->
            val obs = object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {}
                override fun onSetSuccess() { if (cont.isActive) cont.resume(Unit) }
                override fun onCreateFailure(e: String?) {}
                override fun onSetFailure(e: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Could not set the session: $e"))
                }
            }
            p.setLocalDescription(obs, created)
        }
        set
        return created.description
    }

    private suspend fun setRemote(p: PeerConnection, blob: Signal.Blob) {
        val sdp = SessionDescription(
            if (blob.type == "offer") SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER,
            blob.sdp
        )
        suspendCancellableCoroutine<Unit> { cont ->
            val obs = object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {}
                override fun onSetSuccess() { if (cont.isActive) cont.resume(Unit) }
                override fun onCreateFailure(e: String?) {}
                override fun onSetFailure(e: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("That code could not be used: $e"))
                }
            }
            p.setRemoteDescription(obs, sdp)
        }
    }

    // ---- the file

    /** Waits for the channel to open, so a caller can send as soon as the two phones have paired. */
    suspend fun awaitOpen(): Boolean {
        repeat(120) {
            when (state) {
                State.OPEN -> return true
                State.FAILED, State.CLOSED -> return false
                else -> kotlinx.coroutines.delay(250)
            }
        }
        return state == State.OPEN
    }

    /** Sends one file: a small header with the name and the size, then the bytes in chunks, with progress. */
    suspend fun send(name: String, size: Long, input: InputStream) {
        val dc = channel ?: throw IllegalStateException("The channel is not open.")
        val header = org.json.JSONObject().put("n", name).put("s", size).toString()
        sendRaw(dc, header.toByteArray(Charsets.UTF_8), binary = false)
        var sent = 0L
        val buf = ByteArray(chunk)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            val piece = if (read == buf.size) buf else buf.copyOf(read)
            // Binary, not text. A data channel message marked as text is decoded as UTF-8 at the other end, so every byte
            // that is not valid UTF-8 arrives as U+FFFD and the file grows and changes: a 102400-byte file arrived as
            // 185539 bytes with a different sha256.
            sendRaw(dc, piece, binary = true)
            sent += read
            onProgress?.invoke(Progress(sent, size))
        }
        input.close()
        // A short marker so the receiver knows the file ended even when the size was not known up front.
        sendRaw(dc, "{\"end\":true}".toByteArray(Charsets.UTF_8), binary = false)
        onProgress?.invoke(Progress(sent, size))
    }

    private fun sendRaw(dc: DataChannel, bytes: ByteArray, binary: Boolean) {
        var offset = 0
        val buffer = ByteBuffer.wrap(bytes)
        while (offset < bytes.size) {
            // Backpressure: the channel buffers, and a phone that keeps pushing outruns the network and the receiver.
            var waited = 0
            while (dc.bufferedAmount() > 4L * 1024 * 1024 && waited < 200) {
                Thread.sleep(25)
                waited++
            }
            buffer.position(offset)
            buffer.limit(minOf(bytes.size, offset + chunk))
            val piece = ByteBuffer.allocate(buffer.remaining())
            buffer.get(piece.array())
            piece.position(0)
            if (!dc.send(DataChannel.Buffer(piece, binary))) {
                onError?.invoke("The connection stopped taking data.")
                return
            }
            offset += piece.capacity()
        }
    }

    private fun receive(buffer: DataChannel.Buffer) {
        val bytes = ByteArray(buffer.data.remaining())
        buffer.data.get(bytes)
        // A JSON object is a control message; anything else is file bytes.
        if (bytes.isNotEmpty() && bytes[0].toInt() == '{'.code) {
            val text = String(bytes, Charsets.UTF_8)
            try {
                val o = org.json.JSONObject(text)
                if (o.has("n")) {
                    incomingName = o.optString("n", "file")
                    incomingSize = o.optLong("s", 0L)
                    incomingWritten = 0L
                    incoming = onFile?.invoke(incomingName, incomingSize)
                    return
                }
                if (o.optBoolean("end", false)) {
                    incoming?.flush()
                    incoming?.close()
                    incoming = null
                    onFileDone?.invoke(incomingName)
                    return
                }
            } catch (_: Exception) {
                // Not a control message after all: fall through and treat it as data.
            }
        }
        val out = incoming
        if (out == null) {
            onError?.invoke("Data arrived before the file header.")
            return
        }
        out.write(bytes)
        incomingWritten += bytes.size
        onProgress?.invoke(Progress(incomingWritten, incomingSize))
    }

    fun close() {
        try { channel?.close() } catch (_: Exception) {}
        try { pc?.close() } catch (_: Exception) {}
        try { factory?.dispose() } catch (_: Exception) {}
        channel = null
        pc = null
        factory = null
        state = State.CLOSED
    }
}
