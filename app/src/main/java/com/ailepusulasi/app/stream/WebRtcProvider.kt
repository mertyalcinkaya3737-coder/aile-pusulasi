package com.ailepusulasi.app.stream

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** Tek bir PeerConnectionFactory + EGL bağlamı (iki cihaz rolü için de ortak). */
object WebRtcProvider {

    private const val TAG = "WebRtcProvider"

    // Metered.ca kimlik bilgileri
    private const val METERED_USERNAME = "a5cc0da36680ed39e97bf727"
    private const val METERED_PASSWORD = "jHu7Dm5lO/oeJBFP"

    val eglBase: EglBase by lazy { EglBase.create() }

    /**
     * Metered.ca STUN + TURN sunucuları.
     * TURN; UDP/TCP 80, 443 ve TLS (turns) 443 üzerinden denenir. Bu sayede simetrik NAT'lı
     * mobil veride (4G/5G) ve kısıtlı ağlarda bağlantı relay üzerinden kurulabilir.
     */
    val iceServers: List<PeerConnection.IceServer> = listOf(
        PeerConnection.IceServer.builder("stun:stun.relay.metered.ca:80")
            .createIceServer(),
        PeerConnection.IceServer.builder(
            listOf(
                "turn:global.relay.metered.ca:80",
                "turn:global.relay.metered.ca:80?transport=tcp",
                "turn:global.relay.metered.ca:443",
                "turns:global.relay.metered.ca:443?transport=tcp"
            )
        )
            .setUsername(METERED_USERNAME)
            .setPassword(METERED_PASSWORD)
            .createIceServer()
    )

    /**
     * Hem CameraStreamer hem StreamViewer bu yapılandırmayı kullanmalıdır.
     * - IceTransportsType.ALL: host/srflx/relay adayların hepsi kullanılır.
     * - GATHER_CONTINUALLY: Wi-Fi <-> 4G/5G geçişinde yeni ağ adayları toplanmaya devam eder.
     */
    fun rtcConfig(): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

    @Volatile
    private var factory: PeerConnectionFactory? = null

    fun factory(context: Context): PeerConnectionFactory =
        factory ?: synchronized(this) {
            factory ?: build(context.applicationContext).also { factory = it }
        }

    private fun build(appContext: Context): PeerConnectionFactory {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .createInitializationOptions()
        )
        val audioModule = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()

        return PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioModule)
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    /**
     * Yerel medya kaynaklarını oluşturur.
     *
     * audioOnly = true  -> Sadece mikrofon: VideoSource, VideoTrack ve CameraXVideoCapturer
     *                      hiç oluşturulmaz, kamera açılmaz.
     * audioOnly = false -> Mikrofon + kamera (önceki davranış).
     */
    fun createLocalMedia(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        front: Boolean,
        audioOnly: Boolean = false,
        width: Int = 640,
        height: Int = 480,
        fps: Int = 20
    ): LocalMedia {
        val appContext = context.applicationContext
        val f = factory(appContext)

        val audioSource = f.createAudioSource(MediaConstraints())
        val audioTrack = f.createAudioTrack("audio0", audioSource)

        if (audioOnly) {
            Log.d(TAG, "Sadece ses yayını: kamera başlatılmadı")
            return LocalMedia(audioSource, audioTrack, null, null, null)
        }

        val videoSource = f.createVideoSource(false)
        val capturer = CameraXVideoCapturer(appContext, lifecycleOwner, front).also {
            it.initialize(null, appContext, videoSource.capturerObserver)
            it.startCapture(width, height, fps)
        }
        val videoTrack = f.createVideoTrack("video0", videoSource)
        return LocalMedia(audioSource, audioTrack, videoSource, videoTrack, capturer)
    }
}

/** createLocalMedia'nın sonucu. Video alanları audioOnly modunda null'dır. */
class LocalMedia internal constructor(
    private val audioSource: AudioSource,
    val audioTrack: AudioTrack,
    private val videoSource: VideoSource?,
    val videoTrack: VideoTrack?,
    private val capturer: CameraXVideoCapturer?
) {
    val audioOnly: Boolean get() = videoTrack == null

    /** Mevcut track'leri PeerConnection'a ekler (video varsa önce video, sonra ses). */
    fun attachTo(peer: PeerConnection) {
        videoTrack?.let { peer.addTrack(it, listOf("stream0")) }
        peer.addTrack(audioTrack, listOf("stream0"))
    }

    /** Ön/arka kamera değişimi. Sadece ses modunda hiçbir şey yapmaz. */
    fun setFacing(front: Boolean) {
        capturer?.switchCamera(front)
    }

    /**
     * Kaynakları serbest bırakır. PeerConnection close() + dispose() çağrıldıktan SONRA çağır.
     */
    fun release() {
        try {
            capturer?.stopCapture()
            capturer?.dispose()
            videoTrack?.dispose()
            videoSource?.dispose()
            audioTrack.dispose()
            audioSource.dispose()
        } catch (e: Exception) {
            Log.e("LocalMedia", "release", e)
        }
    }
}

/** Sadece ihtiyaç duyulan callback'leri override etmek için boş SdpObserver. */
open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

/** Sadece ihtiyaç duyulan callback'leri override etmek için boş PeerConnection.Observer. */
open class SimplePcObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
    override fun onAddStream(stream: MediaStream?) {}
    override fun onRemoveStream(stream: MediaStream?) {}
    override fun onDataChannel(channel: DataChannel?) {}
    override fun onRenegotiationNeeded() {}
    override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {}
    override fun onTrack(transceiver: RtpTransceiver?) {}
}
