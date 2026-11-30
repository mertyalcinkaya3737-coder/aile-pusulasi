package com.ailepusulasi.app.stream

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.ailepusulasi.app.R
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/**
 * İzleyici (ebeveyn) ekranı.
 * Açarken: startActivity(Intent(this, ViewerActivity::class.java)
 *                          .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId))
 */
class ViewerActivity : AppCompatActivity() {

    private lateinit var familyId: String
    private lateinit var renderer: SurfaceViewRenderer
    private lateinit var statusText: TextView
    private var viewer: StreamViewer? = null
    private var front = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fid = intent.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
        if (fid == null) {
            finish(); return
        }
        familyId = fid
        setContentView(R.layout.activity_viewer)

        statusText = findViewById(R.id.statusText)
        renderer = findViewById(R.id.renderer)
        renderer.init(WebRtcProvider.eglBase.eglBaseContext, null)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        renderer.setEnableHardwareScaler(true)

        findViewById<Button>(R.id.switchButton).setOnClickListener {
            front = !front
            viewer?.setFacing(front)
        }
        findViewById<Button>(R.id.closeButton).setOnClickListener { finish() }
    }

    override fun onStart() {
        super.onStart()
        viewer = StreamViewer(this, familyId, renderer) { statusText.text = it }.also { it.start() }
    }

    override fun onStop() {
        // İzleyici ekrandan ayrılınca kamera cihazındaki yayın da durdurulur
        viewer?.stop()
        viewer = null
        super.onStop()
    }

    override fun onDestroy() {
        renderer.release()
        super.onDestroy()
    }
}
