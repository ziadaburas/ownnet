package com.owntek.ownnet.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

// ============ الكيانات ============

/**
 * سجل اتصال: يمثل طلب/اتصال واحد خرج من تطبيق.
 */
@Entity(tableName = "connections", indices = [Index("uid"), Index("startedAt"), Index("state")])
data class ConnectionEntity(
    @PrimaryKey val flowKey: String,        // معرف فريد للاتصال (بروتوكول:ip:منفذ:وقت)
    val uid: Int,                           // UID التطبيق
    val packageName: String,
    val appName: String,
    val protocol: String,                   // TCP / UDP
    val host: String,                       // المضيف/العنوان الوجهة
    val port: Int,
    val startedAt: Long,
    var lastActiveAt: Long,
    var bytesUp: Long,
    var bytesDown: Long,
    var state: String,                      // ACTIVE / FINISHED / ERROR
    var error: String?
)

/**
 * قاعدة لتطبيق: مسموح أم محظور.
 */
@Entity(tableName = "app_rules", primaryKeys = ["profileId", "uid"])
data class AppRuleEntity(
    val profileId: Long,
    val uid: Int,
    val packageName: String,
    val allowed: Boolean
)

/**
 * بروفايل (مثلاً "الألعاب"): يحتوي قائمة التطبيقات المسموحة.
 */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    var isActive: Boolean = false
)

// ============ الداو ============

@Dao
interface ConnectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(c: ConnectionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(list: List<ConnectionEntity>)

    @Query("SELECT * FROM connections ORDER BY startedAt DESC")
    fun all(): Flow<List<ConnectionEntity>>

    @Query("SELECT * FROM connections WHERE startedAt BETWEEN :startMs AND :endMs")
    suspend fun inRange(startMs: Long, endMs: Long): List<ConnectionEntity>

    @Query("DELETE FROM connections WHERE flowKey NOT IN (SELECT flowKey FROM connections ORDER BY lastActiveAt DESC LIMIT :keep)")
    suspend fun pruneOld(keep: Int = 500)

    @Query("DELETE FROM connections")
    suspend fun clear()
}

@Dao
interface ProfileDao {
    @Insert suspend fun insert(p: ProfileEntity): Long
    @Query("SELECT * FROM profiles ORDER BY id ASC") fun all(): Flow<List<ProfileEntity>>
    @Query("SELECT * FROM profiles ORDER BY id ASC") suspend fun allNow(): List<ProfileEntity>
    @Query("SELECT * FROM profiles WHERE id = :id LIMIT 1") suspend fun byId(id: Long): ProfileEntity?
    @Query("UPDATE profiles SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)
    @Query("UPDATE profiles SET isActive = :active WHERE id = :id")
    suspend fun setActive(id: Long, active: Boolean)
    @Query("UPDATE profiles SET isActive = 0") suspend fun deactivateAll()
    @Query("SELECT * FROM profiles WHERE isActive = 1 LIMIT 1")
    suspend fun activeProfile(): ProfileEntity?
    @Delete suspend fun delete(p: ProfileEntity)
}

@Dao
interface AppRuleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<AppRuleEntity>)
    @Query("SELECT * FROM app_rules WHERE profileId = :profileId")
    fun rulesFor(profileId: Long): Flow<List<AppRuleEntity>>
    @Query("SELECT * FROM app_rules WHERE profileId = :profileId")
    suspend fun rulesForNow(profileId: Long): List<AppRuleEntity>
    @Query("DELETE FROM app_rules WHERE profileId = :profileId")
    suspend fun deleteFor(profileId: Long)
}

// ============ قاعدة البيانات ============

@Database(
    entities = [ConnectionEntity::class, AppRuleEntity::class, ProfileEntity::class],
    version = 1, exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun connectionDao(): ConnectionDao
    abstract fun profileDao(): ProfileDao
    abstract fun appRuleDao(): AppRuleDao

    companion object {
        @Volatile private var inst: AppDatabase? = null
        fun get(ctx: Context): AppDatabase = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "ownnet.db")
                .build().also { inst = it }
        }
    }
}