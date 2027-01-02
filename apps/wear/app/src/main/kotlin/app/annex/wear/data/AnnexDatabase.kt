package app.annex.wear.data

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.migration.Migration
import app.annex.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Entity(tableName = "measurement", primaryKeys = ["sourceDeviceId", "recordId"], indices = [Index(value = ["dedupKey"], unique = true)])
data class MeasurementRow(val sourceDeviceId: String, val recordId: String, val revision: Int, val json: String, val dedupKey: String, val createdAt: Long)
@Entity(tableName = "outbox", primaryKeys = ["sourceDeviceId", "recordId"], foreignKeys = [ForeignKey(entity = MeasurementRow::class, parentColumns = ["sourceDeviceId", "recordId"], childColumns = ["sourceDeviceId", "recordId"], onDelete = ForeignKey.CASCADE)])
data class OutboxRow(val sourceDeviceId: String, val recordId: String, val revision: Int, val state: String = "pending", val reason: String? = null, @ColumnInfo(defaultValue = "0") val attempts: Int = 0, @ColumnInfo(defaultValue = "0") val nextAttemptAt: Long = 0)
@Entity(tableName = "collector_checkpoint") data class Checkpoint(@PrimaryKey val key: String, val value: String)
@Entity(tableName = "workout") data class WorkoutRow(@PrimaryKey val id: String, val activity: String, val startUtc: String, val endUtc: String? = null, val state: String = "active", val routeEnabled: Boolean = false, @ColumnInfo(defaultValue = "NULL") val journal: String? = null)
@Entity(tableName = "capability_snapshot") data class CapabilityRow(@PrimaryKey val featureId: String, val json: String)

@Dao abstract class AnnexDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insert(row: MeasurementRow): Long
    @Query("SELECT * FROM measurement WHERE sourceDeviceId=:device AND recordId=:id") abstract suspend fun measurement(device: String, id: String): MeasurementRow?
    @Query("SELECT coalesce(sum(length(CAST(json AS BLOB))),0) FROM measurement WHERE json_extract(json,'$.metric') IN ('raw_ecg','raw_ppg','raw_accelerometer')") abstract suspend fun rawBytes(): Long
    @Update abstract suspend fun update(row: MeasurementRow)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun enqueue(row: OutboxRow)
    @Query("SELECT measurement.* FROM measurement JOIN outbox USING(sourceDeviceId,recordId) WHERE outbox.state='pending' AND outbox.nextAttemptAt <= :now ORDER BY CASE WHEN json_extract(measurement.json,'$.metric') LIKE 'raw_%' THEN 1 ELSE 0 END, measurement.createdAt ASC LIMIT 100") abstract suspend fun pending(now: Long = System.currentTimeMillis()): List<MeasurementRow>
    @Query("SELECT min(nextAttemptAt) FROM outbox WHERE state='pending' AND nextAttemptAt > :now") abstract suspend fun nextRetry(now: Long = System.currentTimeMillis()): Long?
    @Query("SELECT count(*) FROM outbox WHERE state='pending'") abstract fun pendingCount(): Flow<Int>
    @Query("SELECT * FROM measurement ORDER BY createdAt DESC LIMIT 8") abstract fun recent(): Flow<List<MeasurementRow>>
    @Query("SELECT * FROM measurement WHERE json_extract(json,'$.metric')=:metric ORDER BY createdAt DESC LIMIT 1") abstract suspend fun latestMetric(metric: String): MeasurementRow?
    @Query("UPDATE outbox SET state=:state, reason=:reason WHERE sourceDeviceId=:device AND recordId=:id AND revision=:revision") abstract suspend fun mark(device: String, id: String, revision: Int, state: String, reason: String?)
    @Query("SELECT * FROM collector_checkpoint WHERE `key`=:key") abstract suspend fun checkpoint(key: String): Checkpoint?
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun checkpoint(row: Checkpoint)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun workout(row: WorkoutRow)
    @Query("SELECT * FROM workout WHERE state IN ('active','paused') LIMIT 1") abstract suspend fun activeWorkout(): WorkoutRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun capability(row: CapabilityRow)
    @Transaction open suspend fun capabilitySnapshot(rows: List<CapabilityRow>) { rows.forEach { capability(it) } }
    @Query("SELECT * FROM capability_snapshot ORDER BY featureId") abstract fun capabilities(): Flow<List<CapabilityRow>>
    @Query("UPDATE outbox SET state='pending',reason=NULL,attempts=0,nextAttemptAt=0 WHERE state IN ('acknowledged','temporarily_unavailable')") abstract suspend fun replayRetained()
    @Query("UPDATE outbox SET attempts=attempts+1,nextAttemptAt=:next,state=CASE WHEN attempts >= 7 THEN 'temporarily_unavailable' ELSE 'pending' END,reason='peer_retry_later' WHERE sourceDeviceId=:device AND recordId=:id AND revision=:revision") abstract suspend fun retry(device: String,id: String,revision: Int,next: Long)
    @Query("DELETE FROM measurement WHERE createdAt < :before AND EXISTS (SELECT 1 FROM outbox WHERE outbox.sourceDeviceId=measurement.sourceDeviceId AND outbox.recordId=measurement.recordId AND outbox.state='acknowledged')") abstract suspend fun prune(before: Long)
    @Query("DELETE FROM measurement WHERE createdAt < :before AND json_extract(json,'$.metric') IN ('raw_ecg','raw_ppg','raw_accelerometer') AND EXISTS (SELECT 1 FROM outbox WHERE outbox.sourceDeviceId=measurement.sourceDeviceId AND outbox.recordId=measurement.recordId AND outbox.state='acknowledged')") abstract suspend fun pruneRaw(before: Long)
    @Transaction open suspend fun commit(record: Measurement, dedup: String): Boolean {
        record.validate()
        val prior = measurement(record.sourceDeviceId,record.recordId)
        if (prior != null) {
            if (record.revision == prior.revision) { check(record.encoded() == prior.json) { "Conflicting measurement revision" }; return false }
            check(record.revision > prior.revision && prior.dedupKey == dedup) { "Stale revision or changed source identity" }
            update(prior.copy(revision = record.revision,json = record.encoded()))
            enqueue(OutboxRow(record.sourceDeviceId,record.recordId,record.revision))
            return true
        }
        val inserted = insert(MeasurementRow(record.sourceDeviceId, record.recordId, record.revision, record.encoded(), dedup, System.currentTimeMillis())) >= 0
        if (inserted) enqueue(OutboxRow(record.sourceDeviceId, record.recordId, record.revision))
        return inserted
    }
    @Transaction open suspend fun finishWorkout(row: WorkoutRow, record: Measurement) {
        // Either both the ended session and its durable sync record exist, or neither does.
        commit(record,"workout:${row.id}")
        workout(row)
    }
    @Transaction open suspend fun commitCounter(record: Measurement?,dedup: String,point: Checkpoint): Boolean {
        val changed = record?.let { commit(it,dedup) } ?: false
        checkpoint(point); return changed
    }
    @Transaction open suspend fun acknowledge(items: List<AckItem>) {
        for (i in items) when (i.status) {
            "stored", "already_stored" -> mark(i.sourceDeviceId, i.recordId, i.revision, "acknowledged", null)
            "rejected" -> mark(i.sourceDeviceId, i.recordId, i.revision, "quarantined", i.reason ?: "rejected")
            "retry_later" -> retry(i.sourceDeviceId,i.recordId,i.revision,System.currentTimeMillis() + kotlin.random.Random.nextLong(45000,60001))
        }
    }
}
@Database(entities = [MeasurementRow::class, OutboxRow::class, Checkpoint::class, WorkoutRow::class, CapabilityRow::class], version = 3, exportSchema = true)
abstract class AnnexDatabase : RoomDatabase() {
    abstract fun dao(): AnnexDao
    companion object {
        val MIGRATION_1_2 = object : Migration(1,2) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE outbox ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE outbox ADD COLUMN nextAttemptAt INTEGER NOT NULL DEFAULT 0") } }
        val MIGRATION_2_3 = object : Migration(2,3) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE workout ADD COLUMN journal TEXT DEFAULT NULL") } }
        fun open(context: Context) = Room.databaseBuilder(context, AnnexDatabase::class.java, "annex.db").addMigrations(MIGRATION_1_2,MIGRATION_2_3).setJournalMode(JournalMode.WRITE_AHEAD_LOGGING).build()
    }
}
class StorageBudget(private val context: Context, private val database: AnnexDatabase) {
    private val dao get() = database.dao()
    private val settings get() = context.getSharedPreferences("annex-settings",0)
    val limit get() = settings.getInt("budgetMiB",100).coerceIn(50,500).toLong() * 1024 * 1024
    val rawLimit get() = settings.getInt("rawBudgetMiB",25).coerceIn(5,100).toLong() * 1024 * 1024
    private var rawUsage: Long? = null
    fun rawCommitted(bytes: Int) { rawUsage = (rawUsage ?: 0) + bytes }
    suspend fun ensureRawCapacity(additional: Int) {
        check(!context.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode) { "Raw capture paused in battery saver" }
        val battery = context.getSystemService(android.os.BatteryManager::class.java).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        check(battery < 0 || battery >= 15) { "Raw capture paused below 15% battery" }
        var used = rawUsage ?: dao.rawBytes()
        if(used >= rawLimit * 80 / 100) { dao.pruneRaw(System.currentTimeMillis() - 86400000); used = dao.rawBytes() }
        rawUsage = used
        check(used + additional < rawLimit * 90 / 100) { "Raw storage at 90%; sync or prune acknowledged history before recording more" }
    }
    fun bytes(): Long = listOf("annex.db", "annex.db-wal", "annex.db-shm").sumOf { context.getDatabasePath(it).length() }
    suspend fun ensureCapacity() {
        if (bytes() > limit * 80 / 100) {
            dao.prune(System.currentTimeMillis() - settings.getInt("retentionDays",30).coerceIn(1,365).toLong() * 86400000)
            withContext(Dispatchers.IO) {
                val sql = database.openHelper.writableDatabase
                sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                val pageSize = sql.query("PRAGMA page_size").use { it.moveToFirst(); it.getLong(0) }
                val freeBytes = sql.query("PRAGMA freelist_count").use { it.moveToFirst(); it.getLong(0) * pageSize }
                val mainBytes = context.getDatabasePath("annex.db").length()
                if(freeBytes >= mainBytes / 4 && freeBytes >= 4 * 1024 * 1024) {
                    check(android.os.StatFs(context.filesDir.absolutePath).availableBytes > mainBytes + 10 * 1024 * 1024) { "Free watch storage to compact acknowledged history; pending data is preserved" }
                    sql.execSQL("VACUUM")
                    sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                }
            }
        }
        check(bytes() < limit) { "Storage full. Collection paused; pending records preserved." }
    }
}
