package app.raff.mesh.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.raff.mesh.ARABIC
import app.raff.mesh.ChatRow
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import app.raff.mesh.arabicDigits
import app.raff.radio.RadioPeer
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessagesSquare
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** Something read from the phone's storage. */
sealed interface Loaded<out T> {
    data object Loading : Loaded<Nothing>
    data object Failed : Loaded<Nothing>
    data class Ready<T>(val value: T) : Loaded<T>
}

/** Reads again whenever [attempt] changes. */
@Composable
fun <T> Flow<T>.loaded(attempt: Int = 0): Loaded<T> {
    val state by produceState<Loaded<T>>(Loaded.Loading, attempt) {
        value = Loaded.Loading
        map<T, Loaded<T>> { Loaded.Ready(it) }.catch { emit(Loaded.Failed) }.collect { value = it }
    }
    return state
}

@Composable
fun Chats(mesh: RaffMesh, openChat: (String) -> Unit, findFriends: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val chats = remember(attempt) { mesh.dao.chats() }.loaded(attempt)
    val peers by mesh.peers.collectAsStateWithLifecycle()
    val rows = (chats as? Loaded.Ready)?.value.orEmpty()
    // Once there are chats the strip keeps its place, so that someone arriving never moves a chat from under a finger.
    val strip = chats is Loaded.Ready && (peers.isNotEmpty() || rows.isNotEmpty())
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = BarSpace)) {
        item {
            val unread = rows.sumOf { it.unread }
            ScreenTitle(stringResource(R.string.chats), if (unread == 0) stringResource(R.string.no_new_messages) else pluralStringResource(R.plurals.new_messages, unread, unread))
        }
        if (strip) item { Nearby(mesh, peers, rows, openChat) }
        when {
            chats is Loaded.Loading -> item { LoadingRows() }
            chats is Loaded.Failed -> item {
                Notice(stringResource(R.string.chats_error), stringResource(R.string.chats_error_text), { Art(Lucide.CircleAlert) }) {
                    BigButton(stringResource(R.string.retry)) { attempt++ }
                }
            }
            rows.isEmpty() -> item {
                Notice(stringResource(R.string.chats_empty), stringResource(R.string.chats_empty_text), { Art(Lucide.MessagesSquare) }) {
                    BigButton(stringResource(R.string.find_friends), onClick = findFriends)
                }
            }
            else -> {
                val (unread, rest) = rows.partition { it.unread > 0 }
                group(unread, Rose, openChat)
                if (unread.isNotEmpty() && rest.isNotEmpty()) item { Spacer(Modifier.height(16.dp)) }
                group(rest, Color.White, openChat)
            }
        }
    }
}

private fun LazyListScope.group(rows: List<ChatRow>, color: Color, openChat: (String) -> Unit) =
    itemsIndexed(rows, key = { _, row -> row.contact.key }) { i, row ->
        val context = LocalContext.current
        val last = row.lastText
        GroupRow(
            i, rows.size, { Avatar(row.contact.name, row.contact.key, 52.dp) }, row.contact.name,
            when {
                last == null -> stringResource(R.string.no_messages_yet)
                row.lastMine == true -> stringResource(R.string.you_said, last.lineSequence().first())
                else -> last.lineSequence().first()
            },
            Modifier.animateItem(), textColor = if (row.unread > 0) Ink else Mute, color = color,
            trailing = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.lastAt?.let { Text(shortTime(context, it), style = MaterialTheme.typography.bodySmall, color = if (row.unread > 0) Wine else Mute) }
                    if (row.unread > 0) Box(Modifier.background(Wine, CircleShape).sizeIn(24.dp, 24.dp), Alignment.Center) {
                        Text("${row.unread}".arabicDigits(), Modifier.padding(horizontal = 7.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
        ) { openChat(row.contact.key) }
    }

private val STRIP = 120.dp

/** Who is around, friends first. */
@Composable
private fun Nearby(mesh: RaffMesh, peers: List<RadioPeer>, rows: List<ChatRow>, openChat: (String) -> Unit) {
    val known = rows.associateBy { it.contact.key }
    if (peers.isEmpty()) Row(Modifier.fillMaxWidth().heightIn(min = STRIP).padding(horizontal = 26.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.nobody_near), style = MaterialTheme.typography.bodyMedium, color = Mute)
    } else LazyRow(Modifier.heightIn(min = STRIP), contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(peers.sortedBy { it.key !in known }, key = { it.key }) { peer ->
            val friend = known[peer.key]?.contact
            Column(
                Modifier.width(80.dp).clickable { if (friend != null) openChat(peer.key) else mesh.addFriend(peer) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val name = peer.name.ifBlank { friend?.name ?: stringResource(R.string.unknown_reader, RaffMesh.code(peer.key)) }
                Avatar(name, peer.key, 64.dp)
                Text(name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (friend == null) stringResource(R.string.add) else friend.hall.ifEmpty { stringResource(R.string.near_you) },
                    style = MaterialTheme.typography.labelSmall, color = if (friend == null) Wine else Mute, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

fun clock(at: Long): String = SimpleDateFormat("h:mm a", ARABIC).format(Date(at))

fun shortTime(context: Context, at: Long): String = when {
    DateUtils.isToday(at) -> clock(at)
    DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS) -> context.getString(R.string.yesterday)
    else -> SimpleDateFormat("d MMMM", ARABIC).format(Date(at))
}
