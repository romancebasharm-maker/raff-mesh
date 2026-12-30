package app.raff.mesh.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import app.raff.mesh.ChatMessage
import app.raff.mesh.Contact
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import app.raff.mesh.Way
import app.raff.mesh.Ways
import com.composables.icons.lucide.ArrowRight
import com.composables.icons.lucide.CheckCheck
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Clock
import com.composables.icons.lucide.Cloud
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageCircle
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.abs

@Composable
fun Chat(mesh: RaffMesh, peer: String, back: () -> Unit) {
    val contacts by remember { mesh.dao.contacts() }.collectAsStateWithLifecycle(emptyList())
    val peers by mesh.peers.collectAsStateWithLifecycle()
    val ways by mesh.ways.collectAsStateWithLifecycle(Ways())
    val contact = contacts.find { it.key == peer }
    val messages = remember(peer) { Pager(PagingConfig(40)) { mesh.dao.messages(peer) }.flow }.collectAsLazyPagingItems()
    val list = rememberLazyListState()
    val backdrop = rememberLayerBackdrop()
    val newest = if (messages.itemCount > 0) messages.peek(0)?.row else null

    LifecycleResumeEffect(peer) {
        mesh.openChat = peer
        mesh.markRead(peer)
        onPauseOrDispose { mesh.openChat = null }
    }
    LaunchedEffect(newest) { if (newest != null) list.animateScrollToItem(0) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().layerBackdrop(backdrop).background(Paper).navigationBarsPadding().imePadding(),
            list, PaddingValues(14.dp, 140.dp, 14.dp, 104.dp), reverseLayout = true,
        ) {
            items(messages.itemCount, messages.itemKey { it.row }) { i ->
                val m = messages[i] ?: return@items
                val older = if (i + 1 < messages.itemCount) messages.peek(i + 1) else null
                val newer = if (i > 0) messages.peek(i - 1) else null
                Bubble(m, joinsOlder = older != null && older.follows(m), joinsNewer = newer != null && newer.follows(m), newDay = older == null || !sameDay(older.sentAt, m.sentAt))
            }
        }
        Box(Modifier.fillMaxSize().imePadding().padding(top = 60.dp, bottom = 80.dp), Alignment.Center) {
            when (messages.loadState.refresh) {
                is LoadState.Loading -> if (messages.itemCount == 0) LoadingRows(3)
                is LoadState.Error -> Notice(stringResource(R.string.chat_error), stringResource(R.string.chats_error_text), { Art(Lucide.CircleAlert) }) {
                    BigButton(stringResource(R.string.retry), onClick = messages::retry)
                }
                is LoadState.NotLoading -> if (messages.itemCount == 0) Notice(stringResource(R.string.chat_empty), stringResource(R.string.chat_empty_text), { Art(Lucide.MessageCircle) })
            }
        }
        Column(Modifier.statusBarsPadding().padding(12.dp), Arrangement.spacedBy(8.dp)) {
            Header(contact, contact?.let { mesh.wayTo(it, peers, ways) }, backdrop, back)
            if (contact != null && contact.account > 0 && !contact.confirmed && !contact.onlyOnline) Claim(contact, backdrop) { mesh.confirmAccount(peer) }
        }
        Composer(peer, backdrop, Modifier.align(Alignment.BottomCenter)) { mesh.send(peer, it) }
    }
}

private fun sameDay(a: Long, b: Long) = clockDay(a) == clockDay(b)
private fun clockDay(at: Long) = (at + java.util.TimeZone.getDefault().getOffset(at)) / DateUtils.DAY_IN_MILLIS

/** Written by the same person within five minutes, so the two are drawn as one group. */
private fun ChatMessage.follows(other: ChatMessage) =
    mine == other.mine && state() == other.state() && sameDay(sentAt, other.sentAt) && abs(sentAt - other.sentAt) < 5 * DateUtils.MINUTE_IN_MILLIS

private fun ChatMessage.state(): Int = when {
    !mine -> 0
    delivered -> R.string.arrived
    synced == ChatMessage.SAVED -> R.string.saved_online
    synced == ChatMessage.REFUSED -> R.string.refused_online
    else -> R.string.underway
}

@Composable
private fun Header(contact: Contact?, way: Way?, backdrop: Backdrop, back: () -> Unit) = Row(
    Modifier.fillMaxWidth().glass(backdrop, 32.dp).padding(8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    IconButton(back, Modifier.size(48.dp)) { Icon(Lucide.ArrowRight, stringResource(R.string.back)) }
    if (contact == null) return@Row
    Avatar(contact.name, contact.key, 46.dp)
    Column(Modifier.weight(1f)) {
        Text(contact.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val state = stringResource(
            when (way) {
                Way.WIFI -> R.string.over_wifi
                Way.BLUETOOTH -> R.string.over_bluetooth
                Way.INTERNET -> R.string.over_internet
                null -> if (contact.onlyOnline) R.string.online_later else R.string.over_others
            }
        )
        val hall = if (way != Way.INTERNET && contact.hall.isNotEmpty()) "، ${contact.hall}" else ""
        Text(state + hall, style = MaterialTheme.typography.bodySmall, color = if (way == null) Mute else Ok, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Claim(contact: Contact, backdrop: Backdrop, confirm: () -> Unit) = Row(
    Modifier.fillMaxWidth().glass(backdrop, 26.dp).padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.claims_account, contact.accountName), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.claims_account_text), style = MaterialTheme.typography.bodySmall, color = Mute)
    }
    BigButton(stringResource(R.string.confirm), quiet = true, onClick = confirm)
}

@Composable
private fun Bubble(m: ChatMessage, joinsOlder: Boolean, joinsNewer: Boolean, newDay: Boolean) = Column(
    Modifier.fillMaxWidth().padding(top = if (joinsOlder && !newDay) 3.dp else 14.dp),
    horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start,
) {
    if (newDay) Text(
        if (DateUtils.isToday(m.sentAt)) stringResource(R.string.today) else shortTime(LocalContext.current, m.sentAt).takeIf { !DateUtils.isToday(m.sentAt) }.orEmpty(),
        Modifier.align(Alignment.CenterHorizontally).padding(bottom = 14.dp).background(Low, CircleShape).padding(horizontal = 14.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium, color = Mute,
    )
    val round = 22.dp
    val meet = 6.dp
    val (top, bottom) = (if (joinsOlder) meet else round) to (if (joinsNewer) meet else round)
    Text(
        m.text,
        Modifier.widthIn(max = 300.dp).background(
            if (m.mine) Wine else Color.White,
            if (m.mine) RoundedCornerShape(topStart = round, topEnd = top, bottomEnd = bottom, bottomStart = round)
            else RoundedCornerShape(topStart = top, topEnd = round, bottomEnd = round, bottomStart = bottom),
        ).padding(horizontal = 16.dp, vertical = 10.dp),
        color = if (m.mine) Color.White else Ink, style = MaterialTheme.typography.bodyLarge,
    )
    if (!joinsNewer) Row(Modifier.padding(horizontal = 6.dp, vertical = 5.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        Text(clock(m.sentAt), style = MaterialTheme.typography.bodySmall, color = Mute)
        val state = m.state()
        if (state != 0) {
            val (icon, color) = when (state) {
                R.string.arrived -> Lucide.CheckCheck to Ok
                R.string.saved_online -> Lucide.Cloud to Mute
                R.string.refused_online -> Lucide.CircleAlert to MaterialTheme.colorScheme.error
                else -> Lucide.Clock to Wine
            }
            Icon(icon, null, Modifier.size(16.dp), tint = color)
            Text(stringResource(state), style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

@Composable
private fun Composer(peer: String, backdrop: Backdrop, modifier: Modifier, send: (String) -> Unit) {
    var draft by rememberSaveable(peer) { mutableStateOf("") }
    Row(
        modifier.navigationBarsPadding().imePadding().padding(12.dp).fillMaxWidth().glass(backdrop, 28.dp).padding(8.dp),
        Arrangement.spacedBy(8.dp), Alignment.Bottom,
    ) {
        BasicTextField(
            draft, { draft = it.take(RaffMesh.MAX_TEXT) }, Modifier.weight(1f).heightIn(min = 48.dp).padding(horizontal = 12.dp),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink), maxLines = 5, cursorBrush = SolidColor(Wine),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (draft.isEmpty()) Text(stringResource(R.string.write_message), style = MaterialTheme.typography.bodyLarge, color = Mute)
                    field()
                }
            },
        )
        BigButton(stringResource(R.string.send), enabled = draft.isNotBlank()) { send(draft); draft = "" }
    }
}
