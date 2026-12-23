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
        fun onFirstFrame()
        fun onClosed(reason: String)
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val egl = org.webrtc.EglBase.create()
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var inputChannel: DataChannel? = null
    private var mouseChannel: DataChannel? = null
    private var sessionId: String? = null
    private var firstFrameSeen = false
    private var channelOpened = false
    private val videoSink = org.webrtc.VideoSink { frame ->
        if (!firstFrameSeen) {
            firstFrameSeen = true
            android.util.Log.i("TailRemote", "first frame ${frame.buffer.width}x${frame.buffer.height}")
            sendRawText("video-ready")
            executor.execute { listener.onFirstFrame() }
        }
        frame.release()
    }

    init {
        runCatching {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
        }
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        renderer.init(egl.eglBaseContext, null)
        renderer.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT)
    }

    fun connect(displayId: String) {
        executor.execute {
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
                        conn.setLocalDescription(RelayObserver(), desc)
                        try {
                            val answer = api.offer(desc.description, displayId)
                            sessionId = answer.sessionId
                            conn.setRemoteDescription(
                                RelayObserver(),
                                SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)
                            )
                        } catch (e: Exception) {
                            val reason = if (e is TailRemoteApi.ApiException && e.status == 401) {
                                "AUTH_REQUIRED"
                            } else {
                                "Signaling: ${e.message}"
                            }
                            executor.execute { listener.onClosed(reason) }
                        }
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String) {
                        executor.execute { listener.onClosed("Offer: $error") }
                    }
                    override fun onSetFailure(error: String) {}
                }, MediaConstraints())
            } catch (e: Exception) {
                listener.onClosed("Verbindung: ${e.message}")
            }
        }
    }

    // ---------- Input senden ----------

    fun send(bytes: ByteArray, unreliable: Boolean) {
        val ch = if (unreliable) mouseChannel else inputChannel
        if (ch?.state() == DataChannel.State.OPEN) {
            ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
        }
    }

    fun sendRawText(text: String) {
        val ch = inputChannel
        if (ch?.state() == DataChannel.State.OPEN) {
            ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false))
        }
    }

    fun requestKeyframe() {
        if (channelOpened) sendRawText("request-keyframe")
    }

    fun close() {
        sessionId?.let { api.deleteSession(it) }
        runCatching { inputChannel?.close() }
        runCatching { mouseChannel?.close() }
        runCatching { pc?.close() }
        pc = null
        runCatching { renderer.release() }
        factory?.dispose()
        factory = null
        egl.release()
        executor.shutdown()
    }

    // ---------- PeerConnection.Observer ----------

    override fun onIceCandidate(candidate: IceCandidate) {}

    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}

    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
        if (state == PeerConnection.IceConnectionState.FAILED) {
            executor.execute { listener.onClosed("ICE failed") }
        }
    }

    override fun onIceConnectionReceivingChange(receiving: Boolean) {}

    override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
        if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
            executor.execute { listener.onConnected() }
        } else if (newState == PeerConnection.PeerConnectionState.FAILED ||
            newState == PeerConnection.PeerConnectionState.CLOSED
        ) {
            executor.execute { listener.onClosed("PeerConnection $newState") }
        }
    }

    override fun onSignalingChange(state: PeerConnection.SignalingState) {}

    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}

    override fun onAddStream(stream: org.webrtc.MediaStream) {}

    override fun onRemoveStream(stream: org.webrtc.MediaStream) {}

    override fun onTrack(transceiver: RtpTransceiver) {
        val track = transceiver.receiver.track() ?: return
        if (track is VideoTrack) {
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
        val state = inputChannel?.state()
        if (state == DataChannel.State.OPEN) {
            channelOpened = true
            if (firstFrameSeen) sendRawText("video-ready")
            // Lautsprecher erzwingen
            val am = renderer.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_NORMAL
            am.isSpeakerphoneOn = true
        }
    }

    private class RelayObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String) {}
        override fun onSetFailure(error: String) {}
    }
}
