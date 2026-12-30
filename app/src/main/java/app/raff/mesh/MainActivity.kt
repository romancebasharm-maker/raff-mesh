package app.raff.mesh

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.raff.mesh.ui.RaffApp
import app.raff.mesh.ui.RaffTheme
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

/** The app speaks Arabic whatever the phone's language is: its words, its direction and its digits. */
fun Context.inArabic(): Context =
    createConfigurationContext(Configuration(resources.configuration).apply { setLocale(ARABIC); setLayoutDirection(ARABIC) })

val ARABIC: Locale = Locale.forLanguageTag("ar-EG-u-nu-arab")

class MainActivity : ComponentActivity() {
    /** A conversation to open, from a notification. */
    private val wanted = MutableStateFlow<String?>(null)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(base.inArabic())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        if (savedInstanceState == null) wanted.value = intent.getStringExtra(EXTRA_PEER)
        setContent { RaffTheme { RaffApp(RaffMesh.get(this), wanted) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_PEER)?.let { wanted.value = it }
    }

    companion object {
        const val EXTRA_PEER = "peer"
    }
}
