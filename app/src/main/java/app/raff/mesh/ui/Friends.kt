@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.raff.mesh.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.raff.mesh.Bluetooth
import app.raff.mesh.Contact
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import app.raff.mesh.Ways
import app.raff.mesh.arabicDigits
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.composables.icons.lucide.BluetoothOff
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageCircle

@Composable
fun Friends(mesh: RaffMesh, openChat: (String) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val loaded = remember(attempt) { mesh.dao.contacts() }.loaded(attempt)
    val peers by mesh.peers.collectAsStateWithLifecycle()
    val ways by mesh.ways.collectAsStateWithLifecycle(Ways())
    val hall by mesh.hall.collectAsStateWithLifecycle()
    val turnOn = rememberTurnOnBluetooth()
    val contacts = (loaded as? Loaded.Ready)?.value.orEmpty()
    val near = peers.map { it.key }.toSet()
    val friends = contacts.sortedBy { it.key !in near }
    val strangers = peers.filter { p -> contacts.none { it.key == p.key } }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = BarSpace)) {
        item {
            val count = contacts.count { it.key in near }
            ScreenTitle(stringResource(R.string.friends), if (count == 0) stringResource(R.string.no_friends_near) else pluralStringResource(R.plurals.friends_near, count, count))
        }
        if (loaded is Loaded.Loading) {
            item { LoadingRows(4) }
            return@LazyColumn
        }
        if (loaded is Loaded.Failed) {
            item {
                Notice(stringResource(R.string.chats_error), stringResource(R.string.chats_error_text), { Art(Lucide.CircleAlert) }) {
                    BigButton(stringResource(R.string.retry)) { attempt++ }
                }
            }
            return@LazyColumn
        }
        item { Halls(hall, mesh::shareHall) }
        if (friends.isNotEmpty()) item { Section(stringResource(R.string.your_friends)) }
        itemsIndexed(friends, key = { _, c -> c.key }) { i, c ->
            GroupRow(
                i, friends.size, { Avatar(c.name, c.key, 52.dp) }, c.name, whereIs(c, c.key in near), Modifier.animateItem(),
                textColor = if (c.key in near) Ok else Mute,
                trailing = {
                    FilledTonalIconButton({ openChat(c.key) }, Modifier.size(48.dp), colors = IconButtonDefaults.filledTonalIconButtonColors(Rose, Wine)) {
                        Icon(Lucide.MessageCircle, stringResource(R.string.open_chat, c.name), Modifier.size(22.dp))
                    }
                },
            )
        }
        if (strangers.isNotEmpty()) item { Section(stringResource(R.string.people_near)) }
        itemsIndexed(strangers, key = { _, p -> "near-" + p.key }) { i, p ->
            val code = RaffMesh.code(p.key)
            val name = p.name.ifBlank { stringResource(R.string.unknown_reader, code) }
            GroupRow(
                i, strangers.size, { Avatar(name, p.key, 52.dp) }, name, stringResource(R.string.code, code), Modifier.animateItem(),
                trailing = { BigButton(stringResource(R.string.add), quiet = true) { mesh.addFriend(p) } },
            )
        }
        if (ways.bluetooth != Bluetooth.ON) item {
            Notice(stringResource(R.string.friends_error), stringResource(R.string.friends_error_text), { if (friends.isEmpty()) Art(Lucide.BluetoothOff) }) { // below friends, the button would fall under the bar
                if (ways.bluetooth == Bluetooth.OFF) BigButton(stringResource(R.string.turn_on), onClick = turnOn)
                if (ways.bluetooth == Bluetooth.NOT_ALLOWED) BigButton(stringResource(R.string.allow), onClick = rememberAskPermissions())
            }
        } else if (peers.isEmpty()) item {
            Notice(stringResource(R.string.friends_empty), stringResource(R.string.friends_empty_text), { Searching() })
        }
    }
}

@Composable
fun Searching() {
    val rings by rememberLottieComposition(LottieCompositionSpec.RawRes(R.raw.searching))
    LottieAnimation(rings, Modifier.size(180.dp), iterations = LottieConstants.IterateForever)
}

@Composable
private fun whereIs(c: Contact, near: Boolean) = when {
    near && c.hall.isNotEmpty() -> stringResource(R.string.near_in_hall, c.hall)
    near -> stringResource(R.string.near_you)
    c.hall.isNotEmpty() -> stringResource(R.string.last_place, c.hall)
    c.onlyOnline -> stringResource(R.string.on_raff)
    else -> stringResource(R.string.far_now)
}

@Composable
private fun Halls(selected: String, share: (String) -> Unit) = Column {
    Section(stringResource(R.string.i_am_in))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        for (n in 1..HALLS) {
            val number = "$n".arabicDigits()
            val hall = stringResource(R.string.hall, number)
            val on = hall == selected
            ToggleButton(
                on, { share(if (on) "" else hall) }, Modifier.weight(if (on) 2.1f else 1f).height(54.dp),
                shapes = when (n) {
                    1 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    HALLS -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(containerColor = Low, contentColor = Ink, checkedContainerColor = Wine, checkedContentColor = Color.White),
                contentPadding = PaddingValues(0.dp),
            ) { Text(if (on) hall else number, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        }
    }
    Text(stringResource(R.string.hall_seen_by), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = Mute)
}

private const val HALLS = 6
