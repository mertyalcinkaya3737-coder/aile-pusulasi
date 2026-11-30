package com.ailepusulasi.app

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.ailepusulasi.app.stream.CameraStreamService
import com.google.android.gms.location.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

class ProtectionService : Service() {

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var commandListener: ListenerRegistration? = null
    private val db = FirebaseFirestore.getInstance()
    private var familyId: String = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("AilePusulasiPrefs", Context.MODE_PRIVATE)
        familyId = intent?.getStringExtra("familyId") ?: prefs.getString("familyId", "") ?: ""

        startSilentForegroundNotification()

        if (familyId.isNotEmpty()) {
            startLocationUpdates()
            listenForCommands()
        }

        return START_STICKY
    }

    private fun startSilentForegroundNotification() {
        val channelId = "aile_pusulasi_servis"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Sistem Koruma Servisi",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Aile Pusulası")
            .setContentText("Cihaz koruması aktif")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .build()

        startForeground(101, notification)
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 30000L)
            .setMinUpdateIntervalMillis(15000L)
            .build()

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                val data = hashMapOf(
                    "lat" to loc.latitude,
                    "lng" to loc.longitude,
                    "timestamp" to System.currentTimeMillis()
                )
                db.collection("families").document(familyId)
                    .collection("live_location").document("current")
                    .set(data)
            }
        }
        fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
    }

    private fun listenForCommands() {
        commandListener?.remove()
        commandListener = db.collection("families").document(familyId)
            .collection("commands").document("latest")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null && snapshot.exists()) {
                    val action = snapshot.getString("action") ?: return@addSnapshotListener
                    when (action) {
                        "START_CAMERA" -> CameraStreamService.startCamera(this, familyId)
                        "START_AUDIO" -> CameraStreamService.startAudio(this, familyId)
                        "STOP_STREAM" -> {
                            val stopIntent = Intent(this, CameraStreamService::class.java).apply {
                                this.action = "ACTION_STOP"
                            }
                            startService(stopIntent)
                        }
                    }
                    snapshot.reference.update("action", "IDLE")
                }
            }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val restartIntent = Intent(applicationContext, this.javaClass)
        restartIntent.setPackage(packageName)
        startService(restartIntent)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        commandListener?.remove()
        if (::fusedLocationClient.isInitialized && ::locationCallback.isInitialized) {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
