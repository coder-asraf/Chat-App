package com.example.webrtc

import android.content.Context
import android.util.Log
import com.example.core.config.IceServerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

enum class AdaptiveQualityTier {
    HIGH_720P,
    BALANCED_480P,
    LOW_360P,
    AUDIO_ONLY_FALLBACK
}

data class RtcQualityStats(
    val tier: AdaptiveQualityTier = AdaptiveQualityTier.HIGH_720P,
    val bitrateKbps: Int = 1200,
    val packetLossPct: Double = 0.0,
    val rttMs: Double = 0.0
)

interface RtcSessionCallbacks {
    fun onLocalIceCandidate(candidate: IceCandidate)
    fun onRemoteVideoTrack(track: VideoTrack)
    fun onIceConnectionStateChanged(state: PeerConnection.IceConnectionState)
    fun onDataChannelOpened(channel: DataChannel)
    fun onDataChannelMessage(bytes: ByteArray, isBinary: Boolean)
}

@Singleton
class WebRtcEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var factory: PeerConnectionFactory? = null
    private var eglBase: EglBase? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    // ICE candidate buffering until remote SDP description has been applied
    private var remoteDescriptionSet = false
    private val pendingRemoteIceCandidates = mutableListOf<IceCandidate>()
    private val lock = Any()

    private val _localVideoTrackFlow = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrackFlow: StateFlow<VideoTrack?> = _localVideoTrackFlow.asStateFlow()

    private val _remoteVideoTrackFlow = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrackFlow: StateFlow<VideoTrack?> = _remoteVideoTrackFlow.asStateFlow()

    private val _qualityStats = MutableStateFlow(RtcQualityStats())
    val qualityStats: StateFlow<RtcQualityStats> = _qualityStats.asStateFlow()

    fun getEglContext(): EglBase.Context? {
        ensureInitialized()
        return eglBase?.eglBaseContext
    }

    @Synchronized
    fun ensureInitialized(): Boolean {
        if (factory != null) return true
        return runCatching {
            val egl = EglBase.create()
            eglBase = egl
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()
            true
        }.onFailure {
            Log.w("WebRtcEngine", "WebRTC native init unavailable in current runtime: ${it.message}")
        }.getOrDefault(false)
    }

    fun startPeerSession(
        iceServers: List<IceServerConfig>,
        enableAudio: Boolean,
        enableVideo: Boolean,
        createDataChannel: Boolean,
        callbacks: RtcSessionCallbacks
    ): Boolean {
        if (!ensureInitialized()) return false
        val pcf = factory ?: return false

        synchronized(lock) {
            closeSessionUnlocked()
            remoteDescriptionSet = false
            pendingRemoteIceCandidates.clear()

            val rtcIceServers = iceServers.mapNotNull { cfg ->
                if (cfg.urls.isEmpty()) null
                else PeerConnection.IceServer.builder(cfg.urls).apply {
                    if (!cfg.username.isNullOrBlank()) setUsername(cfg.username)
                    if (!cfg.credential.isNullOrBlank()) setPassword(cfg.credential)
                }.createIceServer()
            }.ifEmpty {
                listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
            }

            val rtcConfig = PeerConnection.RTCConfiguration(rtcIceServers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }

            peerConnection = pcf.createPeerConnection(
                rtcConfig,
                object : PeerConnection.Observer {
                    override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
                    override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                        newState?.let { callbacks.onIceConnectionStateChanged(it) }
                    }
                    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                    override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
                    override fun onIceCandidate(candidate: IceCandidate?) {
                        candidate?.let { callbacks.onLocalIceCandidate(it) }
                    }
                    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                    override fun onAddStream(stream: MediaStream?) {
                        stream?.videoTracks?.firstOrNull()?.let { track ->
                            _remoteVideoTrackFlow.value = track
                            callbacks.onRemoteVideoTrack(track)
                        }
                    }
                    override fun onRemoveStream(stream: MediaStream?) {}
                    override fun onDataChannel(dc: DataChannel?) {
                        dc?.let { channel ->
                            attachDataChannelObserver(channel, callbacks)
                            dataChannel = channel
                            callbacks.onDataChannelOpened(channel)
                        }
                    }
                    override fun onRenegotiationNeeded() {}
                }
            ) ?: return false

            if (enableAudio) {
                val audioConstraints = MediaConstraints()
                audioSource = pcf.createAudioSource(audioConstraints)
                localAudioTrack = pcf.createAudioTrack("cipherlink_audio", audioSource).apply {
                    setEnabled(true)
                }
                peerConnection?.addTrack(localAudioTrack, listOf("cipherlink_stream"))
            }

            if (enableVideo) {
                startLocalVideoUnlocked(pcf)
            }

            if (createDataChannel) {
                val init = DataChannel.Init().apply {
                    ordered = true
                }
                val dc = peerConnection?.createDataChannel("cipherlink_file_channel", init)
                if (dc != null) {
                    dataChannel = dc
                    attachDataChannelObserver(dc, callbacks)
                }
            }
            return true
        }
    }

    private fun startLocalVideoUnlocked(pcf: PeerConnectionFactory) {
        val egl = eglBase ?: return
        val enumerator = Camera2Enumerator(context)
        val deviceName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull() ?: return
        val capturer = enumerator.createCapturer(deviceName, null) ?: return
        val helper = SurfaceTextureHelper.create("CipherLinkCaptureThread", egl.eglBaseContext)
        val source = pcf.createVideoSource(capturer.isScreencast)
        capturer.initialize(helper, context, source.capturerObserver)
        capturer.startCapture(640, 480, 24)

        val track = pcf.createVideoTrack("cipherlink_video", source).apply {
            setEnabled(true)
        }
        peerConnection?.addTrack(track, listOf("cipherlink_stream"))

        videoCapturer = capturer
        surfaceTextureHelper = helper
        videoSource = source
        localVideoTrack = track
        _localVideoTrackFlow.value = track
    }

    private fun attachDataChannelObserver(channel: DataChannel, callbacks: RtcSessionCallbacks) {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (channel.state() == DataChannel.State.OPEN) {
                    callbacks.onDataChannelOpened(channel)
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer?) {
                val buf = buffer?.data ?: return
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                callbacks.onDataChannelMessage(bytes, buffer.binary)
            }
        })
    }

    fun createOffer(iceRestart: Boolean = false, onSdpCreated: (SessionDescription) -> Unit) {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints().apply {
            if (iceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        pc.createOffer(
            simpleSdpObserver(
                onCreate = { sdp ->
                    pc.setLocalDescription(
                        simpleSdpObserver(onSetSuccess = { onSdpCreated(sdp) }),
                        sdp
                    )
                }
            ),
            constraints
        )
    }

    fun applyRemoteOfferAndCreateAnswer(
        remoteSdp: String,
        onAnswerCreated: (SessionDescription) -> Unit
    ) {
        val pc = peerConnection ?: return
        val offer = SessionDescription(SessionDescription.Type.OFFER, remoteSdp)
        pc.setRemoteDescription(
            simpleSdpObserver(
                onSetSuccess = {
                    drainPendingIceCandidates()
                    pc.createAnswer(
                        simpleSdpObserver(
                            onCreate = { answer ->
                                pc.setLocalDescription(
                                    simpleSdpObserver(onSetSuccess = { onAnswerCreated(answer) }),
                                    answer
                                )
                            }
                        ),
                        MediaConstraints()
                    )
                }
            ),
            offer
        )
    }

    fun applyRemoteAnswer(remoteSdp: String) {
        val pc = peerConnection ?: return
        val answer = SessionDescription(SessionDescription.Type.ANSWER, remoteSdp)
        pc.setRemoteDescription(
            simpleSdpObserver(onSetSuccess = { drainPendingIceCandidates() }),
            answer
        )
    }

    fun addRemoteIceCandidate(candidate: IceCandidate) {
        synchronized(lock) {
            if (!remoteDescriptionSet) {
                pendingRemoteIceCandidates.add(candidate)
            } else {
                peerConnection?.addIceCandidate(candidate)
            }
        }
    }

    private fun drainPendingIceCandidates() {
        synchronized(lock) {
            remoteDescriptionSet = true
            pendingRemoteIceCandidates.forEach { candidate ->
                peerConnection?.addIceCandidate(candidate)
            }
            pendingRemoteIceCandidates.clear()
        }
    }

    fun sendDataChannelBytes(bytes: ByteArray, binary: Boolean = true): Boolean {
        val dc = dataChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), binary))
    }

    fun bufferedDataChannelAmount(): Long = dataChannel?.bufferedAmount() ?: 0L

    fun setMicMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
    }

    fun setVideoEnabled(enabled: Boolean) {
        localVideoTrack?.setEnabled(enabled)
    }

    fun switchCamera() {
        videoCapturer?.switchCamera(null)
    }

    /**
     * Adaptive video quality controller based on packet loss and RTT, prioritizing stability over resolution.
     */
    fun applyAdaptiveVideoQuality(packetLossPct: Double, rttMs: Double) {
        val tier = when {
            packetLossPct > 8.0 || rttMs > 450.0 -> AdaptiveQualityTier.LOW_360P
            packetLossPct > 3.0 || rttMs > 250.0 -> AdaptiveQualityTier.BALANCED_480P
            else -> AdaptiveQualityTier.HIGH_720P
        }
        val targetBitrateBps = when (tier) {
            AdaptiveQualityTier.HIGH_720P -> 1_200_000
            AdaptiveQualityTier.BALANCED_480P -> 600_000
            AdaptiveQualityTier.LOW_360P -> 250_000
            AdaptiveQualityTier.AUDIO_ONLY_FALLBACK -> 64_000
        }
        val targetFps = when (tier) {
            AdaptiveQualityTier.HIGH_720P -> 30
            AdaptiveQualityTier.BALANCED_480P -> 24
            AdaptiveQualityTier.LOW_360P -> 15
            AdaptiveQualityTier.AUDIO_ONLY_FALLBACK -> 5
        }
        val sender = peerConnection?.senders?.firstOrNull { it.track()?.kind() == "video" }
        sender?.let {
            val params = it.parameters
            params.encodings.forEach { enc: RtpParameters.Encoding ->
                enc.maxBitrateBps = targetBitrateBps
                enc.maxFramerate = targetFps
            }
            it.parameters = params
        }
        _qualityStats.value = RtcQualityStats(
            tier = tier,
            bitrateKbps = targetBitrateBps / 1000,
            packetLossPct = packetLossPct,
            rttMs = rttMs
        )
    }

    fun closeSession() {
        synchronized(lock) {
            closeSessionUnlocked()
        }
    }

    private fun closeSessionUnlocked() {
        remoteDescriptionSet = false
        pendingRemoteIceCandidates.clear()
        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null
        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null
        runCatching { localVideoTrack?.dispose() }
        localVideoTrack = null
        _localVideoTrackFlow.value = null
        _remoteVideoTrackFlow.value = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { dataChannel?.close() }
        runCatching { dataChannel?.dispose() }
        dataChannel = null
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
    }

    private fun simpleSdpObserver(
        onCreate: ((SessionDescription) -> Unit)? = null,
        onSetSuccess: (() -> Unit)? = null
    ) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {
            if (sdp != null) onCreate?.invoke(sdp)
        }
        override fun onSetSuccess() {
            onSetSuccess?.invoke()
        }
        override fun onCreateFailure(error: String?) {
            Log.w("WebRtcEngine", "SDP create failed: $error")
        }
        override fun onSetFailure(error: String?) {
            Log.w("WebRtcEngine", "SDP set failed: $error")
        }
    }
}
