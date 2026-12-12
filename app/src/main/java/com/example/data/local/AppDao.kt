package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT * FROM protected_profiles ORDER BY addedAt DESC")
    fun observeProtectedProfiles(): Flow<List<ProtectedProfileEntity>>

    @Query("SELECT userId FROM protected_profiles")
    fun observeProtectedIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProtectedProfile(profile: ProtectedProfileEntity)

    @Query("DELETE FROM protected_profiles WHERE userId = :userId")
    suspend fun removeProtectedProfile(userId: String)

    @Query("SELECT * FROM action_logs WHERE ownerUserId = :ownerUserId ORDER BY createdAt DESC LIMIT 100")
    fun observeRecentLogs(ownerUserId: String): Flow<List<ActionLogEntity>>

    @Insert
    suspend fun insertActionLog(log: ActionLogEntity)

    @Query("SELECT * FROM analytics_snapshots WHERE ownerUserId = :ownerUserId ORDER BY recordedAt ASC LIMIT 20")
    fun observeAnalyticsSnapshots(ownerUserId: String): Flow<List<AnalyticsSnapshotEntity>>

    @Insert
    suspend fun insertSnapshot(snapshot: AnalyticsSnapshotEntity)
}
