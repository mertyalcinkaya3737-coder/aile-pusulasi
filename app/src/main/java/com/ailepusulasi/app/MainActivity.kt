package com.ailepusulasi.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlin.random.Random

/**
 * Rol seçimi (Ebeveyn / Çocuk Cihazı), 6 haneli eşleştirme ve izin akışını yönetir.
 *
 * NOT: Bu ekran kamera/mikrofon ile ilgili hiçbir izin istemez veya buton barındırmaz.
 * Mevcut canlı yayın modülü (stream paketi) bu akışa kasıtlı olarak bağlanmamıştır.
 */
class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("aile_pusulasi", Context.MODE_PRIVATE) }
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }

    private var familyListener: ListenerRegistration? = null
    private var locationListener: ListenerRegistration? = null
    private val root by lazy { ScrollView(this) }
    private val container by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
    }

    // --- İzin istekleri ---
    private val requestLocationPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val fineGranted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (fineGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            requestNotificationPermissionIfNeeded()
        }
    }

    private val requestBackgroundLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { requestNotificationPermissionIfNeeded() }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { continueChildSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(root)
        root.addView(container)

        val role = prefs.getString("role", null)
        val familyId = prefs.getString("familyId", null)

        when {
            role == "parent" && familyId != null -> showParentDashboard(familyId)
            role == "child" && familyId != null -> showChildStatus(familyId)
            else -> showRoleSelection()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        familyListener?.remove()
        locationListener?.remove()
    }

    // ---------------------------------------------------------------------
    // Rol seçimi
    // ---------------------------------------------------------------------

    private fun showRoleSelection() {
        container.removeAllViews()
        container.addView(titleView("Aile Pusulası"))
        container.addView(subtitleView("Bu cihaz hangi rolde kullanılacak?"))

        container.addView(bigButton("Ebeveyn Cihazı") { startParentSetup() })
        container.addView(spacer())
        container.addView(bigButton("Çocuk Cihazı") { startChildSetup() })
    }

    // ---------------------------------------------------------------------
    // Ebeveyn akışı
    // ---------------------------------------------------------------------

    private fun startParentSetup() {
        ensureSignedIn { uid ->
            val code = generateSixDigitCode()
            val familyRef = db.collection("families").document(code)
            familyRef.set(
                mapOf(
                    "parentUid" to uid,
                    "childUid" to null,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).addOnSuccessListener {
                prefs.edit().putString("role", "parent").putString("familyId", code).apply()
                showPairingWait(code)
            }.addOnFailureListener {
                toast("Aile kaydı oluşturulamadı: ${it.message}")
            }
        }
    }

    private fun showPairingWait(familyId: String) {
        container.removeAllViews()
        container.addView(titleView("Eşleştirme Kodu"))
        container.addView(subtitleView("Çocuğun cihazına bu kodu girin:"))
        container.addView(
            TextView(this).apply {
                text = familyId
                textSize = 42f
                gravity = Gravity.CENTER
                setPadding(0, 48, 0, 48)
            }
        )
        val waiting = subtitleView("Eşleştirme bekleniyor…")
        container.addView(waiting)

        familyListener?.remove()
        familyListener = db.collection("families").document(familyId)
            .addSnapshotListener { snap, _ ->
                val childUid = snap?.getString("childUid")
                if (childUid != null) {
                    showParentDashboard(familyId)
                }
            }
    }

    private fun showParentDashboard(familyId: String) {
        container.removeAllViews()
        container.addView(titleView("Ebeveyn Paneli"))
        container.addView(subtitleView("Aile kodu: $familyId"))

        val locationText = TextView(this).apply { text = "Konum: yükleniyor…" }
        container.addView(sectionTitle("Son Konum"))
        container.addView(locationText)

        container.addView(spacer())
        container.addView(
            bigButton("Konumu Şimdi Güncelle") {
                // Kamera/mikrofon İLE İLGİLİ DEĞİL: yalnızca anlık bir konum isteği yazar.
                // ProtectionService bu tek eylemi dinler; başka bir eylem işlemez.
                db.collection("families").document(familyId).collection("commands")
                    .add(
                        mapOf(
                            "action" to "REQUEST_LOCATION_NOW",
                            "requestedAt" to FieldValue.serverTimestamp()
                        )
                    )
                toast("Konum güncelleme isteği gönderildi")
            }
        )

        val usageText = TextView(this).apply { text = "Kullanım süresi: yükleniyor…" }
        container.addView(spacer())
        container.addView(sectionTitle("Bugünkü Uygulama Kullanımı"))
        container.addView(usageText)

        val blockedAppsInput = EditText(this).apply {
            hint = "Kısıtlanacak paket adı (ör. com.instagram.android)"
        }
        container.addView(spacer())
        container.addView(sectionTitle("Kısıtlı Uygulamalar"))
        container.addView(blockedAppsInput)
        container.addView(
            bigButton("Kısıtlanan Listesine Ekle") {
                val pkg = blockedAppsInput.text.toString().trim()
                if (pkg.isNotEmpty()) {
                    db.collection("families").document(familyId)
                        .collection("controls").document("block_list")
                        .set(mapOf("packages" to FieldValue.arrayUnion(pkg)), com.google.firebase.firestore.SetOptions.merge())
                    blockedAppsInput.setText("")
                    toast("Eklendi: $pkg")
                }
            }
        )

        locationListener?.remove()
        locationListener = db.collection("families").document(familyId)
            .collection("locations")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(1)
            .addSnapshotListener { snap, _ ->
                val doc = snap?.documents?.firstOrNull()
                if (doc != null) {
                    val lat = doc.getDouble("lat")
                    val lng = doc.getDouble("lng")
                    locationText.text = "Konum: $lat, $lng"
                }
            }

        db.collection("families").document(familyId)
            .collection("usage_stats").document(todayKey())
            .addSnapshotListener { snap, _ ->
                val data = snap?.data
                if (data != null) {
                    usageText.text = data.entries.joinToString("\n") { (pkg, minutes) -> "$pkg: $minutes dk" }
                } else {
                    usageText.text = "Henüz veri yok"
                }
            }
    }

    // ---------------------------------------------------------------------
    // Çocuk akışı
    // ---------------------------------------------------------------------

    private fun startChildSetup() {
        container.removeAllViews()
        container.addView(titleView("Çocuk Cihazı"))
        container.addView(subtitleView("Ebeveyninizin verdiği 6 haneli kodu girin:"))

        val codeInput = EditText(this).apply {
            hint = "123456"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        container.addView(codeInput)
        container.addView(
            bigButton("Eşleştir") {
                val code = codeInput.text.toString().trim()
                if (code.length == 6) pairChild(code) else toast("6 haneli kodu girin")
            }
        )
    }

    private fun pairChild(code: String) {
        ensureSignedIn { uid ->
            val ref = db.collection("families").document(code)
            ref.get().addOnSuccessListener { snap ->
                if (!snap.exists()) {
                    toast("Kod bulunamadı")
                    return@addOnSuccessListener
                }
                if (snap.getString("childUid") != null) {
                    toast("Bu kod zaten kullanılmış")
                    return@addOnSuccessListener
                }
                ref.update(
                    mapOf(
                        "childUid" to uid,
                        "pairedAt" to FieldValue.serverTimestamp()
                    )
                ).addOnSuccessListener {
                    prefs.edit().putString("role", "child").putString("familyId", code).apply()
                    requestChildPermissions()
                }.addOnFailureListener {
                    toast("Eşleştirme başarısız: ${it.message}")
                }
            }
        }
    }

    private fun requestChildPermissions() {
        container.removeAllViews()
        container.addView(titleView("İzinler"))
        container.addView(
            subtitleView(
                "Aile Pusulası'nın konum paylaşımı, ekran süresi raporu ve " +
                    "uygulama kısıtlaması özelliklerini kullanabilmesi için birkaç izin gerekiyor. " +
                    "Bu cihazda her zaman görünür bir bildirim gösterilecektir."
            )
        )
        container.addView(
            bigButton("İzinlere Devam Et") {
                requestLocationPermissions.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            continueChildSetup()
        }
    }

    private fun continueChildSetup() {
        container.removeAllViews()
        container.addView(titleView("Son Adımlar"))
        container.addView(subtitleView("Aşağıdaki iki ayarı açın, ardından geri dönün:"))

        container.addView(
            bigButton("Kullanım Erişimi İzni (Ekran Süresi)") {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        )
        container.addView(spacer())
        container.addView(
            bigButton("Erişilebilirlik İzni (Uygulama Kısıtlama)") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )
        container.addView(spacer())
        container.addView(
            bigButton("Pil Optimizasyonu Muafiyeti") {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        )
        container.addView(spacer())
        container.addView(
            bigButton("Kurulumu Tamamla") {
                val familyId = prefs.getString("familyId", null) ?: return@bigButton
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, ProtectionService::class.java).putExtra("familyId", familyId)
                )
                showChildStatus(familyId)
            }
        )
    }

    private fun showChildStatus(familyId: String) {
        container.removeAllViews()
        container.addView(titleView("Aile Pusulası Aktif"))
        container.addView(
            subtitleView(
                "Bu cihaz $familyId aile koduyla eşleşti. Konum paylaşımı bildirim " +
                    "çubuğunda her zaman görünür olarak çalışıyor."
            )
        )
    }

    // ---------------------------------------------------------------------
    // Yardımcılar
    // ---------------------------------------------------------------------

    private fun ensureSignedIn(onReady: (uid: String) -> Unit) {
        val current = auth.currentUser
        if (current != null) {
            onReady(current.uid)
            return
        }
        auth.signInAnonymously()
            .addOnSuccessListener { result -> result.user?.uid?.let(onReady) }
            .addOnFailureListener { toast("Giriş başarısız: ${it.message}") }
    }

    private fun generateSixDigitCode(): String = (100000..999999).random().toString()

    private fun todayKey(): String {
        val cal = java.util.Calendar.getInstance()
        return "%04d%02d%02d".format(
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH)
        )
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun titleView(text: String) = TextView(this).apply {
        this.text = text
        textSize = 24f
        setPadding(0, 0, 0, 24)
    }

    private fun subtitleView(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setPadding(0, 0, 0, 24)
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setPadding(0, 24, 0, 8)
    }

    private fun bigButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun spacer() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 24)
    }
}
