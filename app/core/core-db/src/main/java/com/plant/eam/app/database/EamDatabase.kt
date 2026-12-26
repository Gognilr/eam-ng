package com.plant.eam.app.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Database(
    entities = [
        OperationEntity::class,
        FileUploadEntity::class,
        DatasetRowEntity::class,
        DatasetCursorEntity::class,
        OfflineCredentialEntity::class,
        CredentialSnapshotEntity::class,
        LoginAttemptEntity::class,
        NotificationEntity::class,
    ],
    version = 5,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
    ],
    exportSchema = true,
)
@TypeConverters(EamConverters::class)
abstract class EamDatabase : RoomDatabase() {
    abstract fun operationDao(): OperationDao

    abstract fun fileUploadDao(): FileUploadDao

    abstract fun datasetDao(): DatasetDao

    abstract fun credentialDao(): CredentialDao

    abstract fun notificationDao(): NotificationDao

    companion object {
        @Volatile private var instance: EamDatabase? = null

        fun get(context: Context): EamDatabase =
            instance ?: synchronized(this) {
                instance ?: open(context.applicationContext).also { instance = it }
            }

        fun closeAndDelete(context: Context) =
            synchronized(this) {
                instance?.close()
                instance = null
                val appContext = context.applicationContext
                val deleted = appContext.deleteDatabase(DATABASE_NAME)
                val databasePath = appContext.getDatabasePath(DATABASE_NAME)
                val remnants =
                    listOf(
                        databasePath,
                        File(databasePath.path + "-wal"),
                        File(databasePath.path + "-shm"),
                        File(databasePath.path + "-journal"),
                    )
                val noRemnants = remnants.none(File::exists)
                check(deleted || noRemnants) { "加密数据库文件无法删除" }
                check(noRemnants) { "加密数据库文件无法删除" }
            }

        fun wipe(context: Context) =
            synchronized(this) {
                closeAndDelete(context)
                DatabaseKeyProvider(context.applicationContext).clear()
            }

        private fun open(context: Context): EamDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = DatabaseKeyProvider(context).getOrCreate()
            return Room
                .databaseBuilder(context, EamDatabase::class.java, DATABASE_NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .build()
        }

        private const val DATABASE_NAME = "eam-secure.db"
    }
}

class DatabaseKeyProvider(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("eam-secure-key", Context.MODE_PRIVATE)

    @Synchronized
    fun getOrCreate(): ByteArray {
        val encoded = preferences.getString(WRAPPED_KEY, null)
        if (encoded != null) return unwrap(encoded)
        val databaseKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val wrapped = wrap(databaseKey)
        check(preferences.edit().putString(WRAPPED_KEY, wrapped).commit()) { "加密数据库密钥无法保存" }
        return databaseKey
    }

    fun clear() {
        check(preferences.edit().clear().commit()) { "加密数据库密钥引用无法清除" }
        check(preferences.all.isEmpty()) { "加密数据库密钥引用仍然存在" }
        val keyStore =
            java.security.KeyStore
                .getInstance(ANDROID_KEY_STORE)
                .apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
            check(!keyStore.containsAlias(KEY_ALIAS)) { "加密数据库密钥无法清除" }
        }
    }

    private fun wrap(databaseKey: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val ciphertext = cipher.doFinal(databaseKey)
        val iv = cipher.iv
        return Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    private fun unwrap(encoded: String): ByteArray {
        val combined =
            try {
                Base64.getDecoder().decode(encoded)
            } catch (exception: IllegalArgumentException) {
                throw IllegalStateException("加密数据库密钥格式无效", exception)
            }
        require(combined.size > GCM_IV_BYTES + GCM_TAG_BYTES) { "加密数据库密钥长度无效" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, combined.copyOfRange(0, GCM_IV_BYTES)))
        return cipher.doFinal(combined.copyOfRange(GCM_IV_BYTES, combined.size))
    }

    private fun wrappingKey(): SecretKey {
        val keyStore =
            java.security.KeyStore
                .getInstance(ANDROID_KEY_STORE)
                .apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val WRAPPED_KEY = "wrapped-db-key"
        const val KEY_ALIAS = "eam-database-key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BYTES = 16
    }
}

class EamConverters {
    @androidx.room.TypeConverter
    fun instantToString(value: Instant?): String? = value?.toString()

    @androidx.room.TypeConverter
    fun stringToInstant(value: String?): Instant? = value?.let(Instant::parse)
}

object ListStringCodec {
    private val json = Json
    private val serializer = ListSerializer(String.serializer())

    fun encode(values: List<String>): String = json.encodeToString(serializer, values)

    fun decode(value: String): List<String> = json.decodeFromString(serializer, value)
}
