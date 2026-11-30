package com.ailepusulasi.app.stream

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.MutableLiveData
import com.google.firebase.firestore.ListenerRegistration

/**
 * Kamera cihazında çalışan, foregroundServiceType="camera|microphone" servis.
 * Çalıştığı sürece kalıcı "Canlı Yayın Aktif" bildirimi (Durdur butonlu) gösterilir.
 *
 * Komutlar:
 *  - ACTION_START_CAMERA : kamera + mikrofon yayını (ACTION_START eski adıyla aynı davranır)
 *  - ACTION_START_AUDIO  : sadece mikrofon yayını (kamera açılmaz, kamera izni gerekmez,
 *                          foreground servis tipi sadece MICROPHONE olur)
 *  - ACTION_STOP         : yayını durdurur
 * LifecycleService olması CameraX'in servis içinde bindToLifecycle kullanabilmesi içindir.
 */
class CameraStreamService : LifecycleService() {

    private var streamer: CameraStreamer? = null
    private var familyListener: ListenerRegistration? = null
    private var familyId: String? = null
    private var started = false
    private var audioOnlyMode = false
    private val main = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopStreaming(clearRequest = true)
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_START_CAMERA, ACTION_START_AUDIO -> {
                val audioOnly = intent?.action == ACTION_START_AUDIO
                if (isRunning) {
                    if (audioOnly != audioOnlyMode) {
                        Log.w(TAG, "Yayın zaten çalışıyor; mod değiştirmek için önce durdurun")
                    }
                    return START_NOT_STICKY
                }
                val fid = intent?.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
                // Bildirimin "aç" intent'inde familyId'nin olması için foreground'dan ÖNCE atanır
                familyId = fid
                audioOnlyMode = audioOnly
                beginForeground(audioOnly)
                if (fid == null || !hasMediaPermissions(audioOnly)) {
                    stopSelfSafely(); return START_NOT_STICKY
                }
                isRunning = true
                isAudioOnly = audioOnly
                streaming.postValue(true)
                watchFamily(fid, audioOnly)
            }
            else -> {
                stopSelf(); return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun beginForeground(audioOnly: Boolean) {
        createChannel()
        val notification = buildNotification(audioOnly)
        // Sadece ses yayınında CAMERA tipi istenmez: kamera izni olmasa da servis başlayabilir
        val type = if (audioOnly) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
        } catch (e: SecurityException) {
            // İzin yoksa veya Android 14'te arka plandan başlatıldıysa buraya düşer
            Log.e(TAG, "Foreground servis başlatılamadı", e)
            stopSelf()
        }
    }

    private fun watchFamily(fid: String, audioOnly: Boolean) {
        streamer = CameraStreamer(applicationContext, this, fid) {
            main.post { stopStreaming(clearRequest = true) }
        }
        familyListener = StreamSignaling.familyRef(fid).addSnapshotListener { snap, _ ->
            snap ?: return@addSnapshotListener
            val requested = snap.getBoolean(StreamSignaling.FIELD_REQUEST) == true
            val front = snap.getString(StreamSignaling.FIELD_FACING) != "back"
            when {
                !requested -> stopStreaming(clearRequest = false) // izleyici isteği kapattı
                !started -> {
                    started = true
                    streamer?.start(front, audioOnly)
                }
                else -> streamer?.setFacing(front) // sadece ses modunda kamera olmadığı için etkisiz
            }
        }
    }

    private fun stopStreaming(clearRequest: Boolean) {
        if (!isRunning) {
            stopSelfSafely(); return
        }
        isRunning = false
        isAudioOnly = false
        familyListener?.remove()
        familyListener = null
        streamer?.stop()
        streamer = null
        val fid = familyId
        if (clearRequest && fid != null) {
            StreamSignaling.familyRef(fid).update(StreamSignaling.FIELD_REQUEST, false)
        }
        streaming.postValue(false)
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (isRunning) {
            isRunning = false
            isAudioOnly = false
            familyListener?.remove()
            streamer?.stop()
            streaming.postValue(false)
        }
        super.onDestroy()
    }

    /** Sadece ses: RECORD_AUDIO yeterli. Kamera yayını: CAMERA + RECORD_AUDIO. */
    private fun hasMediaPermissions(audioOnly: Boolean): Boolean {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (audioOnly) return mic
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        return cam && mic
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Canlı Yayın", NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Kamera veya mikrofon yayını yapılırken gösterilir"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(audioOnly: Boolean): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP), flags
        )
        val openIntent = PendingIntent.getActivity(
            this, 2, Intent(this, CameraModeActivity::class.java)
                .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(
                if (audioOnly) android.R.drawable.ic_btn_speak_now
                else android.R.drawable.ic_menu_camera
            )
            .setContentTitle("Canlı Yayın Aktif")
            .setContentText(
                if (audioOnly) "Mikrofon şu anda yayın yapıyor"
                else "Kamera ve mikrofon şu anda yayın yapıyor"
            )
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Durdur", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "CameraStreamService"
        /** Eski ad; ACTION_START_CAMERA ile aynı davranır (kamera + mikrofon). */
        const val ACTION_START = "com.ailepusulasi.app.stream.START"
        const val ACTION_START_CAMERA = "com.ailepusulasi.app.stream.START_CAMERA"
        const val ACTION_START_AUDIO = "com.ailepusulasi.app.stream.START_AUDIO"
        const val ACTION_STOP = "com.ailepusulasi.app.stream.STOP"
        private const val CHANNEL_ID = "stream_channel"
        private const val NOTIF_ID = 4201

        @Volatile
        var isRunning = false
            private set

        /** Çalışan yayın sadece ses ise true (UI'da mod göstermek için). */
        @Volatile
        var isAudioOnly = false
            private set

        /** UI'ın "Canlı Yayın Aktif" bandını göstermesi için. */
        val streaming = MutableLiveData(false)

        /** Eski çağrılarla uyum için: kamera + mikrofon yayını başlatır. */
        fun start(context: Context, familyId: String) = startCamera(context, familyId)

        /** Kamera + mikrofon. Yalnızca uygulama ÖN PLANDAYKEN çağır; bkz. Android 14 kısıtı. */
        fun startCamera(context: Context, familyId: String) = launch(context, familyId, ACTION_START_CAMERA)

        /** Sadece mikrofon (kamera açılmaz). Yalnızca uygulama ÖN PLANDAYKEN çağır. */
        fun startAudio(context: Context, familyId: String) = launch(context, familyId, ACTION_START_AUDIO)

        private fun launch(context: Context, familyId: String, action: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, CameraStreamService::class.java)
                    .setAction(action)
                    .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, CameraStreamService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
