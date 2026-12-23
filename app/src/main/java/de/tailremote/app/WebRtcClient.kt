package de.tailremote.app

import android.content.Context
import android.media.AudioManager
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Native WebRTC-Session gegen den TailRemote-Host: Video (H264-pref),
 * Audio (Opus recvonly) und die beiden DataChannels ('input' ordered,
 * 'mouse' unordered) — analog zum Web-Viewer.
 */
class WebRtcClient(
    context: Context,
    private val api: TailRemoteApi,
    eglContext: EglBase.Context,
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
        private val factoryInitialized = AtomicBoolean(false)
    }

    @Volatile private var executorThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tailremote-webrtc").also { executorThread = it }
    }
    private val closed = AtomicBoolean(false)
    private val closeLatch = CountDownLatch(1)
    private val sessionIdRef = AtomicReference<String?>(null)
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var videoTrack: VideoTrack? = null
    @Volatile private var inputChannel: DataChannel? = null
    @Volatile private var mouseChannel: DataChannel? = null
    @Volatile private var connected = false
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
        if (!closed.get()) renderer.onFrame(frame)
    }

    private fun post(block: () -> Unit): Boolean {
        if (closed.get() || executor.isShutdown) return false
        return runCatching {
            executor.execute {
                if (!closed.get()) block()
            }
            true
        }.getOrDefault(false)
    }

    private fun deleteRemoteSessionOnce() {
        val sid = sessionIdRef.getAndSet(null) ?: return
        Thread { runCatching { api.deleteSession(sid) } }.start()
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
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglContext))
            .createPeerConnectionFactory()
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
                                android.util.Log.i("TailRemote", "offer ok session=${answer.sessionId} sdpLen=${answer.sdp.length}")
                                sessionIdRef.set(answer.sessionId)
                                if (closed.get()) {
                                    val sid = sessionIdRef.getAndSet(null)
                                    if (sid != null) runCatching { api.deleteSession(sid) }
                                    return@Thread
                                }
                                val posted = post {
                                    pc?.setRemoteDescription(
                                        RelayObserver("remote"),
                                        SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)
                                    )
                                }
                                if (!posted || closed.get()) {
                                    val sid = sessionIdRef.getAndSet(null)
                                    if (sid != null) runCatching { api.deleteSession(sid) }
                                    return@Thread
                                }
                                // Falls der Host die Session sofort abbricht (z.B. Mac-Display im Ruhezustand / Deckel zu),
                                // Host-Fehler zeitnah melden statt 30s auf ICE-Timeout zu warten.
                                if (closeLatch.await(4, TimeUnit.SECONDS)) return@Thread
                                if (!closed.get() && !firstFrameSeen) {
                                    val st = runCatching { api.status() }.getOrNull()
                                    if (st != null && st.hasSessionsField && answer.sessionId !in st.sessionIds) {
                                        val reason = st.lastSessionError ?: "Host hat die Session beendet"
                                        android.util.Log.w("TailRemote", "Host closed session ${answer.sessionId}: $reason")
                                        post { listener.onClosed(reason) }
                                        return@Thread
                                    }
                                    if (closeLatch.await(11, TimeUnit.SECONDS)) return@Thread
                                    if (!closed.get() && !firstFrameSeen) {
                                        val st2 = runCatching { api.status() }.getOrNull()
                                        val reason = if (st2 != null && st2.hasSessionsField && answer.sessionId !in st2.sessionIds) {
                                            st2.lastSessionError ?: "Host hat die Session beendet"
                                        } else {
                                            "Kein Videostream vom Host empfangen"
                                        }
                                        android.util.Log.w("TailRemote", "No first frame after 15s for ${answer.sessionId}: $reason")
                                        post { listener.onClosed(reason) }
                                    }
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

    fun close(onDisposed: (() -> Unit)? = null) {
        if (!closed.compareAndSet(false, true)) return
        closeLatch.countDown()
        deleteRemoteSessionOnce()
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
                runCatching { factory?.dispose() }
                factory = null
            } finally {
                runCatching { onDisposed?.invoke() }
            }
        }
        if (Thread.currentThread() === executorThread) {
            cleanup.run()
            executor.shutdown()
        } else {
            val scheduled = runCatching {
                executor.execute(cleanup)
                true
            }.getOrDefault(false)
            executor.shutdown()
            if (!scheduled) {
                runCatching { onDisposed?.invoke() }
            }
        }
    }

    // ---------- PeerConnection.Observer ----------

    override fun onIceCandidate(candidate: IceCandidate) {}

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
            connected = true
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
