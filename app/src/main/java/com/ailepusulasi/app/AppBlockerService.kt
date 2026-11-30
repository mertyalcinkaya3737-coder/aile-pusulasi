package com.ailepusulasi.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/**
 * Ebeveynin belirlediği paket adları ön plana geldiğinde görünür bir uyarı ekranı açar.
 * Hiçbir ekran içeriğini okumaz veya kaydetmez; yalnızca ön plandaki paket adına bakar.
 */
class AppBlockerService : AccessibilityService() {

    private var blockedPackages: Set<String> = emptySet()
    private var familyListener: ListenerRegistration? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 200
        }

        val prefs = getSharedPreferences("aile_pusulasi", MODE_PRIVATE)
        val familyId = prefs.getString("familyId", null) ?: return

        familyListener = FirebaseFirestore.getInstance()
            .collection("families").document(familyId)
            .collection("controls").document("block_list")
            .addSnapshotListener { snap, _ ->
                @Suppress("UNCHECKED_CAST")
                val list = snap?.get("packages") as? List<String>
                blockedPackages = list?.toSet() ?: emptySet()
            }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (pkg in blockedPackages) {
            val intent = Intent(this, BlockedAccessActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra("blockedPackage", pkg)
            }
            startActivity(intent)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        familyListener?.remove()
    }
}

/**
 * Kısıtlanan bir uygulama açılmaya çalışıldığında gösterilen, tamamen görünür uyarı ekranı.
 */
class BlockedAccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 200, 64, 64)
        }
        val blockedPackage = intent.getStringExtra("blockedPackage") ?: ""

        layout.addView(
            TextView(this).apply {
                text = "Ekran Süresi / Erişim Kısıtlandı"
                textSize = 22f
                setPadding(0, 0, 0, 24)
            }
        )
        layout.addView(
            TextView(this).apply {
                text = "\"$blockedPackage\" uygulaması ebeveyniniz tarafından kısıtlandı."
                textSize = 16f
                setPadding(0, 0, 0, 48)
            }
        )
        layout.addView(
            Button(this).apply {
                text = "Ana Ekrana Dön"
                setOnClickListener {
                    startActivity(
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                    finish()
                }
            }
        )

        setContentView(layout)
    }

    override fun onBackPressed() {
        // Geri tuşuyla kısıtlanan uygulamaya dönülmesini engeller.
        moveTaskToBack(true)
    }
}
