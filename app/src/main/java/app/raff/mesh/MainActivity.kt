package app.raff.mesh

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * رسائل رف من غير إنترنت.
 *
 * الشاشة دي قائمة المحادثات. الكود اللي فوق (مثلاً `raff-4821`) هو عنوان
 * الجهاز على الشبكة: الطرف التاني بيكتبه ويبدأ محادثة. اللي حواليك بيظهروا
 * في القائمة تحت، فتقدر تبدأ معاهم على طول.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        @Volatile
        var store: Store? = null
        @Volatile
        var mesh: MeshManager? = null
    }

    private lateinit var db: Store
    private lateinit var tokens: DeviceToken
    private lateinit var sync: Sync
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private lateinit var status: TextView
    private lateinit var myCode: TextView
    private lateinit var threads: LinearLayout
    private lateinit var nearby: LinearLayout
    private val myId: String = "u-" + UUID.randomUUID().toString().take(8)
    private val myCodeValue: String = "raff-" + (1000..9999).random()

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startMesh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Store(this)
        store = db
        tokens = DeviceToken(this)
        /* status بتتعمل بعدين في نفس onCreate، فالرد ممكن يوصل قبلها؛
           بنحميها بـisInitialized بدل ما نقع. */
        sync = Sync(this, db, tokens) { msg ->
            runOnUiThread { if (::status.isInitialized) status.text = msg }
        }

        // ٣١ ديسمبر ٢٠٢٦: الرفع بيحصل لما النت يرجع، مش في الخلفية طول الوقت.
        watchNetwork()
        pushPending()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 44, 28, 20)
        }

        val title = TextView(this).apply { text = "رسائل رف — من غير إنترنت"; textSize = 20f }
        myCode = TextView(this).apply {
            text = "كودك: $myCodeValue"
            textSize = 16f
            setPadding(0, 8, 0, 4)
        }
        status = TextView(this).apply {
            text = "بندوّر على موبايلات حوالينك…"
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }

        val newChat = Button(this).apply {
            text = "محادثة جديدة بكود"
            setOnClickListener { askCode() }
        }

        threads = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nearby = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(threads) }

        root.addView(title)
        root.addView(myCode)
        root.addView(status)
        root.addView(newChat)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(TextView(this).apply { text = "حواليك"; textSize = 14f; setPadding(0, 10, 0, 6) })
        root.addView(nearby)
        setContentView(root)

        askForPermissions()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun askForPermissions() {
        val wanted = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 31) {
            wanted += Manifest.permission.BLUETOOTH_SCAN
            wanted += Manifest.permission.BLUETOOTH_ADVERTISE
            wanted += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) {
            wanted += Manifest.permission.NEARBY_WIFI_DEVICES
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startMesh() else askPermissions.launch(missing.toTypedArray())
    }

    private fun startMesh() {
        if (mesh != null) return
        val manager = MeshManager(
            applicationContext,
            onEvent = { text -> runOnUiThread { status.text = text } },
            onPeers = { peers ->
                runOnUiThread {
                    nearby.removeAllViews()
                    if (peers.isEmpty()) {
                        nearby.addView(TextView(this).apply { text = "مفيش حد قريب لسه"; textSize = 13f })
                    }
                    for ((id, label) in peers) {
                        nearby.addView(Button(this).apply {
                            text = "ابدأ محادثة مع $label"
                            setOnClickListener { openThread(id, label) }
                        })
                    }
                }
            },
            onEnvelope = { env, _ ->
                if (env.to == myCodeValue || env.to == myId) {
                    val fresh = db.insert(env, mine = false)
                    if (fresh) runOnUiThread { render() }
                }
            },
        )
        manager.name = myCodeValue
        // تشفير الرسايل بين الأجهزة + مخزن الجيران (TOFU) + إعادة المحاولة.
        manager.store = db
        manager.seal = Seal(applicationContext)
        manager.start()
        mesh = manager
    }

    private fun askCode() {
        val field = EditText(this).apply {
            hint = "كود الطرف التاني (raff-1234)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("محادثة جديدة")
            .setView(field)
            .setPositiveButton("ابدأ") { _, _ ->
                val code = field.text.toString().trim()
                if (code.isNotEmpty()) openThread(code, code)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openThread(peerId: String, peerName: String) {
        startActivity(
            Intent(this, ThreadActivity::class.java)
                .putExtra(ThreadActivity.EXTRA_PEER_ID, peerId)
                .putExtra(ThreadActivity.EXTRA_PEER_NAME, peerName)
                .putExtra(ThreadActivity.EXTRA_MY_ID, myId)
                .putExtra(ThreadActivity.EXTRA_MY_CODE, myCodeValue)
        )
    }

    private fun render() {
        threads.removeAllViews()
        val rows = db.threads()
        status.text = "متصل: ${mesh?.peerCount() ?: 0} · رسايل: ${db.totalMessages()} · للرفع: ${db.pending()}"
        if (rows.isEmpty()) {
            threads.addView(TextView(this).apply {
                text = "مفيش محادثات. اكتب كود اللي عايز تكلمه، أو اختار حد من «حواليك»."
                textSize = 15f
                setPadding(0, 18, 0, 18)
            })
            return
        }
        val time = SimpleDateFormat("HH:mm", Locale("ar", "EG"))
        for (row in rows) {
            threads.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 12, 0, 14)
                setOnClickListener { openThread(row.peerId, row.peerName) }
                addView(TextView(this@MainActivity).apply {
                    text = row.peerName.ifEmpty { row.peerId } +
                        " · " + time.format(Date(row.lastAt)) +
                        if (row.unread > 0) " · جديد" else ""
                    textSize = 13f
                })
                addView(TextView(this@MainActivity).apply {
                    text = row.lastBody
                    textSize = 16f
                    setPadding(0, 4, 0, 0)
                })
            })
        }
    }

    override fun onDestroy() {
        // الشبكة: بنشيل الـcallback قبل أي حاجة.
        netCallback?.let { cb ->
            (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                ?.unregisterNetworkCallback(cb)
        }
        netCallback = null
        if (isFinishing) {
            mesh?.stop()
            mesh = null
        }
        super.onDestroy()
    }
    private fun pushPending() {
        if (tokens.get() == null) return
        Thread {
            try {
                sync.pushOnce()
            } catch (e: Exception) {
                // الفشل مش بيضيّع حاجة: الرسايل في الـoutbox وبتترفع بعدين.
            }
        }.start()
    }

    /** أول ما الشبكة ترجع، بنرفع اللي في الـoutbox مرة واحدة. */
    private fun watchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        if (netCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = pushPending()
        }
        netCallback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (e: Exception) {
            netCallback = null
        }
    }

    /**
     * من الـWebView: الصفحة بتطلب توكن الجهاز من جوه الجلسة
     * (`POST /api/auth/device-token`) وبتسلّمه هنا. مفيش توكن بيتطبع.
     */
    fun acceptDeviceToken(token: String) {
        tokens.set(token)
        pushPending()
    }
}
