package app.raff.mesh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.raff.mesh.MeshService
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageCircle
import com.composables.icons.lucide.Radar
import com.composables.icons.lucide.Users
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable

@Serializable data object HomeScreen : NavKey
@Serializable data object SignInScreen : NavKey
@Serializable data class ChatScreen(val peer: String) : NavKey

enum class Tab { CHATS, FRIENDS, CONNECTION }

@Composable
fun RaffApp(mesh: RaffMesh, wanted: MutableStateFlow<String?>) {
    val context = LocalContext.current
    var named by remember { mutableStateOf(mesh.name.isNotEmpty()) }
    LifecycleResumeEffect(Unit) {
        mesh.onScreen = true
        onPauseOrDispose { mesh.onScreen = false }
    }
    Surface(Modifier.fillMaxSize(), color = Paper) {
        if (!named) {
            Welcome { mesh.name = it; named = mesh.name.isNotEmpty() }
            return@Surface
        }
        LifecycleResumeEffect(Unit) {
            MeshService.start(context.applicationContext)
            onPauseOrDispose { }
        }
        val stack = rememberNavBackStack(HomeScreen)
        val peer by wanted.collectAsStateWithLifecycle()
        LaunchedEffect(peer) {
            peer?.let {
                while (stack.size > 1) stack.removeAt(stack.lastIndex)
                stack.add(ChatScreen(it))
                wanted.value = null
            }
        }
        val back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
        NavDisplay(
            stack,
            onBack = { back() },
            entryProvider = entryProvider {
                entry<HomeScreen> { Home(mesh, { stack.add(ChatScreen(it)) }, { stack.add(SignInScreen) }) }
                entry<ChatScreen> { Chat(mesh, it.peer) { back() } }
                entry<SignInScreen> { SignIn(mesh) { back() } }
            },
        )
    }
}

@Composable
private fun Home(mesh: RaffMesh, openChat: (String) -> Unit, signIn: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.CHATS) }
    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(Paper)) {
            when (tab) {
                Tab.CHATS -> Chats(mesh, openChat) { tab = Tab.FRIENDS }
                Tab.FRIENDS -> Friends(mesh, openChat)
                Tab.CONNECTION -> Connection(mesh, signIn)
            }
        }
        BottomBar(tab, backdrop, Modifier.align(Alignment.BottomCenter)) { tab = it }
    }
}

@Composable
private fun BottomBar(selected: Tab, backdrop: Backdrop, modifier: Modifier, select: (Tab) -> Unit) = Row(
    modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp).fillMaxWidth().glass(backdrop, 34.dp).padding(6.dp),
    Arrangement.spacedBy(4.dp),
) {
    for (tab in Tab.entries) {
        val on = tab == selected
        val (icon, text) = when (tab) {
            Tab.CHATS -> Lucide.MessageCircle to R.string.chats
            Tab.FRIENDS -> Lucide.Users to R.string.friends
            Tab.CONNECTION -> Lucide.Radar to R.string.connection
        }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(28.dp)).background(if (on) Wine else Color.Transparent)
                .selectable(on, role = Role.Tab) { select(tab) }.heightIn(min = 56.dp).padding(vertical = 7.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (on) Color.White else Ink)
            Text(stringResource(text), color = if (on) Color.White else Ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}
