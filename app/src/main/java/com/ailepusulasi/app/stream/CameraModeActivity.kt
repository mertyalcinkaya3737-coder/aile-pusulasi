package com.ailepusulasi.app.stream

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ailepusulasi.app.R
import com.google.firebase.firestore.ListenerRegistration

/**
 * Kamera cihazının "Bebek Monitörü / Kamera Modu" ekranı.
 * Ekran açık ve uygulama ön plandayken stream_request=true gelince yayını başlatır.
 * (Android 14'te kamera türündeki foreground servis arka plandan başlatılamaz.)
 * Açarken: startActivity(Intent(this, CameraModeActivity::class.java)
 *                          .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId))
 */
class CameraModeActivity : AppCompatActivity() {

    private lateinit var familyId: String
    private lateinit var statusText: TextView
    private lateinit var banner: LinearLayout
    private var requestListener: ListenerRegistration? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshStatus()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fid = intent.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
        if (fid == null) {
            finish(); return
        }
        familyId = fid
        setContentView(R.layout.activity_camera_mode)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        statusText = findViewById(R.id.statusText)
        banner = findViewById(R.id.liveBanner)
        findViewById<Button>(R.id.stopButton).setOnClickListener {
            CameraStreamService.stop(this)
        }

        CameraStreamService.streaming.observe(this) { live ->
            banner.visibility = if (live) View.VISIBLE else View.GONE
            refreshStatus()
        }

        if (!hasMediaPermissions()) permissionLauncher.launch(requiredPermissions())
    }

    override fun onStart() {
        super.onStart()
        requestListener = StreamSignaling.familyRef(familyId).addSnapshotListener { snap, _ ->
            val requested = snap?.getBoolean(StreamSignaling.FIELD_REQUEST) == true
            if (requested && !CameraStreamService.isRunning && hasMediaPermissions()) {
                CameraStreamService.start(this, familyId)
            }
        }
    }

    override fun onStop() {
        requestListener?.remove()
        requestListener = null
        super.onStop()
    }

    private fun refreshStatus() {
        statusText.text = when {
            CameraStreamService.isRunning -> "Yayın yapılıyor"
            !hasMediaPermissions() -> "Kamera ve mikrofon izni gerekli"
            else -> "Hazır — izleyici bağlanmayı bekliyor.\nBu ekranı açık bırakın."
        }
    }

    private fun requiredPermissions(): Array<String> = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private fun hasMediaPermissions() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
