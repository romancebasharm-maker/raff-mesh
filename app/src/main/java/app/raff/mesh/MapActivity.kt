package app.raff.mesh

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import org.json.JSONObject

/**
 * خريطة المعرض جوّه الـAPK — أوفلاين ١٠٠٪.
 *
 * بتتحمّل من assets عن طريق WebViewAssetLoader (مش file://): الخريطة بتعمل
 * fetch لملفات JSON جوه نفسها، والـfetch من file:// ممنوع، لكن من
 * https://appassets.androidplatform.net شغال عادي ومفيش أي طلب شبكة.
 *
 * الجسر: كائن RAFFMesh.send(text) من الجافاسكريبت للكوتلن، و
 * window.onMeshMessage(json) من الكوتلن للجافاسكريبت.
 */
class MapActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val loader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/fair-map/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false

        web.addJavascriptInterface(Bridge(), "RAFFMesh")
        web.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest) =
                loader.shouldInterceptRequest(request.url)
        }

        val start = "https://appassets.androidplatform.net/fair-map/index.html"
        if (assets.list("fair-map")?.isNotEmpty() == true) {
            web.loadUrl(start)
        } else {
            web.loadDataWithBaseURL(
                null,
                "<html dir=rtl><body style='font-family:sans-serif;padding:24px;line-height:1.8'>" +
                    "<h3>الخريطة مش متضمنة في البناء ده</h3>" +
                    "<p>البناء الحالي فيه الشبكة بس. أضف <code>assets-src/fair-map.zip</code> " +
                    "والبناء الجاي هيكون فيه الخريطة.</p></body></html>",
                "text/html",
                "UTF-8",
                null,
            )
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun send(text: String) {
            MeshHolder.publish(text)
        }

        @JavascriptInterface
        fun ready(): Boolean = true
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

/** جسر بسيط بين الخريطة والـMesh: الخريطة تبعت نص، والنص يتحوّل بوست. */
object MeshHolder {
    @Volatile
    private var sender: ((String) -> Unit)? = null

    fun attach(fn: (String) -> Unit) {
        sender = fn
    }

    fun detach() {
        sender = null
    }

    fun publish(text: String) {
        val body = JSONObject.quote(text)
        sender?.invoke(text)
        lastMessage = body
    }

    @Volatile
    var lastMessage: String = ""
}
