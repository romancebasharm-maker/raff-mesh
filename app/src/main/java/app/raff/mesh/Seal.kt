package app.raff.mesh

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.hybrid.HybridKeyTemplates
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.ByteArrayOutputStream

/**
 * تشفير الرسالة بين الجهازين.
 *
 * المكتبة: **Google Tink** (`com.google.crypto.tink:tink-android`, Apache-2.0).
 * مفيش أي كريبتو مكتوب بالإيد: بنستخدم Hybrid Encryption الجاهزة
 * (ECIES P-256 + HKDF-SHA256 + AES-128-GCM) من
 * `HybridKeyTemplates.ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM`.
 *
 * الشكل:
 *  - كل جهاز ليه keypair بيتولّد على الجهاز؛ المفتاح الخاص بيتخزن مشفّر
 *    بمفتاح في Android Keystore عن طريق `AndroidKeysetManager`.
 *  - المفتاح العام (keyset عام بدون أسرار) بيتحط في كل رسالة في `pub`.
 *  - المرسل بيشفّر بمفتاح المستلم، والمستلم بيفك بمفتاحه.
 *
 * TOFU (Trust On First Use): أول مفتاح نشوفه لجار بنثبّته في المخزن. مفتاح
 * تاني لنفس الجار = رفض. ده اللي بيمنع انتحال جار بعد أول لقاء.
 *
 * الحد المعروف: أول لقاء ممكن يتنصّت عليه (MITM) لأن مفيش تحقق خارج القناة.
 * الحل الكامل مقارنة بصمة المفتاح بالعين — مش مبني هنا.
 */
class Seal(context: Context) {

    private companion object {
        const val KEYSET = "raff_mesh_keyset"
        const val MASTER = "__raff_mesh_master_key"
    }

    private val handle: KeysetHandle

    init {
        HybridConfig.register()
        /* withSharedPref بيعرّف المكان (SharedPreferences) والـmaster key URI
           في نفس النداء. استدعاء withMasterKeyUri كمان بيرمي
           «please use either withSharedPref or withMasterKeyUri». */
        handle = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET, "android-keystore://$MASTER")
            .withKeyTemplate(HybridKeyTemplates.ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM)
            .build()
            .keysetHandle
    }

    /** المفتاح العام بتاعي، base64 — بيتحط في `pub` في كل رسالة. */
    fun publicKey(): String {
        val out = ByteArrayOutputStream()
        handle.publicKeysetHandle.writeNoSecret(
            com.google.crypto.tink.BinaryKeysetWriter.withOutputStream(out)
        )
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** بيشفّر JSON الرسالة بمفتاح المستلم العام. */
    fun seal(plain: ByteArray, peerPublicKey: String): ByteArray? = try {
        val peer = KeysetHandle.readNoSecret(
            com.google.crypto.tink.BinaryKeysetReader.withBytes(
                Base64.decode(peerPublicKey, Base64.NO_WRAP)
            )
        )
        peer.getPrimitive(HybridEncrypt::class.java).encrypt(plain, ByteArray(0))
    } catch (e: Exception) {
        null
    }

    /** بيفك التشفير بمفتاحي. null معناها الرسالة مش ليّا. */
    fun open(sealed: ByteArray): ByteArray? = try {
        handle.getPrimitive(HybridDecrypt::class.java).decrypt(sealed, ByteArray(0))
    } catch (e: Exception) {
        null
    }
}
