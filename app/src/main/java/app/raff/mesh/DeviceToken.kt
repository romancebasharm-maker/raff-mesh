package app.raff.mesh

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * توكن الجهاز (بند ٢).
 *
 * مين بيجيبه: الـWebView، من جوه جلسة الموقع، بـ`POST /api/auth/device-token`.
 * الكود الـnative مالوش كوكي، فمينفعش يطلبه لوحده — الصفحة بتطلبه وبتسلّمه
 * للـbridge، وهنا بنخزنه مشفّر على الجهاز.
 *
 * التخزين: EncryptedSharedPreferences بمفتاح في Android Keystore. التوكن
 * الخام بيتطبعش ولا بيتكتب في لوج أبدًا.
 */
class DeviceToken(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "raff-device",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun get(): String? = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun set(token: String) {
        if (token.isBlank()) return
        prefs.edit().putString(KEY, token.trim()).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val KEY = "device_token"
    }
}
