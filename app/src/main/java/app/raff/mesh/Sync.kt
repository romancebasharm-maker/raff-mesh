package app.raff.mesh

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * رفع الرسايل اللي اتكتبت أوفلاين للسيرفر (بند ١ و٢ و٤ و٥).
 *
 * العقد: `POST /api/messages/mesh-sync` بباتش ≤ ١٠٠ عنصر، والهيدر
 * `Authorization: Bearer <device token>`. الرد `results[]` عنصر بعنصر:
 * `created` أو `duplicate` = خلصت، وأي حاجة تانية = تفضل في الـoutbox.
 *
 * قواعد ثابتة:
 *  - مفيش نت → مفيش محاولة (مش بنحاول ونفشل، بنستنى).
 *  - فشل الرفع ميمسحش الرسالة ومبيكرّرهاش: الـ`client_uuid` ثابت، فإعادة
 *    المحاولة بعدين بترجع `duplicate` من السيرفر بدل صف تاني.
 *  - مفيش `to_account` → الرسالة تفضل في الـoutbox (معرّف مخمّن ممنوع).
 */
class Sync(
    private val context: Context,
    private val store: Store,
    private val tokens: DeviceToken,
    private val onResult: (String) -> Unit = {},
) {
    companion object {
        /** المسار الموجود فعلًا على السيرفر. */
        const val PATH = "/api/messages/mesh-sync"

        /** أكتر من كده في الباتش = رفض من السيرفر (الحد ١٠٠). */
        const val BATCH = 100

        /** الباتش الواحد لازم يخلص في وقت معقول؛ الرفع بيحصل في الخلفية. */
        private const val TIMEOUT_S = 30L
    }

    var baseUrl: String = "https://raffbooks.devs.surf"

    private val client = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_S, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    private val json = "application/json; charset=utf-8".toMediaType()

    /** بيرفع دفعة واحدة. بيرجّع عدد اللي اتأكد إنه وصل. */
    fun pushOnce(): Int {
        if (!Network.up(context)) return 0
        val token = tokens.get() ?: return 0
        val rows = store.outbox(BATCH)
        if (rows.isEmpty()) return 0

        val items = JSONArray()
        val sent = ArrayList<String>()
        for (row in rows) {
            val env = Envelope.fromJson(row.payload) ?: continue
            val peer = env.toAccount ?: continue // معرّف مش معروف: يستنى
            items.put(
                JSONObject()
                    .put("client_uuid", env.clientUuid)
                    .put("peer_id", peer)
                    .put("body", env.body)
                    .put("kind", env.kind)
                    .put("created", java.time.Instant.ofEpochMilli(env.createdAt).toString()),
            )
            sent.add(env.clientUuid)
        }
        if (sent.isEmpty()) return 0

        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + PATH)
            .header("Authorization", "Bearer $token")
            .post(JSONObject().put("items", items).toString().toRequestBody(json))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    onResult("mesh-sync: HTTP ${response.code}")
                    return 0
                }
                val body = JSONObject(response.body?.string().orEmpty())
                val results = body.optJSONArray("results") ?: JSONArray()
                var done = 0
                for (i in 0 until results.length()) {
                    val r = results.optJSONObject(i) ?: continue
                    val status = r.optString("status")
                    val uuid = r.optString("client_uuid").ifEmpty { sent.getOrNull(i) ?: "" }
                    if (uuid.isEmpty()) continue
                    // created / duplicate = وصل. أي حالة تانية تفضل في الـoutbox.
                    if (status == "created" || status == "duplicate") {
                        store.markSynced(uuid)
                        store.dropOutbox(uuid)
                        done++
                    }
                }
                onResult("mesh-sync: $done/${sent.size}")
                done
            }
        } catch (e: Exception) {
            // شبكة وقعت في النص: الرسايل مكانها في الـoutbox زي ما هي.
            onResult("mesh-sync: " + (e.message ?: "failed"))
            0
        }
    }
}
