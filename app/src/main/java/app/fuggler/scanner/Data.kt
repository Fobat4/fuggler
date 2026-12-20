package app.fuggler.scanner

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Код на упаковке: kind = EAN | SKU | LOT | BATCH | BARCODE | OTHER */
data class Code(val kind: String, val value: String)

fun encodeCodes(l: List<Code>): String = l.joinToString("\n") { "${it.kind}:${it.value}" }
fun decodeCodes(s: String): List<Code> = s.lines().mapNotNull {
    val i = it.indexOf(':')
    if (i <= 0 || i == it.length - 1) null else Code(it.substring(0, i), it.substring(i + 1))
}
fun normCode(s: String): String = s.uppercase().replace(Regex("\\s+"), "")

@Entity(tableName = "series")
data class SeriesEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(index = true) val remoteId: String? = null
)

@Entity(tableName = "toys")
data class ToyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val seriesId: Long? = null,
    val photo: String? = null,
    val owned: Boolean = false,
    @ColumnInfo(index = true) val remoteId: String? = null
)

/** Подтверждённая пара «коды упаковки — игрушка». */
@Entity(tableName = "packs")
data class PackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(index = true) val toyId: Long,
    val codes: String,
    val photo: String? = null,
    val source: String = "user",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "scans")
data class ScanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val photo: String? = null,
    val codes: String,
    val rawText: String = "",
    val topToyId: Long? = null,
    val favorite: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface AppDao {
    @Query("SELECT * FROM series ORDER BY name") fun series(): Flow<List<SeriesEntity>>
    @Query("SELECT * FROM series") suspend fun seriesOnce(): List<SeriesEntity>
    @Query("SELECT * FROM toys ORDER BY name") fun toys(): Flow<List<ToyEntity>>
    @Query("SELECT * FROM toys") suspend fun toysOnce(): List<ToyEntity>
    @Query("SELECT * FROM packs") suspend fun packsOnce(): List<PackEntity>
    @Query("SELECT COUNT(*) FROM packs") fun packCount(): Flow<Int>
    @Query("SELECT * FROM scans ORDER BY createdAt DESC") fun scans(): Flow<List<ScanEntity>>
    @Query("SELECT * FROM scans WHERE id = :id") suspend fun scan(id: Long): ScanEntity?
    @Query("DELETE FROM scans WHERE id = :id") suspend fun deleteScan(id: Long)
    @Query("SELECT * FROM series WHERE remoteId = :r LIMIT 1") suspend fun seriesByRemote(r: String): SeriesEntity?
    @Query("SELECT * FROM series WHERE name = :n COLLATE NOCASE LIMIT 1") suspend fun seriesByName(n: String): SeriesEntity?
    @Query("SELECT * FROM toys WHERE remoteId = :r LIMIT 1") suspend fun toyByRemote(r: String): ToyEntity?
    @Query("SELECT * FROM toys WHERE name = :n COLLATE NOCASE LIMIT 1") suspend fun toyByName(n: String): ToyEntity?

    @Insert suspend fun insertScan(s: ScanEntity): Long
    @Update suspend fun updateScan(s: ScanEntity)
    @Insert suspend fun insertSeries(s: SeriesEntity): Long
    @Update suspend fun updateSeries(s: SeriesEntity)
    @Insert suspend fun insertToy(t: ToyEntity): Long
    @Update suspend fun updateToy(t: ToyEntity)
    @Insert suspend fun insertPack(p: PackEntity): Long
}

@Database(
    entities = [SeriesEntity::class, ToyEntity::class, PackEntity::class, ScanEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): AppDao

    companion object {
        @Volatile private var inst: AppDb? = null
        fun get(ctx: Context): AppDb = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, AppDb::class.java, "fuggler.db")
                .fallbackToDestructiveMigration()
                .build().also { inst = it }
        }
    }
}
