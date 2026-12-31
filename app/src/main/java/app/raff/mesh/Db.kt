package app.raff.mesh

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.raff.carry.CarryStore
import app.raff.carry.SeenCache
import app.raff.carry.Packet
import app.raff.site.Outgoing
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "contacts")
data class Contact(
    @PrimaryKey val key: String,
    val name: String,
    val hall: String = "",
    val hallAt: Long = 0,
    /** Their RAFF account, as they told us; 0 until they do. */
    @ColumnInfo(defaultValue = "0") val account: Int = 0,
    @ColumnInfo(defaultValue = "") val accountName: String = "",
    /** The last account of ours that we told them about. */
    @ColumnInfo(defaultValue = "0") val told: Int = 0,
    /** The owner of this phone agreed that [account] is this person's. */
    @ColumnInfo(defaultValue = "0") val confirmed: Boolean = false,
) {
    /** Known only from the site, never met nearby. */
    val onlyOnline get() = key.startsWith(ONLINE)

    companion object {
        const val ONLINE = "raff:"
    }
}

@Entity(tableName = "messages", indices = [Index("peer", "shownAt"), Index("siteId")])
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) val row: Long = 0,
    val id: String,
    val peer: String,
    val mine: Boolean,
    val text: String,
    val sentAt: Long,
    val delivered: Boolean = false,
    val read: Boolean = false,
    /** [WAITING], [SAVED] or [REFUSED] by RAFF's site. Only for messages written here. */
    val synced: Int = WAITING,
    /** The RAFF account that wrote it, or 0 if nobody had signed in yet. */
    @ColumnInfo(defaultValue = "0") val owner: Int = 0,
    /** Its number on the site, or 0. */
    @ColumnInfo(defaultValue = "0") val siteId: Int = 0,
    /** Its place in the conversation: when it got here, not the other phone's clock. */
    @ColumnInfo(defaultValue = "0") val shownAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val WAITING = 0
        const val SAVED = 1
        const val REFUSED = 2
    }
}

/** A conversation in the list, with its last message if it has any. */
data class ChatRow(
    @Embedded val contact: Contact,
    val lastText: String?,
    val lastMine: Boolean?,
    val lastAt: Long?,
    val unread: Int,
)

/** A message ready for the site. [account] is the recipient's. */
class UploadRow(val id: String, val account: Int, val text: String, val sentAt: Long) {
    fun outgoing() = Outgoing(id, account, text, sentAt)
}

@Entity(tableName = "carried")
class CarriedRow(
    @PrimaryKey val id: String,
    val arrivedAt: Long,
    val sender: String,
    val recipient: String,
    val seq: Long,
    val ttl: Int,
    val hops: Int,
    val sentAt: Long,
    val body: ByteArray,
    val acks: String,
    /** Spray-and-wait budget left with this phone. 0 on rows written before it existed. */
    val copies: Int = 0,
)

@Entity(tableName = "seen")
class SeenRow(
    @PrimaryKey val id: String,
    /** When this phone handled the id. Rows written before v5 carry 0 and are pruned on the next sweep. */
    val seenAt: Long = 0,
)

@Entity(tableName = "counters")
class CounterRow(@PrimaryKey val name: String, val value: Long)

@Dao
interface RaffDao {
    @Query("SELECT * FROM contacts ORDER BY name") fun contacts(): Flow<List<Contact>>
    @Query("SELECT * FROM contacts") fun contactsNow(): List<Contact>
    @Query("SELECT * FROM contacts WHERE `key` = :key") fun contact(key: String): Contact?
    @Upsert fun saveContact(contact: Contact)

    @Query("DELETE FROM contacts WHERE `key` = :key") fun dropContact(key: String)

    @Query(
        "SELECT c.*, m.text AS lastText, m.mine AS lastMine, m.sentAt AS lastAt, " +
            "(SELECT COUNT(*) FROM messages u WHERE u.peer = c.`key` AND u.mine = 0 AND u.read = 0) AS unread " +
            "FROM contacts c LEFT JOIN messages m ON m.`row` = " +
            "(SELECT l.`row` FROM messages l WHERE l.peer = c.`key` ORDER BY l.shownAt DESC, l.`row` DESC LIMIT 1) " +
            "ORDER BY m.shownAt DESC, c.name"
    )
    fun chats(): Flow<List<ChatRow>>
    @Query("SELECT * FROM messages WHERE peer = :peer ORDER BY shownAt DESC, `row` DESC") fun messages(peer: String): PagingSource<Int, ChatMessage>
    @Query("SELECT COUNT(*) FROM messages WHERE mine = 1 AND delivered = 0") fun underway(): Flow<Int>
    @Query("SELECT COUNT(*) FROM messages WHERE mine = 1 AND synced = 0") fun unsaved(): Flow<Int>
    @Query("SELECT COUNT(*) FROM carried WHERE sender != :me AND recipient != :me") fun carriedForOthers(me: String): Flow<Int>
    @Insert fun addMessage(message: ChatMessage)
    @Query("SELECT COUNT(*) FROM messages WHERE id = :id") fun hasMessage(id: String): Int
    @Query("UPDATE messages SET delivered = 1 WHERE id = :id") fun markDelivered(id: String)
    @Query("UPDATE messages SET read = 1 WHERE peer = :peer AND read = 0") fun markRead(peer: String)
    @Query(
        "SELECT m.id, c.account, m.text, m.sentAt FROM messages m JOIN contacts c ON c.`key` = m.peer " +
            "WHERE m.mine = 1 AND m.synced = 0 AND m.owner = :owner AND c.account > 0 ORDER BY m.`row` LIMIT :limit"
    )
    fun toUpload(owner: Int, limit: Int): List<UploadRow>
    @Query("UPDATE messages SET synced = :state WHERE mine = 1 AND id IN (:ids)") fun setSynced(ids: List<String>, state: Int)
    @Query("UPDATE messages SET owner = :owner WHERE mine = 1 AND owner = 0") fun claim(owner: Int)
    @Query("SELECT * FROM contacts WHERE `key` IN (SELECT peer FROM messages WHERE mine = 1)") fun writtenTo(): List<Contact>

    // The site's side of a conversation. A person may be known here twice, so these go by account.
    @Query("SELECT * FROM contacts WHERE account = :account AND (confirmed = 1 OR `key` = :online) ORDER BY confirmed DESC LIMIT 1")
    fun contactOf(account: Int, online: String): Contact?
    @Query("UPDATE messages SET siteId = :siteId, synced = 1 WHERE id = :id") fun link(id: String, siteId: Int)
    @Query("SELECT COUNT(*) FROM messages WHERE siteId = :siteId") fun hasSite(siteId: Int): Int
    @Query(
        "SELECT * FROM messages WHERE siteId = 0 AND mine = :mine AND text = :text " +
            "AND peer IN (SELECT `key` FROM contacts WHERE account = :account) ORDER BY `row`"
    )
    fun unlinked(account: Int, mine: Boolean, text: String): List<ChatMessage>
    @Query(
        "UPDATE messages SET delivered = 1 WHERE mine = 1 AND delivered = 0 AND siteId BETWEEN 1 AND :siteId " +
            "AND peer IN (SELECT `key` FROM contacts WHERE account = :account)"
    )
    fun arrived(account: Int, siteId: Int)
    @Query("SELECT COALESCE(MAX(siteId), 0) FROM messages WHERE mine = 0 AND read = 1 AND peer IN (SELECT `key` FROM contacts WHERE account = :account)")
    fun readHere(account: Int): Int
    @Query(
        "SELECT * FROM messages WHERE id LIKE 'site:%' AND mine = 0 AND text = :text AND sentAt >= :since " +
            "AND peer IN (SELECT `key` FROM contacts WHERE account = :account) ORDER BY siteId LIMIT 1"
    )
    fun siteCopy(account: Int, text: String, since: Long): ChatMessage?
    @Query("UPDATE messages SET id = :id WHERE `row` = :row") fun rename(row: Long, id: String)
    @Query("UPDATE messages SET peer = :to WHERE peer = :from") fun move(from: String, to: String)

    @Query("SELECT * FROM carried ORDER BY arrivedAt, rowid") fun carried(): List<CarriedRow>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun addCarried(row: CarriedRow)
    @Query("DELETE FROM carried WHERE id = :id") fun dropCarried(id: String)
    @Query("SELECT * FROM seen") fun seenRows(): List<SeenRow>
    @Query("DELETE FROM seen WHERE seenAt < :before") fun pruneSeen(before: Long)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun addSeen(row: SeenRow)
    @Query("SELECT value FROM counters WHERE name = :name") fun counter(name: String): Long?
    @Upsert fun setCounter(row: CounterRow)
}

@Database(
    entities = [Contact::class, ChatMessage::class, CarriedRow::class, SeenRow::class, CounterRow::class],
    version = 5,
    exportSchema = false,
)
abstract class RaffDb : RoomDatabase() {
    abstract fun dao(): RaffDao

    companion object {
        fun open(context: Context): RaffDb =
            Room.databaseBuilder(context.applicationContext, RaffDb::class.java, "raff.db")
                .addMigrations(ACCOUNTS, ONLINE, COPIES, SEEN_TTL).build()

        private val ACCOUNTS = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN account INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN accountName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE contacts ADD COLUMN told INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN owner INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** 31 Dec 2026: spray-and-wait needs the copies a courier still holds to survive a restart. */
        private val COPIES = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE carried ADD COLUMN copies INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 1 Jan 2027: the seen set was permanent — every id the phone ever handled stayed in the table
         * for the life of the install. It now carries the time it was seen so old ids can be dropped.
         * Rows migrated here get 0, which the first sweep treats as already old: forgetting old ids is
         * the point, and the worst it costs is one duplicate being accepted after the upgrade.
         */
        private val SEEN_TTL = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE seen ADD COLUMN seenAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val ONLINE = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN confirmed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN siteId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN shownAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE messages SET shownAt = sentAt")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_peer_shownAt ON messages (peer, shownAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_siteId ON messages (siteId)")
            }
        }
    }
}

/** Survives the app being closed. Used from one background thread; reads come from memory. */
class RoomCarryStore(
    private val dao: RaffDao,
    /** How long a handled id is remembered. Matches the carry module's seen cache. */
    private val seenTtlMs: Long = 2 * 60_000L,
) : CarryStore {
    private val clock: () -> Long = System::currentTimeMillis
    private var lastPrune = 0L
    private val seen = SeenCache(seenTtlMs, 20_000, clock).apply {
        dao.seenRows().forEach { remember(it.id, it.seenAt) }
    }
    private val held = LinkedHashMap<String, Packet>().apply {
        dao.carried().forEach {
            put(it.id, Packet(it.id, it.sender, it.recipient, it.seq, it.ttl, it.hops, it.sentAt, it.body, it.acks, it.arrivedAt, it.copies))
        }
    }

    override fun nextSeq(to: String): Long = ((dao.counter("sent:$to") ?: 0) + 1).also { dao.setCounter(CounterRow("sent:$to", it)) }

    override fun add(packet: Packet): Boolean {
        if (!seen.markSeen(packet.id)) return false
        dao.addCarried(
            packet.run { CarriedRow(id, arrivedAtMs, from, to, seq, ttl, hops, sentAtMs, body, acks, copies) }
        )
        dao.addSeen(SeenRow(packet.id, clock()))
        // The table would otherwise grow for the life of the install, which is what the memory set did.
        // Once a minute is enough: the rows are only there to reject a packet that comes back around.
        val now = clock()
        if (now - lastPrune > 60_000L) {
            lastPrune = now
            dao.pruneSeen(now - seenTtlMs)
        }
        held[packet.id] = packet
        return true
    }

    override fun replace(packet: Packet) {
        // No new id: this only rewrites a packet already held (its remaining spray budget).
        if (!seen.hasSeen(packet.id)) { add(packet); return }
        dao.addCarried(packet.run { CarriedRow(id, arrivedAtMs, from, to, seq, ttl, hops, sentAtMs, body, acks, copies) })
        held[packet.id] = packet
    }

    override fun hasSeen(id: String) = seen.hasSeen(id)
    override fun packets() = held.values.toList()
    override fun drop(id: String) {
        if (held.remove(id) != null) dao.dropCarried(id)
    }
    override fun lastShownSeq(from: String) = dao.counter("shown:$from") ?: 0
    override fun setLastShownSeq(from: String, seq: Long) = dao.setCounter(CounterRow("shown:$from", seq))
}
