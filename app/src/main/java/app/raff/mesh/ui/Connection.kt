package app.raff.mesh.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.raff.mesh.Bluetooth
import app.raff.mesh.Internet
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import app.raff.mesh.Ways
import app.raff.mesh.arabicDigits
import app.raff.radio.RadioPeer
import com.composables.icons.lucide.Bluetooth as BluetoothIcon
import com.composables.icons.lucide.CloudOff
import com.composables.icons.lucide.Globe
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Wifi
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun Connection(mesh: RaffMesh, signIn: () -> Unit) {
    val context = LocalContext.current
    val peers by mesh.peers.collectAsStateWithLifecycle()
    val known by mesh.ways.collectAsStateWithLifecycle(null)
    val account by mesh.account.current.collectAsStateWithLifecycle()
    val underway by remember { mesh.dao.underway() }.collectAsStateWithLifecycle(0)
    val unsaved by remember { mesh.dao.unsaved() }.collectAsStateWithLifecycle(0)
    val carried by remember { mesh.dao.carriedForOthers(mesh.me) }.collectAsStateWithLifecycle(0)
    val turnOn = rememberTurnOnBluetooth()
    val allow = rememberAskPermissions()
    val ways = known

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = BarSpace)) {
        if (ways == null) {
            item { ScreenTitle(stringResource(R.string.connection), "") }
            item { LoadingRows(3) }
            return@LazyColumn
        }
        val using = using(peers, ways)
        item {
            val (title, text) = when {
                using.isNotEmpty() -> R.string.connected to null
                ways.bluetooth == Bluetooth.ON || ways.wifi -> R.string.searching to R.string.nobody_near_text
                else -> R.string.not_connected to R.string.not_connected_text
            }
            ScreenTitle(stringResource(title), if (text != null) stringResource(text) else {
                val and = R.string.and
                val names = using.map { stringResource(it) }
                stringResource(R.string.connected_over, names.drop(1).fold(names.first()) { all, one -> context.getString(and, all, one) })
            })
        }
        item {
            when {
                peers.isNotEmpty() -> Map(peers)
                ways.bluetooth == Bluetooth.ON -> Box(Modifier.fillMaxWidth(), Alignment.Center) {
                    Searching()
                    Badge(stringResource(R.string.you), 76.dp, CircleShape, Wine, Color.White)
                }
                using.isEmpty() -> Box(Modifier.fillMaxWidth(), Alignment.Center) { Art(Lucide.CloudOff) }
            }
        }
        item { Section(stringResource(R.string.ways_out)) }
        item {
            val ok = ways.bluetooth == Bluetooth.ON
            WayRow(0, Lucide.BluetoothIcon, R.string.bluetooth, ok, when (ways.bluetooth) {
                Bluetooth.ON -> R.string.bluetooth_on
                Bluetooth.OFF -> R.string.bluetooth_off
                Bluetooth.NOT_ALLOWED -> R.string.bluetooth_denied
                Bluetooth.MISSING -> R.string.bluetooth_missing
            }, when (ways.bluetooth) {
                Bluetooth.OFF -> R.string.turn_on to turnOn
                Bluetooth.NOT_ALLOWED -> R.string.allow to allow
                else -> null
            })
        }
        item {
            WayRow(1, Lucide.Wifi, R.string.wifi, ways.wifi, when {
                peers.any { it.wifi } -> R.string.wifi_linked
                ways.wifi -> R.string.wifi_ready
                else -> R.string.wifi_off
            }, if (ways.wifi) null else R.string.turn_on to { context.openWifiSettings() })
        }
        item {
            WayRow(2, Lucide.Globe, R.string.internet, ways.internet == Internet.ON, when (ways.internet) {
                Internet.ON -> R.string.internet_on
                Internet.OFF -> R.string.internet_off
                Internet.SIGNED_OUT -> if (account == null) R.string.internet_signed_out else R.string.internet_expired
                Internet.CHECKING -> R.string.internet_checking
                Internet.UNREACHABLE -> R.string.internet_unreachable
            }, if (ways.internet == Internet.SIGNED_OUT) R.string.sign_in to signIn else null)
        }
        item {
            Row(Modifier.padding(horizontal = 12.dp).padding(top = 16.dp), Arrangement.spacedBy(3.dp)) {
                Tile(underway, R.string.not_arrived, RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp, topEnd = 6.dp, bottomEnd = 6.dp), Modifier.weight(1f))
                Tile(carried, R.string.carried_for_others, RoundedCornerShape(6.dp), Modifier.weight(1f))
                Tile(unsaved, R.string.not_saved, RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp, topStart = 6.dp, bottomStart = 6.dp), Modifier.weight(1f))
            }
        }
        account?.takeIf { it.session != null }?.let {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(stringResource(R.string.signed_in_as, it.name), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Mute)
                    BigButton(stringResource(R.string.sign_out), quiet = true, onClick = mesh::signOut)
                }
            }
        }
    }
}

/** The ways that reach someone right now, not merely those switched on. */
private fun using(peers: List<RadioPeer>, ways: Ways): List<Int> = buildList {
    if (peers.any { it.wifi }) add(R.string.wifi)
    if (peers.isNotEmpty() && ways.bluetooth == Bluetooth.ON) add(R.string.bluetooth)
    if (ways.internet == Internet.ON) add(R.string.internet)
}

@Composable
private fun WayRow(index: Int, icon: ImageVector, name: Int, on: Boolean, state: Int, action: Pair<Int, () -> Unit>?) = GroupRow(
    index, 3,
    {
        Box(Modifier.size(48.dp).background(if (on) Wine else Low, CircleShape), Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (on) Color.White else Mute)
        }
    },
    stringResource(name), stringResource(state), textColor = if (on) Ok else Mute,
    trailing = action?.let { (text, act) -> { BigButton(stringResource(text), quiet = true, onClick = act) } },
)

@Composable
private fun Tile(number: Int, text: Int, shape: RoundedCornerShape, modifier: Modifier) = Column(
    modifier.background(Color.White, shape).padding(horizontal = 14.dp, vertical = 14.dp),
) {
    Text("$number".arabicDigits(), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = Mute, minLines = 2)
}

/** You in the middle. Solid lines reach a phone directly; the dotted ring is reached through someone else's. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Map(peers: List<RadioPeer>) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    val direct = peers.filter { it.direct }.sortedBy { it.key }.take(6)
    val through = peers.filter { !it.direct }.sortedBy { it.key }.take(6)
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (through.isEmpty()) 290.dp else 360.dp), Alignment.Center) {
        val inner = 104.dp
        val outer = 150.dp
        fun place(i: Int, count: Int, turn: Double) = (turn + 2 * PI * i / count).let { cos(it).toFloat() to sin(it).toFloat() }
        val near = direct.indices.map { place(it, direct.size, -PI / 2 + if (direct.size == 2) PI / 2 else PI / direct.size) }
        val far = through.indices.map { place(it, through.size, -PI / 2) }
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Rose.copy(alpha = 0.45f), (if (through.isEmpty()) 136.dp else outer).toPx())
            drawCircle(DeepRose.copy(alpha = 0.45f), 82.dp.toPx())
            near.forEachIndexed { i, (x, y) ->
                drawLine(Wine, center, center + Offset(x, y) * inner.toPx(), (if (direct[i].wifi) 7.dp else 3.dp).toPx(), StrokeCap.Round)
            }
            if (through.isNotEmpty()) drawCircle(
                Color(0xFFC99A8F), outer.toPx(),
                style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 9.dp.toPx()))),
            )
        }
        Badge(stringResource(R.string.you), 88.dp, MaterialShapes.Cookie12Sided.toShape(), Wine, Color.White)
        near.forEachIndexed { i, (x, y) -> Person(direct[i], Modifier.offset(inner * x, inner * y + 14.dp), if (direct[i].wifi) R.string.wifi else R.string.bluetooth) }
        far.forEachIndexed { i, (x, y) -> Person(through[i], Modifier.offset(outer * x, outer * y + 10.dp), null) }
    }
    if (through.isNotEmpty()) Text(stringResource(R.string.map_note), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = Mute, textAlign = TextAlign.Center)
}

@Composable
private fun Person(peer: RadioPeer, modifier: Modifier, way: Int?) = Column(modifier.width(84.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val name = peer.name.ifBlank { stringResource(R.string.unknown_reader, RaffMesh.code(peer.key)) }
    Avatar(name, peer.key, if (way == null) 46.dp else 60.dp)
    Text(name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (way != null) Text(stringResource(way), style = MaterialTheme.typography.labelSmall, color = Mute)
}
