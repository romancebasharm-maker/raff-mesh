package app.raff.mesh

import org.json.JSONObject

/**
 * رسالة واحدة على الشبكة. الشكل متعمّد إنه يبقى نفس شكل بيانات الموقع:
 * post / reaction / comment / follow — مش موديل شات منفصل بيتترجم بعدين.
 */
data class Envelope(
    val id: String,
    val kind: String,
    val author: String,
    val authorName: String,
    val createdAt: Long,
    val body: String = "",
    val postId: String = "",
    val value: String = "",
    val ttl: Int = 3,
) {
    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("id", id)
        .put("kind", kind)
        .put("author", author)
        .put("authorName", authorName)
        .put("createdAt", createdAt)
        .put("body", body)
        .put("postId", postId)
        .put("value", value)
        .put("ttl", ttl)
        .toString()

    companion object {
        fun fromJson(raw: String): Envelope? = try {
            val o = JSONObject(raw)
            if (o.optInt("v", 0) != 1) null
            else Envelope(
                id = o.getString("id"),
                kind = o.getString("kind"),
                author = o.optString("author"),
                authorName = o.optString("authorName"),
                createdAt = o.optLong("createdAt"),
                body = o.optString("body"),
                postId = o.optString("postId"),
                value = o.optString("value"),
                ttl = o.optInt("ttl", 0),
            )
        } catch (e: Exception) {
            null
        }
    }
}
