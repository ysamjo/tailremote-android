package de.tailremote.app

import android.content.Context
import android.media.AudioManager
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Native WebRTC-Session gegen den TailRemote-Host: Video (H264-pref),
 * Audio (Opus recvonly) und die beiden DataChannels ('input' ordered,
 * 'mouse' unordered) — analog zum Web-Viewer.
 */
class WebRtcClient(
    context: Context,
    private val api: TailRemoteApi,
    private val renderer: SurfaceViewRenderer,
    private val listener: Listener,
) : PeerConnection.Observer, DataChannel.Observer {

    interface Listener {
        fun onConnected()
        fun onFirstFrame(width: Int, height: Int)
        fun onVideoSizeChanged(width: Int, height: Int) {}
        fun onClosed(reason: String)
    }

    companion object {
        private val factoryInitialized = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    @Volatile private var executorThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tailremote-webrtc").also { executorThread = it }
    }
    private val egl = org.webrtc.EglBase.create()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var videoTrack: VideoTrack? = null
    @Volatile private var inputChannel: DataChannel? = null
    @Volatile private var mouseChannel: DataChannel? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var firstFrameSeen = false
    private var lastFrameWidth = 0
    private var lastFrameHeight = 0
    @Volatile private var channelOpened = false
    private val videoSink = org.webrtc.VideoSink { frame ->
        if (closed.get()) return@VideoSink
        val w = frame.rotatedWidth
        val h = frame.rotatedHeight
        if (!firstFrameSeen) {
            firstFrameSeen = true
            lastFrameWidth = w
            lastFrameHeight = h
            android.util.Log.i("TailRemote", "first frame ${w}x${h}")
            sendRawText("video-ready")
            post { listener.onFirstFrame(w, h) }
        } else if (w > 0 && h > 0 && (w != lastFrameWidth || h != lastFrameHeight)) {
            lastFrameWidth = w
            lastFrameHeight = h
            android.util.Log.i("TailRemote", "video size ${w}x${h}")
            post { listener.onVideoSizeChanged(w, h) }
        }
        renderer.onFrame(frame)
    }

    private fun post(block: () -> Unit) {
        if (closed.get() || executor.isShutdown) return
        runCatching {
            executor.execute {
                if (!closed.get()) block()
            }
        }
    }

    init {
        if (factoryInitialized.compareAndSet(false, true)) {
            runCatching {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
            }
        }
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        renderer.init(egl.eglBaseContext, null)
        renderer.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT)
    }

    fun connect(displayId: String) {
        post {
            try {
                val config = PeerConnection.RTCConfiguration(emptyList()).apply {
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                }
                val conn = factory!!.createPeerConnection(config, this)!!
                pc = conn
                conn.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                )
                conn.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                )
                inputChannel = conn.createDataChannel("input", DataChannel.Init())
                val mouseInit = DataChannel.Init().apply {
                    ordered = false
                    maxRetransmits = 0
                }
                mouseChannel = conn.createDataChannel("mouse", mouseInit)
                inputChannel?.registerObserver(this)
                conn.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        if (closed.get()) return
                        conn.setLocalDescription(RelayObserver(), desc)
                        Thread {
                            try {
                                val answer = api.offer(desc.description, displayId)
                                val cands = answer.sdp.lines().filter { it.startsWith("a=candidate:") }.joinToString(" | ")
                                val iceOpts = answer.sdp.lines().filter { it.startsWith("a=ice-") || it.startsWith("a=setup:") || it.startsWith("c=") }.distinct().joinToString(" | ")
                                android.util.Log.i("TailRemote", "offer ok session=${answer.sessionId} sdpLen=${answer.sdp.length} cands=[$cands] opts=[$iceOpts]")
                                if (closed.get()) {
                                    runCatching { api.deleteSession(answer.sessionId) }
                                    return@Thread
                                }
                                post {
                                    sessionId = answer.sessionId
                                    pc?.setRemoteDescription(
                                        RelayObserver("remote"),
                                        SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)
                                    )
                                }
                            } catch (e: Exception) {
                                val reason = if (e is TailRemoteApi.ApiException && e.status == 401) {
                                    "AUTH_REQUIRED"
                                } else {
                                    "Signaling: ${e.message}"
                                }
                                post { listener.onClosed(reason) }
                            }
                        }.start()
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String) {
                        post { listener.onClosed("Offer: $error") }
                    }
                    override fun onSetFailure(error: String) {}
                }, MediaConstraints())
            } catch (e: Exception) {
                if (!closed.get()) listener.onClosed("Verbindung: ${e.message}")
            }
        }
    }

    // ---------- Input senden ----------

    fun send(bytes: ByteArray, unreliable: Boolean) {
        if (closed.get()) return
        val ch = if (unreliable) mouseChannel else inputChannel
        if (ch?.state() == DataChannel.State.OPEN) {
            runCatching { ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true)) }
        }
    }

    fun sendRawText(text: String) {
        if (closed.get()) return
        val ch = inputChannel
        if (ch?.state() == DataChannel.State.OPEN) {
            runCatching { ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) }
        }
    }

    fun requestKeyframe() {
        if (channelOpened) sendRawText("request-keyframe")
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val sid = sessionId
        sessionId = null
        if (sid != null) {
            Thread { runCatching { api.deleteSession(sid) } }.start()
        }
        val latch = CountDownLatch(1)
        val cleanup = Runnable {
            try {
                runCatching { videoTrack?.removeSink(videoSink) }
                videoTrack = null
                runCatching { inputChannel?.unregisterObserver() }
                runCatching { inputChannel?.close() }
                inputChannel = null
                runCatching { mouseChannel?.close() }
                mouseChannel = null
                runCatching { pc?.close() }
                runCatching { pc?.dispose() }
                pc = null
                runCatching { renderer.release() }
                runCatching { factory?.dispose() }
                factory = null
                runCatching { egl.release() }
            } finally {
                latch.countDown()
            }
        }
        if (Thread.currentThread() === executorThread) {
            cleanup.run()
        } else {
            val scheduled = runCatching { executor.execute(cleanup); true }.getOrDefault(false)
            if (scheduled) {
                runCatching { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
            }
        }
        executor.shutdown()
    }

    // ---------- PeerConnection.Observer ----------

    override fun onIceCandidate(candidate: IceCandidate) {
        android.util.Log.i("TailRemote", "localIce=${candidate.sdp}")
    }

    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}

    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
        android.util.Log.i("TailRemote", "ice=$state")
        if (state == PeerConnection.IceConnectionState.FAILED) {
            post { listener.onClosed("ICE failed") }
        }
    }

    override fun onIceConnectionReceivingChange(receiving: Boolean) {}

    override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
        android.util.Log.i("TailRemote", "pc=$newState")
        if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
            post { listener.onConnected() }
        } else if (newState == PeerConnection.PeerConnectionState.FAILED ||
            newState == PeerConnection.PeerConnectionState.CLOSED
        ) {
            post { listener.onClosed("PeerConnection $newState") }
        }
    }

    override fun onSignalingChange(state: PeerConnection.SignalingState) {}

    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}

    override fun onAddStream(stream: org.webrtc.MediaStream) {}

    override fun onRemoveStream(stream: org.webrtc.MediaStream) {}

    override fun onTrack(transceiver: RtpTransceiver) {
        if (closed.get()) return
        val track = transceiver.receiver.track() ?: return
        android.util.Log.i("TailRemote", "onTrack kind=${track.kind()} id=${track.id()}")
        if (track is VideoTrack) {
            videoTrack = track
            track.addSink(videoSink)
        }
        // Audio rendert der Default-ADM automatisch zum Lautsprecher/Earcape.
    }

    override fun onRenegotiationNeeded() {}

    override fun onDataChannel(channel: DataChannel) {}

    override fun onMessage(buffer: DataChannel.Buffer) {
        // Host->Client-Nachrichten (Cursor, Clipboard, Updates) im MVP ignoriert
    }

    // ---------- DataChannel.Observer (nur für inputChannel registriert) ----------

    override fun onBufferedAmountChange(previous: Long) {}

    override fun onStateChange() {
        if (closed.get()) return
        val state = inputChannel?.state()
        android.util.Log.i("TailRemote", "dc=$state")
        if (state == DataChannel.State.OPEN) {
            channelOpened = true
            if (firstFrameSeen) sendRawText("video-ready")
            // Lautsprecher erzwingen
            runCatching {
                val am = renderer.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.mode = AudioManager.MODE_NORMAL
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
        }
    }

    private class RelayObserver(private val tag: String = "local") : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {
            android.util.Log.i("TailRemote", "setDesc ok ($tag)")
        }
        override fun onCreateFailure(error: String) {
            android.util.Log.e("TailRemote", "createDesc fail ($tag): $error")
        }
        override fun onSetFailure(error: String) {
            android.util.Log.e("TailRemote", "setDesc fail ($tag): $error")
        }
    }
}
