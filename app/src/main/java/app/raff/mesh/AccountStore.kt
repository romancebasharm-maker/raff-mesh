package app.raff.mesh

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.raff.site.Session
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** [session] is null once the site has ended it; [id] and [name] then say whose messages are waiting. */
data class LinkedAccount(val id: Int, val name: String, val session: Session?)

/** The RAFF account on this phone. The session is encrypted with a key that stays in the phone's keystore. */
class AccountStore(context: Context) {
    private val prefs = open(context)
    private val _current = MutableStateFlow(load())
    val current: StateFlow<LinkedAccount?> = _current

    fun save(session: Session) = store(LinkedAccount(session.accountId, session.name, session))

    /** Only if [session] is still the one in use: the owner may have signed in again meanwhile. */
    fun expire(session: Session) {
        val now = _current.value
        if (now?.session == session) store(now.copy(session = null))
    }

    fun clear() {
        prefs.edit { clear() }
        _current.value = null
    }

    private fun store(account: LinkedAccount) {
        prefs.edit {
            putInt("id", account.id)
            putString("name", account.name)
            putString("cookie", account.session?.cookie)
        }
        _current.value = account
    }

    private fun load(): LinkedAccount? {
        val id = prefs.getInt("id", 0).takeIf { it > 0 } ?: return null
        val name = prefs.getString("name", "").orEmpty()
        return LinkedAccount(id, name, prefs.getString("cookie", null)?.let { Session(it, id, name) })
    }

    private companion object {
        const val FILE = "raff_account"

        fun open(context: Context): SharedPreferences = try {
            create(context)
        } catch (_: GeneralSecurityException) {
            startOver(context)
        } catch (_: IOException) {
            startOver(context)
        }

        /** The keystore lost its key, so what was saved cannot be read again. The owner signs in once more. */
        fun startOver(context: Context): SharedPreferences {
            context.deleteSharedPreferences(FILE)
            return create(context)
        }

        fun create(context: Context): SharedPreferences = EncryptedSharedPreferences.create(
            context, FILE,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
}
