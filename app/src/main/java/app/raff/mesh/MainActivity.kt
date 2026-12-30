package app.raff.mesh

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.raff.radio.RadioPeer
import app.raff.site.Login
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private val Wine = Color(0xFF7A1F2B)
private val Rose = Color(0xFFD97B8C)
private val Paper = Color(0xFFF6F0E3)
private val Ink = Color(0xFF463D35)
private val Night = Color(0xFF171313)
private val Reachable = Color(0xFF2E8B57)

class MainActivity : ComponentActivity() {
    private var chat by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        chat = savedInstanceState?.getString(EXTRA_PEER) ?: intent.getStringExtra(EXTRA_PEER)
        val mesh = RaffMesh.get(this)
        setContent {
            val colors = if (isSystemInDarkTheme()) {
                darkColorScheme(
                    primary = Rose, onPrimary = Night, background = Night, onBackground = Paper,
                    surface = Night, onSurface = Paper, surfaceVariant = Color(0xFF2A2222), onSurfaceVariant = Paper,
                )
            } else {
                lightColorScheme(
                    primary = Wine, onPrimary = Color.White, background = Paper, onBackground = Ink,
                    surface = Paper, onSurface = Ink, surfaceVariant = Color(0xFFEBE1CC), onSurfaceVariant = Ink,
                )
            }
            MaterialTheme(colorScheme = colors) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.systemBarsPadding().imePadding()) {
                            val open = chat
                            var signingIn by rememberSaveable { mutableStateOf(false) }
                            when {
                                open != null -> Chat(mesh, open) { chat = null }
                                signingIn -> SignIn(mesh) { signingIn = false }
                                else -> Home(mesh, { chat = it }) { signingIn = true }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_PEER)?.let { chat = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_PEER, chat)
    }

    companion object {
        const val EXTRA_PEER = "peer"
    }
}

@Composable
private fun Home(mesh: RaffMesh, openChat: (String) -> Unit, signIn: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(mesh.name) }
    var granted by remember { mutableStateOf(Permissions.radioGranted(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = Permissions.radioGranted(context)
    }
    LifecycleResumeEffect(Unit) {
        granted = Permissions.radioGranted(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(name, granted) {
        if (name.isNotEmpty() && granted) MeshService.start(context)
    }

    if (name.isEmpty()) {
        Welcome { mesh.name = it; name = mesh.name }
        return
    }

    val contacts by mesh.dao.contacts().collectAsState(emptyList())
    val messages by mesh.dao.messages().collectAsState(emptyList())
    val peers by mesh.peers.collectAsState()
    val hall by mesh.hall.collectAsState()
    val friendKeys = contacts.map { it.key }.toSet()
    val strangers = peers.filter { it.key !in friendKeys }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
        item {
            Text("رف", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(
                when {
                    !granted -> "محتاجين إذن البلوتوث عشان نبدأ"
                    peers.isEmpty() -> "بندوّر على ناس قريبة منك"
                    else -> "${peers.size} قريبين منك دلوقتي"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
        }
        if (!granted) item {
            Text("رف بيستخدم البلوتوث عشان الرسايل تعدّي من موبايل لموبايل. أندرويد 11 وأقدم بيطلب إذن الموقع عشان كده، ورف ما بيقراش مكانك.")
            Spacer(Modifier.height(8.dp))
            Button(onClick = { ask.launch(Permissions.all) }) { Text("اسمح بالاتصال") }
            TextButton(onClick = {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                )
            }) { Text("افتح إعدادات التطبيق") }
            Spacer(Modifier.height(16.dp))
        }
        item {
            Title("أنا في")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HALLS.forEach { FilterChip(selected = hall == it, onClick = { mesh.shareHall(it) }, label = { Text(it) }) }
            }
            Text("بيوصل لأصحابك بس", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            Title("أصحابك")
            if (contacts.isEmpty()) Text("ضيف حد من القريبين منك تحت، وابعتله حتى بعد ما يبعد.")
        }
        items(contacts.sortedByDescending { c -> messages.lastOrNull { it.peer == c.key }?.row ?: 0 }, key = { it.key }) { c ->
            val last = messages.lastOrNull { it.peer == c.key }
            val unread = messages.count { it.peer == c.key && !it.read }
            Line(
                name = c.name,
                near = peers.any { it.key == c.key },
                detail = last?.text ?: c.hall.ifEmpty { "مفيش رسايل لسه" },
                aside = c.hall,
                badge = unread,
            ) { openChat(c.key) }
        }
        item {
            Spacer(Modifier.height(20.dp))
            Title("قريبين منك")
            if (strangers.isEmpty()) Text("هيظهروا هنا أول ما حد فاتح رف يقرّب منك.")
        }
        items(strangers, key = { "near-" + it.key }) { p: RadioPeer ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name.ifBlank { "قارئ" }, fontWeight = FontWeight.Medium)
                    Text("كود ${p.key.take(4)}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { mesh.addFriend(p) }) { Text("ضيف صاحب") }
            }
        }
        item {
            Spacer(Modifier.height(20.dp))
            AccountLine(mesh, messages.count { it.mine && it.synced == ChatMessage.WAITING }, signIn)
        }
    }
}

private val HALLS = listOf("صالة 1", "صالة 2", "صالة 3", "صالة 4", "صالة 5", "برّه الصالات")

@Composable
private fun Welcome(done: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var text by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("رسايل رف من غير نت", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Text("رسالتك بتعدّي من موبايل لموبايل لحد ما توصل لصاحبك.")
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(text, { text = it.take(15) }, Modifier.fillMaxWidth(), label = { Text("اسمك اللي هيظهر للناس") }, singleLine = true)
        Spacer(Modifier.height(12.dp))
        Button(onClick = { keyboard?.hide(); done(text) }, enabled = text.isNotBlank()) { Text("ابدأ") }
    }
}

@Composable
private fun AccountLine(mesh: RaffMesh, waiting: Int, signIn: () -> Unit) {
    val account by mesh.account.current.collectAsState()
    val linked = account
    Title("حسابك على رف")
    Text(
        when {
            linked == null -> "سجّل دخول، ورسايلك هتتحفظ في حسابك أول ما النت يرجع."
            linked.session == null -> "دخولك بحساب ${linked.name} انتهى. سجّل تاني عشان باقي رسايلك تتحفظ."
            waiting > 0 -> "داخل بحساب ${linked.name}. رسايل لسه ما اتحفظتش على رف: $waiting"
            else -> "داخل بحساب ${linked.name}"
        }
    )
    if (linked?.session == null) TextButton(onClick = signIn) { Text("سجّل دخول") }
    else TextButton(onClick = mesh::signOut) { Text("اخرج من الحساب") }
}

@Composable
private fun SignIn(mesh: RaffMesh, close: () -> Unit) {
    BackHandler(onBack = close)
    val scope = rememberCoroutineScope()
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        TextButton(onClick = close) { Text("رجوع") }
        Text("ادخل بحساب رف", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Text("رسايلك هتتحفظ في محادثاتك على الموقع أول ما النت يرجع. أصحابك اللي بتكلمهم هيشوفوا اسم حسابك.")
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            email, { email = it }, Modifier.fillMaxWidth(), label = { Text("البريد الإلكتروني") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        )
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(), label = { Text("كلمة المرور") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        if (needsCode) OutlinedTextField(
            code, { code = it }, Modifier.fillMaxWidth(), label = { Text("كود التحقق بخطوتين") }, singleLine = true,
        )
        if (problem.isNotEmpty()) Text(problem, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = !busy && email.isNotBlank() && password.isNotEmpty() && (!needsCode || code.isNotBlank()),
            onClick = {
                busy = true
                problem = ""
                scope.launch {
                    when (val answer = mesh.signIn(email, password, code.trim().ifEmpty { null })) {
                        is Login.Done -> close()
                        Login.NeedsCode -> needsCode = true
                        is Login.Refused -> problem = answer.reason.ifEmpty { "راجع البريد وكلمة المرور" }
                        Login.Unreachable -> problem = "مش قادرين نوصل لموقع رف. اتأكد من النت وجرّب تاني."
                    }
                    busy = false
                }
            },
        ) { Text(if (busy) "ثانية واحدة" else "ادخل") }
        Spacer(Modifier.height(12.dp))
        Text("لو بتدخل رف بجوجل أو فيسبوك، اعمل كلمة مرور الأول من «نسيت كلمة المرور» على الموقع.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Line(name: String, near: Boolean, detail: String, aside: String, badge: Int, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(10.dp).background(if (near) Reachable else MaterialTheme.colorScheme.surfaceVariant, CircleShape))
            Column(Modifier.weight(1f)) {
                Text(if (near) "$name · قريب" else name, fontWeight = FontWeight.Medium)
                Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            if (badge > 0) Text(
                "$badge", color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
            ) else if (aside.isNotEmpty()) Text(aside, style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

@Composable
private fun Chat(mesh: RaffMesh, peer: String, close: () -> Unit) {
    BackHandler(onBack = close)
    val contacts by mesh.dao.contacts().collectAsState(emptyList())
    val all by mesh.dao.messages().collectAsState(emptyList())
    val peers by mesh.peers.collectAsState()
    val contact = contacts.find { it.key == peer }
    val messages = all.filter { it.peer == peer }
    val list = rememberLazyListState()
    var draft by rememberSaveable(peer) { mutableStateOf("") }
    val time = remember { SimpleDateFormat("h:mm a", Locale("ar", "EG")) }

    LifecycleResumeEffect(peer) {
        mesh.openChat = peer
        onPauseOrDispose { mesh.openChat = null }
    }
    LaunchedEffect(messages.size) {
        mesh.markRead(peer)
        if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = close) { Text("رجوع") }
            Column(Modifier.weight(1f)) {
                Text(contact?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                val near = if (peers.any { it.key == peer }) "قريب منك" else "مش قريب، رسايلك هتوصله مع اللي بيعدّوا"
                Text(listOfNotNull(contact?.hall?.ifEmpty { null }, near).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (contact != null && contact.account > 0) Text("بيقول إن حسابه على رف: ${contact.accountName}", style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(messages, key = { it.row }) { m ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.Start else Alignment.End) {
                    Text(
                        m.text,
                        color = if (m.mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(max = 300.dp)
                            .background(if (m.mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                    val state = if (!m.mine) "" else if (m.delivered) " · وصلت" else " · في الطريق"
                    val saved = when (m.synced) {
                        ChatMessage.SAVED -> " · محفوظة على رف"
                        ChatMessage.REFUSED -> " · رف ما قبلش يحفظها"
                        else -> ""
                    }
                    Text(time.format(Date(m.sentAt)) + state + saved, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(draft, { draft = it.take(RaffMesh.MAX_TEXT) }, Modifier.weight(1f), placeholder = { Text("اكتب رسالة") }, maxLines = 4)
            Button(onClick = { mesh.send(peer, draft); draft = "" }, enabled = draft.isNotBlank()) { Text("ابعت") }
        }
    }
}
