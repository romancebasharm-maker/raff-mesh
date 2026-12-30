package app.raff.mesh

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
 * الشاشة الرئيسية = فيد رف أوفلاين.
 *
 * اللي المستخدم بيعمله هنا (بوست / إعجاب / تعليق / متابعة) بيتخزن بنفس شكل
 * بيانات الموقع في Store، وبيتبعت على الشبكة كـEnvelope. لما النت يرجع،
 * صفوف الـoutbox هي اللي بتطلع للموقع — مرة واحدة، بمفتاح id.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private var mesh: MeshManager? = null
    private val me: String = "u-" + UUID.randomUUID().toString().take(8)
    private val myName: String = "زائر-" + (100..999).random()

    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var input: EditText

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startMesh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 40, 28, 20)
        }

        status = TextView(this).apply {
            text = "بندوّر على موبايلات حوالينك…"
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }

        val mapButton = Button(this).apply {
            text = "خريطة المعرض"
            setOnClickListener { startActivity(Intent(this@MainActivity, MapActivity::class.java)) }
        }

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }

        input = EditText(this).apply {
            hint = "اكتب بوست…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 1
        }
        val publish = Button(this).apply {
            text = "انشر"
            setOnClickListener { publishPost(input.text.toString()) ; input.setText("") }
        }
        val composer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        composer.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        composer.addView(publish)

        root.addView(status)
        root.addView(mapButton)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(composer)
        setContentView(root)

        MeshHolder.attach { text -> publishPost(text) }
        askForPermissions()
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
            onEnvelope = { env, _ ->
                store.insertEnvelope(env, mine = false)
                runOnUiThread { render() }
            },
        )
        manager.start()
        mesh = manager
        render()
    }

    private fun publishPost(body: String) {
        val text = body.trim()
        if (text.isEmpty()) return
        val env = Envelope(
            id = "p-" + UUID.randomUUID(),
            kind = "post",
            author = me,
            authorName = myName,
            createdAt = System.currentTimeMillis(),
            body = text,
            ttl = MeshManager.MAX_TTL,
        )
        store.insertEnvelope(env, mine = true)
        mesh?.broadcast(env)
        render()
    }

    private fun like(postId: String) {
        val env = Envelope(
            id = "r-$postId-$me",
            kind = "reaction",
            author = me,
            authorName = myName,
            createdAt = System.currentTimeMillis(),
            postId = postId,
            value = "like",
            ttl = MeshManager.MAX_TTL,
        )
        store.insertEnvelope(env, mine = true)
        mesh?.broadcast(env)
        render()
    }

    private fun comment(post: PostRow) {
        val field = EditText(this).apply { hint = "تعليق…" }
        AlertDialog.Builder(this)
            .setTitle("تعليق على «${post.authorName}»")
            .setView(field)
            .setPositiveButton("أضف") { _, _ ->
                val body = field.text.toString().trim()
                if (body.isEmpty()) return@setPositiveButton
                val env = Envelope(
                    id = "c-" + UUID.randomUUID(),
                    kind = "comment",
                    author = me,
                    authorName = myName,
                    createdAt = System.currentTimeMillis(),
                    postId = post.id,
                    body = body,
                    ttl = MeshManager.MAX_TTL,
                )
                store.insertEnvelope(env, mine = true)
                mesh?.broadcast(env)
                render()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun follow(post: PostRow) {
        val env = Envelope(
            id = "f-$me-${post.author}",
            kind = "follow",
            author = post.author,
            authorName = post.authorName,
            createdAt = System.currentTimeMillis(),
            ttl = MeshManager.MAX_TTL,
        )
        store.insertEnvelope(env, mine = true)
        mesh?.broadcast(env)
        status.text = "تتابع ${post.authorName} · متصل: ${mesh?.peerCount() ?: 0}"
    }

    private fun render() {
        list.removeAllViews()
        val posts = store.feed(me)
        status.text = "متصل: ${mesh?.peerCount() ?: 0} · بوستات: ${store.postCount()} · للرفع: ${store.pendingCount()}"
        if (posts.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "مفيش بوستات لسه. اكتب أول بوست، وكل اللي حواليك هيشوفوه من غير نت."
                textSize = 15f
                setPadding(0, 24, 0, 24)
            })
            return
        }
        val time = SimpleDateFormat("HH:mm", Locale("ar", "EG"))
        for (post in posts) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 14, 0, 22)
            }
            card.addView(TextView(this).apply {
                text = "${post.authorName} · ${time.format(Date(post.createdAt))}"
                textSize = 13f
            })
            card.addView(TextView(this).apply {
                text = post.body
                textSize = 17f
                setPadding(0, 6, 0, 10)
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this).apply {
                text = if (post.liked) "♥ ${post.likes}" else "♡ ${post.likes}"
                setOnClickListener { like(post.id) }
            })
            actions.addView(Button(this).apply {
                text = "تعليق ${post.comments}"
                setOnClickListener { comment(post) }
            })
            actions.addView(Button(this).apply {
                text = "متابعة"
                setOnClickListener { follow(post) }
            })
            card.addView(actions)
            list.addView(card)
        }
    }

    override fun onStop() {
        mesh?.stop()
        mesh = null
        super.onStop()
    }
}
