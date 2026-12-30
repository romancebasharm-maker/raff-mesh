package app.raff.mesh

import org.json.JSONObject

/**
 * رسالة واحدة على الشبكة. الشكل متعمّد إنه يبقى نفس شكل بيانات الموقع
 * (رسالة في محادثة: من، إلى، نص، وقت) — مش موديل شات منفصل بيتترجم بعدين.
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
) {
    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("id", id)
        .put("kind", kind)
        .put("from", from)
        .put("fromName", fromName)
        .put("to", to)
        .put("toName", toName)
        .put("body", body)
        .put("createdAt", createdAt)
        .put("ttl", ttl)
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
            )
        } catch (e: Exception) {
            null
        }
    }
}
