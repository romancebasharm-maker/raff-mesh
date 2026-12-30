package app.raff.mesh

import android.content.Context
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
import app.raff.carry.CarryStore
import app.raff.carry.Packet
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "contacts")
data class Contact(
    @PrimaryKey val key: String,
    val name: String,
    val hall: String = "",
    val hallAt: Long = 0,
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
    val synced: Boolean = false,
)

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
    @Query("SELECT * FROM messages WHERE synced = 0 ORDER BY row LIMIT 200") fun unsynced(): List<ChatMessage>
    @Query("UPDATE messages SET synced = 1 WHERE row IN (:rows)") fun markSynced(rows: List<Long>)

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
    version = 1,
    exportSchema = false,
)
abstract class RaffDb : RoomDatabase() {
    abstract fun dao(): RaffDao

    companion object {
        fun open(context: Context): RaffDb =
            Room.databaseBuilder(context.applicationContext, RaffDb::class.java, "raff.db").build()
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
