package app.convrec.mobile.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** All times are epoch ms from the watch clock. */
@Entity(tableName = "sessions")
data class SessionRow(
    @PrimaryKey val id: Long,
    val startMs: Long,
    val endMs: Long? = null,
    /** app.convrec.shared.Features chosen on the watch for this session. */
    @ColumnInfo(defaultValue = "11") val features: Int = 11,
    /** "Watch", "Phone mic", or a Bluetooth headset's name. */
    @ColumnInfo(defaultValue = "Watch") val source: String = "Watch",
)

object SegStatus {
    const val PENDING = 0
    const val DONE = 1
    const val FAILED = 2
    const val NO_MODEL = 3
}

@Entity(tableName = "segments", indices = [Index(value = ["sessionId", "segId"], unique = true), Index("status")])
data class SegmentRow(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val sessionId: Long,
    val segId: Int,
    val startMs: Long,
    val endMs: Long,
    val path: String,
    val status: Int = SegStatus.PENDING,
    val error: String? = null,
)

@Entity(tableName = "transcript", indices = [Index("sessionId"), Index("startMs")])
data class TranscriptLine(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val segmentRowId: Long,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

@Entity(tableName = "hr", indices = [Index("sessionId"), Index("t")])
data class HrRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val bpm: Int, val status: Int)

/** One beat-to-beat interval; t is the (approximate) time of the beat that ends it. */
@Entity(tableName = "ibi", indices = [Index("sessionId"), Index("t")])
data class IbiRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val ibiMs: Int, val status: Int)

@Entity(tableName = "skin_temp", indices = [Index("sessionId")])
data class SkinTempRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val objectC: Float, val ambientC: Float, val status: Int)

/**
 * One on-demand ECG. The samples live in [path]: repeated (t i64, mV f32, leadOff i8),
 * 500 Hz. Timestamps are watch epoch ms like everything else.
 */
@Entity(tableName = "ecg", indices = [Index("sessionId")])
data class EcgRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val recId: Int,
    val startMs: Long,
    val endMs: Long,
    val contactMs: Int,
    val samples: Int,
    val path: String,
)

/** Wrist movement per second (std-dev of |acceleration|, m/s²). */
@Entity(tableName = "motion", indices = [Index("sessionId")])
data class MotionRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val level: Float)

@Dao
interface RecDao {
    // ---- Deleting ----
    @Query("DELETE FROM sessions WHERE id = :sid") suspend fun delSession(sid: Long)
    @Query("DELETE FROM segments WHERE sessionId = :sid") suspend fun delSegments(sid: Long)
    @Query("DELETE FROM transcript WHERE sessionId = :sid") suspend fun delTranscript(sid: Long)
    @Query("DELETE FROM hr WHERE sessionId = :sid") suspend fun delHr(sid: Long)
    @Query("DELETE FROM ibi WHERE sessionId = :sid") suspend fun delIbi(sid: Long)
    @Query("DELETE FROM skin_temp WHERE sessionId = :sid") suspend fun delSkinTemp(sid: Long)
    @Query("DELETE FROM ecg WHERE sessionId = :sid") suspend fun delEcg(sid: Long)
    @Query("DELETE FROM motion WHERE sessionId = :sid") suspend fun delMotion(sid: Long)

    /** Everything stored for one recording (files are removed by the caller). */
    @Transaction
    suspend fun deleteSessionData(sid: Long) {
        delTranscript(sid); delSegments(sid); delHr(sid); delIbi(sid)
        delSkinTemp(sid); delEcg(sid); delMotion(sid); delSession(sid)
    }

    @Query("DELETE FROM transcript WHERE id = :id") suspend fun deleteLine(id: Long)
    @Query("SELECT COUNT(*) FROM transcript WHERE segmentRowId = :segRowId") suspend fun linesInSegment(segRowId: Long): Int
    @Query("DELETE FROM segments WHERE rowId = :rowId") suspend fun deleteSegment(rowId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertSession(s: SessionRow)
    @Query("UPDATE sessions SET endMs = :end WHERE id = :id") suspend fun endSession(id: Long, end: Long)
    @Query("SELECT * FROM sessions ORDER BY startMs DESC") fun sessions(): Flow<List<SessionRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertSegment(s: SegmentRow): Long
    @Query("SELECT * FROM segments WHERE status = 0 ORDER BY startMs LIMIT 1") suspend fun nextPending(): SegmentRow?
    @Query("UPDATE segments SET status = :status, error = :error WHERE rowId = :rowId") suspend fun setStatus(rowId: Long, status: Int, error: String? = null)
    @Query("UPDATE segments SET status = 0 WHERE status = 3") suspend fun requeueNoModel()
    @Query("SELECT COUNT(*) FROM segments WHERE status IN (0, 3)") fun pendingCount(): Flow<Int>

    @Insert suspend fun insertLines(lines: List<TranscriptLine>)
    @Query("SELECT * FROM transcript WHERE sessionId = :sid ORDER BY startMs") fun lines(sid: Long): Flow<List<TranscriptLine>>

    @Insert suspend fun insertHr(r: HrRow)
    @Insert suspend fun insertIbi(r: List<IbiRow>)
    @Insert suspend fun insertSkinTemp(r: SkinTempRow)
    @Query("SELECT * FROM hr WHERE sessionId = :sid ORDER BY t") fun hr(sid: Long): Flow<List<HrRow>>
    @Query("SELECT * FROM ibi WHERE sessionId = :sid ORDER BY t") fun ibi(sid: Long): Flow<List<IbiRow>>

    @Insert suspend fun insertEcg(r: EcgRow)
    @Insert suspend fun insertMotion(r: MotionRow)
    @Query("SELECT * FROM segments WHERE rowId = :id") suspend fun segment(id: Long): SegmentRow?
    @Query("SELECT * FROM motion WHERE sessionId = :sid ORDER BY t") fun motion(sid: Long): Flow<List<MotionRow>>
    @Query("SELECT * FROM skin_temp WHERE sessionId = :sid ORDER BY t") fun skinTemp(sid: Long): Flow<List<SkinTempRow>>
    @Query("SELECT * FROM sessions WHERE id = :sid") fun session(sid: Long): Flow<SessionRow?>
    @Query("SELECT * FROM ecg WHERE sessionId = :sid ORDER BY startMs") fun ecg(sid: Long): Flow<List<EcgRow>>
}

@Database(
    entities = [SessionRow::class, SegmentRow::class, TranscriptLine::class, HrRow::class, IbiRow::class, SkinTempRow::class, EcgRow::class, MotionRow::class],
    version = 4,
    exportSchema = false,
)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): RecDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ecg` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER NOT NULL, `recId` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `contactMs` INTEGER NOT NULL, `samples` INTEGER NOT NULL, `path` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ecg_sessionId` ON `ecg` (`sessionId`)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `features` INTEGER NOT NULL DEFAULT 11")
                db.execSQL("CREATE TABLE IF NOT EXISTS `motion` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER NOT NULL, `t` INTEGER NOT NULL, `level` REAL NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_motion_sessionId` ON `motion` (`sessionId`)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'Watch'")
            }
        }

        fun open(ctx: Context) = Room.databaseBuilder(ctx, AppDb::class.java, "convrec.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .build()
    }
}
