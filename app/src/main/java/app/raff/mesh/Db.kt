package app.raff.mesh

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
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
)

@Entity(tableName = "messages")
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
) {
    companion object {
        const val WAITING = 0
        const val SAVED = 1
        const val REFUSED = 2
    }
}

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
)

@Entity(tableName = "seen")
class SeenRow(@PrimaryKey val id: String)

@Entity(tableName = "counters")
class CounterRow(@PrimaryKey val name: String, val value: Long)

@Dao
interface RaffDao {
    @Query("SELECT * FROM contacts ORDER BY name") fun contacts(): Flow<List<Contact>>
    @Query("SELECT * FROM contacts") fun contactsNow(): List<Contact>
    @Query("SELECT * FROM contacts WHERE `key` = :key") fun contact(key: String): Contact?
    @Upsert fun saveContact(contact: Contact)

    @Query("SELECT * FROM messages ORDER BY row") fun messages(): Flow<List<ChatMessage>>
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

    @Query("SELECT * FROM carried ORDER BY arrivedAt, rowid") fun carried(): List<CarriedRow>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun addCarried(row: CarriedRow)
    @Query("DELETE FROM carried WHERE id = :id") fun dropCarried(id: String)
    @Query("SELECT id FROM seen") fun seen(): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun addSeen(row: SeenRow)
    @Query("SELECT value FROM counters WHERE name = :name") fun counter(name: String): Long?
    @Upsert fun setCounter(row: CounterRow)
}

@Database(
    entities = [Contact::class, ChatMessage::class, CarriedRow::class, SeenRow::class, CounterRow::class],
    version = 2,
    exportSchema = false,
)
abstract class RaffDb : RoomDatabase() {
    abstract fun dao(): RaffDao

    companion object {
        fun open(context: Context): RaffDb =
            Room.databaseBuilder(context.applicationContext, RaffDb::class.java, "raff.db").addMigrations(ACCOUNTS).build()

        private val ACCOUNTS = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN account INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN accountName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE contacts ADD COLUMN told INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN owner INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}

/** Survives the app being closed. Used from one background thread; reads come from memory. */
class RoomCarryStore(private val dao: RaffDao) : CarryStore {
    private val seen = dao.seen().toHashSet()
    private val held = LinkedHashMap<String, Packet>().apply {
        dao.carried().forEach {
            put(it.id, Packet(it.id, it.sender, it.recipient, it.seq, it.ttl, it.hops, it.sentAt, it.body, it.acks, it.arrivedAt))
        }
    }

    override fun nextSeq(to: String): Long = ((dao.counter("sent:$to") ?: 0) + 1).also { dao.setCounter(CounterRow("sent:$to", it)) }

    override fun add(packet: Packet): Boolean {
        if (!seen.add(packet.id)) return false
        dao.addCarried(
            packet.run { CarriedRow(id, arrivedAtMs, from, to, seq, ttl, hops, sentAtMs, body, acks) }
        )
        dao.addSeen(SeenRow(packet.id))
        held[packet.id] = packet
        return true
    }

    override fun hasSeen(id: String) = id in seen
    override fun packets() = held.values.toList()
    override fun drop(id: String) {
        if (held.remove(id) != null) dao.dropCarried(id)
    }
    override fun lastShownSeq(from: String) = dao.counter("shown:$from") ?: 0
    override fun setLastShownSeq(from: String, seq: Long) = dao.setCounter(CounterRow("shown:$from", seq))
}
