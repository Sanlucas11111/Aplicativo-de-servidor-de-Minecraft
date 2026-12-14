package com.minehost.bedrock.core.database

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
import com.minehost.bedrock.core.model.ActivityEvent
import com.minehost.bedrock.core.model.BackupRecord
import com.minehost.bedrock.core.model.ServerProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Entity(tableName = "server_profiles")
data class ServerProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val jsonPayload: String,
    val updatedAtMs: Long
)

@Entity(tableName = "backups")
data class BackupEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val worldName: String,
    val sha256: String,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val isAutomatic: Boolean
)

@Entity(tableName = "activity_events")
data class ActivityEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val category: String,
    val title: String,
    val detail: String,
    val isWarning: Boolean
)

@Dao
interface ServerProfileDao {
    @Query("SELECT * FROM server_profiles ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<ServerProfileEntity>>

    @Query("SELECT * FROM server_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ServerProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ServerProfileEntity)

    @Query("DELETE FROM server_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface BackupDao {
    @Query("SELECT * FROM backups ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<BackupEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BackupEntity)

    @Query("DELETE FROM backups WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ActivityEventDao {
    @Query("SELECT * FROM activity_events ORDER BY timestampMs DESC LIMIT 200")
    fun observeRecent(): Flow<List<ActivityEventEntity>>

    @Insert
    suspend fun insert(entity: ActivityEventEntity)

    @Query("DELETE FROM activity_events")
    suspend fun clearAll()
}

@Database(
    entities = [ServerProfileEntity::class, BackupEntity::class, ActivityEventEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MineHostDatabase : RoomDatabase() {
    abstract fun serverProfileDao(): ServerProfileDao
    abstract fun backupDao(): BackupDao
    abstract fun activityEventDao(): ActivityEventDao

    companion object {
        @Volatile
        private var instance: MineHostDatabase? = null

        fun getInstance(context: Context): MineHostDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MineHostDatabase::class.java,
                    "minehost_bedrock.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
        }
    }
}

object ProfileMapper {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun toEntity(profile: ServerProfile): ServerProfileEntity = ServerProfileEntity(
        id = profile.id,
        name = profile.name,
        jsonPayload = json.encodeToString(profile),
        updatedAtMs = profile.updatedAtMs
    )

    fun fromEntity(entity: ServerProfileEntity): ServerProfile {
        val raw = runCatching { json.decodeFromString<ServerProfile>(entity.jsonPayload) }
            .getOrElse { ServerProfile(id = entity.id, name = entity.name) }
        val fileSchema = runCatching {
            json.parseToJsonElement(entity.jsonPayload).jsonObject["schemaVersion"]?.jsonPrimitive?.intOrNull ?: 0
        }.getOrDefault(0)
        val safeLobby = if (raw.lobbyPort in 19132..19140 || raw.lobbyPort == raw.externalPort) 29133 else raw.lobbyPort
        val safeMain = if (raw.mainPort in 19132..19140 || raw.mainPort == raw.externalPort || raw.mainPort == safeLobby) 29134 else raw.mainPort
        val migratedTransport = if (fileSchema < 2) {
            com.minehost.bedrock.core.model.TransportMode.DUAL
        } else {
            raw.transportMode
        }
        return raw.copy(
            schemaVersion = 2,
            lobbyPort = safeLobby,
            mainPort = safeMain,
            transportMode = migratedTransport
        )
    }
}

fun BackupEntity.toModel(): BackupRecord = BackupRecord(
    id = id,
    fileName = fileName,
    worldName = worldName,
    sha256 = sha256,
    sizeBytes = sizeBytes,
    createdAtMs = createdAtMs,
    isAutomatic = isAutomatic
)

fun BackupRecord.toEntity(): BackupEntity = BackupEntity(
    id = id,
    fileName = fileName,
    worldName = worldName,
    sha256 = sha256,
    sizeBytes = sizeBytes,
    createdAtMs = createdAtMs,
    isAutomatic = isAutomatic
)

fun ActivityEventEntity.toModel(): ActivityEvent = ActivityEvent(
    id = id,
    timestampMs = timestampMs,
    category = category,
    title = title,
    detail = detail,
    isWarning = isWarning
)
