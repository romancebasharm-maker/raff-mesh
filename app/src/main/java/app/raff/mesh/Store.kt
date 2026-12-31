package app.raff.mesh

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** محادثة في القائمة. */
data class ThreadRow(
    val peerId: String,
    val peerName: String,
    val lastBody: String,
    val lastAt: Long,
    val unread: Int,
)

/** رسالة واحدة في محادثة. */
data class MessageRow(
    val id: String,
    val threadId: String,
    val fromId: String,
    val body: String,
    val createdAt: Long,
    val mine: Boolean,
    val synced: Boolean,
)

/**
 * مخزن أوفلاين. جدول `messages` بنفس شكل رسائل الموقع (محادثة + من + نص +
 * وقت)، و`outbox` فيه كل رسالة لسه ما اترفعتش. المفتاح `id` هو اللي بيمنع
 * التكرار وقت المزامنة.
 */
class Store(context: Context) : SQLiteOpenHelper(context, "raff-dm.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE messages (" +
                "id TEXT PRIMARY KEY, threadId TEXT, fromId TEXT, fromName TEXT, " +
                "toId TEXT, body TEXT, createdAt INTEGER, mine INTEGER DEFAULT 0, " +
                "seen INTEGER DEFAULT 0, synced INTEGER DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX idx_msg_thread ON messages(threadId, createdAt)")
        db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, payload TEXT, createdAt INTEGER)")
        db.execSQL("CREATE TABLE peers (id TEXT PRIMARY KEY, name TEXT, lastSeen INTEGER, pub TEXT)")
    }

    /**
     * ٢ = عمود `peers.pub` (المفتاح العام للجار، TOFU).
     * من غيره أي جهاز عنده النسخة القديمة كان هيرمي «no such column: pub»
     * أول ما يستقبل رسالة — والترقية هنا بتضيف العمود بس.
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE peers ADD COLUMN pub TEXT")
            } catch (e: Exception) {
                // العمود موجود أصلًا (قاعدة اتعملت بالنسخة الجديدة): مفيش حاجة نعملها.
            }
        }
    }

    /** بترجع true لو الرسالة جديدة (مش مكررة). */
    fun insert(e: Envelope, mine: Boolean): Boolean {
        val db = writableDatabase
        val threadId = if (mine) e.to else e.from
        val values = ContentValues().apply {
            put("id", e.id)
            put("threadId", threadId)
            put("fromId", e.from)
            put("fromName", e.fromName)
            put("toId", e.to)
            put("body", e.body)
            put("createdAt", e.createdAt)
            put("mine", if (mine) 1 else 0)
            put("seen", if (mine) 1 else 0)
            put("synced", 0)
        }
        val rowId = db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (rowId == -1L) return false
        /* ٣١ ديسمبر ٢٠٢٦: الـoutbox للرسايل اللي أنا كاتبها بس.
           الرسالة اللي وصلت من البلوتوث ملك صاحبها، وهو اللي بيرفعها — رفعها
           من هنا كان هيخلي كل جهاز يرفع نفس الرسالة (وساعتها السيرفر يرجّع
           duplicate لكل واحد، لكن الحساب الغلط هو اللي يبقى «المرسل»). */
        if (mine) {
            db.insertWithOnConflict(
                "outbox",
                null,
                ContentValues().apply {
                    put("id", e.id)
                    put("payload", e.toJson())
                    put("createdAt", e.createdAt)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
        return true
    }

    fun threads(): List<ThreadRow> {
        val out = ArrayList<ThreadRow>()
        readableDatabase.rawQuery(
            "SELECT m.threadId, m.fromName, m.toId, m.body, m.createdAt, m.mine, " +
                "(SELECT COUNT(*) FROM messages u WHERE u.threadId = m.threadId AND u.seen = 0) " +
                "FROM messages m WHERE m.id IN " +
                "(SELECT id FROM messages mm WHERE mm.threadId = m.threadId ORDER BY mm.createdAt DESC LIMIT 1) " +
                "ORDER BY m.createdAt DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val mine = c.getInt(5) == 1
                val peerName = if (mine) c.getString(2) ?: "" else c.getString(1) ?: ""
                out.add(
                    ThreadRow(
                        peerId = c.getString(0),
                        peerName = peerName,
                        lastBody = c.getString(3) ?: "",
                        lastAt = c.getLong(4),
                        unread = c.getInt(6),
                    )
                )
            }
        }
        return out
    }

    fun messages(threadId: String): List<MessageRow> {
        val out = ArrayList<MessageRow>()
        readableDatabase.rawQuery(
            "SELECT id, threadId, fromId, body, createdAt, mine, synced FROM messages " +
                "WHERE threadId = ? ORDER BY createdAt ASC LIMIT 500",
            arrayOf(threadId),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MessageRow(
                        id = c.getString(0),
                        threadId = c.getString(1),
                        fromId = c.getString(2),
                        body = c.getString(3) ?: "",
                        createdAt = c.getLong(4),
                        mine = c.getInt(5) == 1,
                        synced = c.getInt(6) == 1,
                    )
                )
            }
        }
        return out
    }

    fun markSeen(threadId: String) {
        writableDatabase.execSQL("UPDATE messages SET seen = 1 WHERE threadId = ?", arrayOf(threadId))
    }

    /**
     * TOFU: أول مفتاح نشوفه لجار بنثبّته؛ وبعدها أي مفتاح تاني بيترفض.
     * بيرجّع true لو المفتاح مطابق (أو اتثبت أول مرة).
     */
    fun trustPeerKey(peerId: String, pub: String): Boolean {
        if (pub.isEmpty()) return false
        val db = writableDatabase
        var known: String? = null
        db.rawQuery("SELECT pub FROM peers WHERE id = ?", arrayOf(peerId)).use { c ->
            if (c.moveToFirst()) known = c.getString(0)
        }
        if (known.isNullOrEmpty()) {
            db.execSQL(
                "INSERT INTO peers (id, name, lastSeen, pub) VALUES (?, '', ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET pub = excluded.pub",
                arrayOf<Any?>(peerId, System.currentTimeMillis(), pub),
            )
            return true
        }
        return known == pub
    }

    fun peerKey(peerId: String): String? {
        readableDatabase.rawQuery("SELECT pub FROM peers WHERE id = ?", arrayOf(peerId)).use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }

    /** صف في الـoutbox: نفس الحمولة اللي اتبعتت على البلوتوث. */
    data class OutboxRow(val id: String, val payload: String, val createdAt: Long)

    /** أول `limit` صف لسه ما اترفعوش، الأقدم الأول. */
    fun outbox(limit: Int): List<OutboxRow> {
        val out = ArrayList<OutboxRow>()
        readableDatabase.rawQuery(
            "SELECT id, payload, createdAt FROM outbox ORDER BY createdAt ASC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(OutboxRow(c.getString(0), c.getString(1) ?: "", c.getLong(2)))
            }
        }
        return out
    }

    /** السيرفر رد `created`/`duplicate` → الصف بقى على السيرفر. */
    fun markSynced(id: String) {
        writableDatabase.execSQL("UPDATE messages SET synced = 1 WHERE id = ?", arrayOf(id))
    }

    fun dropOutbox(id: String) {
        writableDatabase.execSQL("DELETE FROM outbox WHERE id = ?", arrayOf(id))
    }

    fun pending(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun totalMessages(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM messages", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }
}
