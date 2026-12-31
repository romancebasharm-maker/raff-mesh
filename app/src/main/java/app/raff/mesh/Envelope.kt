package app.raff.mesh

import org.json.JSONObject

/**
 * رسالة واحدة على الشبكة. الشكل متعمّد إنه يبقى نفس شكل بيانات الموقع
 * (رسالة في محادثة: من، إلى، نص، وقت) — مش موديل شات منفصل بيتترجم بعدين.
 *
 * ٣١ ديسمبر ٢٠٢٦: اتضاف `clientUuid` و`toAccount` عشان الرفع للسيرفر:
 *  - `clientUuid` هو مفتاح منع التكرار على السيرفر (`UNIQUE(account_id, client_uuid)`).
 *    بيتولّد مرة واحدة قبل أول إرسال، ويثبت في الـoutbox، ومبيتغيّرش أبدًا بعد كده.
 *  - `toAccount` رقم حساب رفّ الحقيقي للطرف التاني. من غيره الرسالة بتفضل في
 *    الـoutbox ومبتترفعش (قاعدة العقد: مفيش معرّف مخمّن).
 */
data class Envelope(
    val id: String,
    val kind: String = KIND_DM,
    val from: String,
    val fromName: String,
    val to: String,
    val toName: String = "",
    val body: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val ttl: Int = 3,
    /** مفتاح منع التكرار على السيرفر. افتراضيًا نفس `id`. */
    val clientUuid: String = id,
    /** رقم حساب رفّ للطرف التاني، أو null لو لسه مش معروف. */
    val toAccount: Long? = null,
    /** المفتاح العام لصاحب الرسالة (base64، Tink keyset عام). */
    val pub: String = "",
) {
    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("id", id)
        .put("client_uuid", clientUuid)
        .put("kind", kind)
        .put("from", from)
        .put("fromName", fromName)
        .put("to", to)
        .put("toName", toName)
        .put("body", body)
        .put("createdAt", createdAt)
        .put("ttl", ttl)
        .put("to_account", toAccount ?: JSONObject.NULL)
        .put("pub", pub)
        .toString()

    companion object {
        const val KIND_DM = "dm"

        fun fromJson(raw: String): Envelope? = try {
            val o = JSONObject(raw)
            if (o.optInt("v", 0) != 1 || o.optString("kind") != KIND_DM) null
            else Envelope(
                id = o.getString("id"),
                from = o.getString("from"),
                fromName = o.optString("fromName"),
                to = o.getString("to"),
                toName = o.optString("toName"),
                body = o.optString("body"),
                createdAt = o.optLong("createdAt"),
                ttl = o.optInt("ttl", 0),
                clientUuid = o.optString("client_uuid").ifEmpty { o.getString("id") },
                toAccount = if (o.isNull("to_account")) null else o.optLong("to_account"),
                pub = o.optString("pub"),
            )
        } catch (e: Exception) {
            null
        }
    }
}
