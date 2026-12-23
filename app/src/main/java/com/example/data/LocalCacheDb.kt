package com.example.data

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
import kotlinx.coroutines.flow.Flow

/**
 * Offline-first Room cache so Library, Retouch, Warp, Print, and Tattoo Mode
 * remain fully operational in airplane mode.
 */
@Entity(tableName = "cached_stencils")
data class CachedStencilEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val title: String,
    val style: String,
    val physicalWidthMm: Double,
    val physicalHeightMm: Double,
    val dpi: Int,
    val lineThickness: Int,
    val shadingStrength: Int,
    val hatchDensity: Int,
    val seed: Int,
    val modelVersion: String,
    val warpPreset: String,
    val warpBend: Double,
    val tagsCsv: String,
    val localFileName: String,
    val sourceFileName: String,
    val aiTip: String?,
    val syncVersion: Int,
    val updatedAtMs: Long
) {
    fun toModel(): StencilRecord = StencilRecord(
        id = id,
        userId = userId,
        title = title,
        style = style,
        physicalWidthMm = physicalWidthMm,
        physicalHeightMm = physicalHeightMm,
        dpi = dpi,
        lineThickness = lineThickness,
        shadingStrength = shadingStrength,
        hatchDensity = hatchDensity,
        seed = seed,
        modelVersion = modelVersion,
        warpPreset = warpPreset,
        warpBend = warpBend,
        tags = if (tagsCsv.isBlank()) emptyList() else tagsCsv.split(",").filter { it.isNotBlank() },
        localFileName = localFileName,
        sourceFileName = sourceFileName,
        aiTip = aiTip,
        syncVersion = syncVersion
    )

    companion object {
        fun fromModel(s: StencilRecord): CachedStencilEntity = CachedStencilEntity(
            id = s.id,
            userId = s.userId,
            title = s.title,
            style = s.style,
            physicalWidthMm = s.physicalWidthMm,
            physicalHeightMm = s.physicalHeightMm,
            dpi = s.dpi,
            lineThickness = s.lineThickness,
            shadingStrength = s.shadingStrength,
            hatchDensity = s.hatchDensity,
            seed = s.seed,
            modelVersion = s.modelVersion,
            warpPreset = s.warpPreset,
            warpBend = s.warpBend,
            tagsCsv = s.tags.joinToString(","),
            localFileName = s.localFileName,
            sourceFileName = s.sourceFileName,
            aiTip = s.aiTip,
            syncVersion = s.syncVersion,
            updatedAtMs = s.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
        )
    }
}

@Dao
interface CachedStencilDao {
    @Query("SELECT * FROM cached_stencils WHERE userId = :userId ORDER BY updatedAtMs DESC")
    fun observeForUser(userId: String): Flow<List<CachedStencilEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedStencilEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedStencilEntity)

    @Query("DELETE FROM cached_stencils WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_stencils WHERE userId = :userId")
    suspend fun clearForUser(userId: String)
}

@Database(entities = [CachedStencilEntity::class], version = 1, exportSchema = false)
abstract class LocalCacheDb : RoomDatabase() {
    abstract fun stencilDao(): CachedStencilDao

    companion object {
        @Volatile
        private var INSTANCE: LocalCacheDb? = null

        fun getInstance(context: Context): LocalCacheDb {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocalCacheDb::class.java,
                    "inktrace_offline_cache.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}
