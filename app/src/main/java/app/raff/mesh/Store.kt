package app.raff.mesh

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** صف بوست زي ما بيتعرض في الفيد. */
data class PostRow(
    val id: String,
    val author: String,
    val authorName: String,
    val body: String,
    val createdAt: Long,
    val likes: Int,
    val comments: Int,
    val mine: Boolean,
    val liked: Boolean,
)

/**
 * المخزن الأوفلاين. الجداول بنفس شكل بيانات الموقع (posts / reactions /
 * comments / follows) وكل صف عليه `synced` و`outbox` — عشان لما النت يرجع
 * اللي اتكتب أوفلاين يطلع للموقع مرة واحدة من غير تكرار (المفتاح id).
 */
class Store(context: Context) : SQLiteOpenHelper(context, "raff.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE posts (" +
                "id TEXT PRIMARY KEY, author TEXT, authorName TEXT, body TEXT, " +
                "createdAt INTEGER, synced INTEGER DEFAULT 0, mine INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE reactions (" +
                "id TEXT PRIMARY KEY, postId TEXT, author TEXT, kind TEXT, " +
                "createdAt INTEGER, synced INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE comments (" +
                "id TEXT PRIMARY KEY, postId TEXT, author TEXT, authorName TEXT, body TEXT, " +
                "createdAt INTEGER, synced INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE follows (" +
                "id TEXT PRIMARY KEY, author TEXT, authorName TEXT, " +
                "createdAt INTEGER, synced INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE outbox (" +
                "id TEXT PRIMARY KEY, kind TEXT, payload TEXT, createdAt INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun insertEnvelope(e: Envelope, mine: Boolean) {
        val db = writableDatabase
        val values = ContentValues().apply { put("id", e.id) }
        when (e.kind) {
            "post" -> {
                values.put("author", e.author)
                values.put("authorName", e.authorName)
                values.put("body", e.body)
                values.put("createdAt", e.createdAt)
                values.put("mine", if (mine) 1 else 0)
                values.put("synced", 0)
                db.insertWithOnConflict("posts", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            "reaction" -> {
                values.put("postId", e.postId)
                values.put("author", e.author)
                values.put("kind", e.value.ifEmpty { "like" })
                values.put("createdAt", e.createdAt)
                values.put("synced", 0)
                db.insertWithOnConflict("reactions", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            "comment" -> {
                values.put("postId", e.postId)
                values.put("author", e.author)
                values.put("authorName", e.authorName)
                values.put("body", e.body)
                values.put("createdAt", e.createdAt)
                values.put("synced", 0)
                db.insertWithOnConflict("comments", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            "follow" -> {
                values.put("author", e.author)
                values.put("authorName", e.authorName)
                values.put("createdAt", e.createdAt)
                values.put("synced", 0)
                db.insertWithOnConflict("follows", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        val out = ContentValues().apply {
            put("id", e.id)
            put("kind", e.kind)
            put("payload", e.toJson())
            put("createdAt", e.createdAt)
        }
        db.insertWithOnConflict("outbox", null, out, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun feed(me: String): List<PostRow> {
        val db = readableDatabase
        val out = ArrayList<PostRow>()
        db.rawQuery(
            "SELECT p.id, p.author, p.authorName, p.body, p.createdAt, p.mine, " +
                "(SELECT COUNT(*) FROM reactions r WHERE r.postId = p.id) AS likes, " +
                "(SELECT COUNT(*) FROM comments c WHERE c.postId = p.id) AS comments, " +
                "(SELECT COUNT(*) FROM reactions r2 WHERE r2.postId = p.id AND r2.author = ?) AS liked " +
                "FROM posts p ORDER BY p.createdAt DESC LIMIT 100",
            arrayOf(me),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PostRow(
                        id = c.getString(0),
                        author = c.getString(1) ?: "",
                        authorName = c.getString(2) ?: "",
                        body = c.getString(3) ?: "",
                        createdAt = c.getLong(4),
                        mine = c.getInt(5) == 1,
                        likes = c.getInt(6),
                        comments = c.getInt(7),
                        liked = c.getInt(8) > 0,
                    )
                )
            }
        }
        return out
    }

    fun pendingCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun postCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM posts", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }
}
