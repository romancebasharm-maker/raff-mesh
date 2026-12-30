@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.raff.mesh.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.raff.mesh.R
import app.raff.mesh.RaffMesh
import app.raff.site.Login
import com.composables.icons.lucide.ArrowRight
import com.composables.icons.lucide.Lucide
import kotlinx.coroutines.launch

@Composable
private fun Page(center: Boolean, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
    if (center) Arrangement.spacedBy(14.dp, androidx.compose.ui.Alignment.CenterVertically) else Arrangement.spacedBy(14.dp), content = content,
)

@Composable
private fun Field(value: String, label: Int, type: KeyboardType = KeyboardType.Text, change: (String) -> Unit) = TextField(
    value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true, shape = RoundedCornerShape(10.dp),
    visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = type),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)

@Composable
fun Welcome(done: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var name by rememberSaveable { mutableStateOf("") }
    val ask = rememberAskPermissions { done(name) }
    Page(center = true) {
        Badge(stringResource(R.string.app_name), 104.dp, MaterialShapes.Cookie9Sided.toShape(), Wine, Color.White)
        Text(stringResource(R.string.welcome), style = MaterialTheme.typography.displaySmall)
        Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyLarge, color = Mute)
        Field(name, R.string.your_name) { name = it.take(15) }
        BigButton(stringResource(R.string.start), Modifier.fillMaxWidth(), enabled = name.isNotBlank()) { keyboard?.hide(); ask() }
        Text(stringResource(R.string.welcome_permission), style = MaterialTheme.typography.bodySmall, color = Mute)
    }
}

@Composable
fun SignIn(mesh: RaffMesh, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val words = LocalResources.current
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Page(center = false) {
        IconButton(back, Modifier.size(48.dp)) { Icon(Lucide.ArrowRight, stringResource(R.string.back)) }
        Text(stringResource(R.string.sign_in_title), style = MaterialTheme.typography.displaySmall)
        Text(stringResource(R.string.sign_in_text), style = MaterialTheme.typography.bodyLarge, color = Mute)
        Field(email, R.string.email, KeyboardType.Email) { email = it }
        Field(password, R.string.password, KeyboardType.Password) { password = it }
        if (needsCode) Field(code, R.string.two_step_code) { code = it }
        if (problem.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        BigButton(
            stringResource(if (busy) R.string.signing_in else R.string.sign_in), Modifier.fillMaxWidth(),
            enabled = !busy && email.isNotBlank() && password.isNotEmpty() && (!needsCode || code.isNotBlank()),
        ) {
            busy = true
            problem = ""
            scope.launch {
                when (val answer = mesh.signIn(email, password, code.trim().ifEmpty { null })) {
                    is Login.Done -> back()
                    Login.NeedsCode -> needsCode = true
                    is Login.Refused -> problem = answer.reason.ifEmpty { words.getString(R.string.sign_in_check) }
                    Login.Unreachable -> problem = words.getString(R.string.sign_in_unreachable)
                }
                busy = false
            }
        }
        Text(stringResource(R.string.sign_in_social), style = MaterialTheme.typography.bodySmall, color = Mute)
    }
}
