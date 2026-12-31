package app.raff.mesh

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** محادثة واحدة. الإرسال بيحط الرسالة محليًا وبيبثها على الشبكة. */
class ThreadActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_ACCOUNT = "peer_account"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_MY_ID = "my_id"
        const val EXTRA_MY_CODE = "my_code"
    }

    private lateinit var db: Store
    private lateinit var peerId: String
    private lateinit var peerName: String
    private lateinit var myId: String
    private lateinit var myCode: String
    /** رقم حساب رفّ للطرف التاني، لو معروف. من غيره الرسالة تفضل في الـoutbox. */
    private var peerAccount: Long? = null
    private lateinit var list: LinearLayout
    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = MainActivity.store ?: Store(this)
        peerId = intent.getStringExtra(EXTRA_PEER_ID) ?: ""
        peerAccount = intent.getLongExtra(EXTRA_PEER_ACCOUNT, 0L).takeIf { it > 0 }
        peerName = intent.getStringExtra(EXTRA_PEER_NAME) ?: peerId
        myId = intent.getStringExtra(EXTRA_MY_ID) ?: ""
        myCode = intent.getStringExtra(EXTRA_MY_CODE) ?: ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 40, 24, 18)
        }
        root.addView(TextView(this).apply { text = peerName; textSize = 19f; setPadding(0, 0, 0, 12) })

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        input = EditText(this).apply { hint = "اكتب رسالة…" }
        val send = Button(this).apply {
            text = "ابعت"
            setOnClickListener {
                val body = input.text.toString().trim()
                if (body.isNotEmpty()) {
                    send(body)
                    input.setText("")
                }
            }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(send)
        root.addView(row)
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun send(body: String) {
        val env = Envelope(
            id = "m-" + UUID.randomUUID(),
            from = myCode.ifEmpty { myId },
            fromName = myCode.ifEmpty { myId },
            to = peerId,
            toName = peerName,
            body = body,
            ttl = MeshManager.maxTtl,
            toAccount = peerAccount,
        )
        db.insert(env, mine = true)
        MainActivity.mesh?.broadcast(env)
        render()
    }

    private fun render() {
        list.removeAllViews()
        db.markSeen(peerId)
        val time = SimpleDateFormat("HH:mm", Locale("ar", "EG"))
        for (m in db.messages(peerId)) {
            list.addView(TextView(this).apply {
                text = (if (m.mine) "أنا: " else "") + m.body + "  " + time.format(Date(m.createdAt)) +
                    if (m.synced) "" else "  ⏳"
                textSize = 16f
                setPadding(0, 8, 0, 8)
            })
        }
    }
}
