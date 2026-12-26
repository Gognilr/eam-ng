package com.plant.eam.app.scenario

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.database.FileUploadEntity
import com.plant.eam.app.database.OperationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomQueueUpgradeTest {
    @Test
    fun isolatedEncryptedDatabaseRetainsPendingAndDoesNotAssignLegacyRows() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val name = "r07-test-" + UUID.randomUUID() + ".db"
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        System.loadLibrary("sqlcipher")

        fun factory() =
            Class
                .forName("net.zetetic.database.sqlcipher.SupportOpenHelperFactory")
                .getConstructor(ByteArray::class.java)
                .newInstance(secret.copyOf()) as SupportSQLiteOpenHelper.Factory

        fun open() =
            Room
                .databaseBuilder(context, EamDatabase::class.java, name)
                .openHelperFactory(factory())
                .build()

        fun withDatabase(block: (EamDatabase) -> Unit) {
            val db = open()
            try {
                block(db)
            } finally {
                db.close()
            }
        }

        val schema =
            instrument.context.assets
                .open("r07v4.sql")
                .bufferedReader()
                .readLines()
        val init =
            object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    schema.filter { it.isNotBlank() }.forEach { db.execSQL(it) }
                    db.execSQL(
                        "INSERT INTO op_queue VALUES (1, 'o', 'T', 'l', '{}', '[]', '2026-01-01T00:00:00Z', 'PENDING', NULL, 0)",
                    )
                    db.execSQL("INSERT INTO file_queue VALUES ('legacy-file','private','abc',4,'photo',0,NULL,'PENDING')")
                }

                override fun onUpgrade(
                    db: SupportSQLiteDatabase,
                    a: Int,
                    b: Int,
                ) = error("unexpected fixture migration")
            }
        val config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(name)
                .callback(init)
                .build()
        val op = UUID.randomUUID().toString()
        val file = UUID.randomUUID().toString()
        val owner = "terminal1/user1"
        val strangers = listOf("terminal1/user2", "terminal2/user1")
        try {
            factory().create(config).use { assertEquals(4, it.writableDatabase.version) }
            withDatabase { db ->
                assertEquals(5, db.openHelper.readableDatabase.version)
                val ops = db.operationDao()
                val files = db.fileUploadDao()
                assertEquals(0, ops.pendingCount(owner))
                assertEquals(0, files.pendingCount(owner))
                ops.insert(OperationEntity(0, op, "TEST", "abc", "{}", "[]", Instant.EPOCH, "PENDING", null, 0, owner))
                files.insert(FileUploadEntity(file, "private", "abc", 10, "photo", ownerKey = owner))
                assertEquals(1, ops.updateIfStatus(owner, op, "PENDING", "PENDING_REVIEW", null))
                assertEquals(1, ops.conflictCount(owner))
                assertEquals(0, ops.pendingCount(owner))
            }
            val header = context.getDatabasePath(name).inputStream().use { it.readBytes().take(16).toByteArray() }
            assertFalse(String(header).startsWith("SQLite format 3"))
            withDatabase { db ->
                val ops = db.operationDao()
                val files = db.fileUploadDao()
                strangers.forEach { other ->
                    assertNull(ops.find(other, op))
                    assertNull(files.get(other, file))
                    assertEquals(0, ops.updateIfStatus(other, op, "PENDING_REVIEW", "PENDING", null))
                    assertEquals(0, files.advance(other, file, 10))
                    assertEquals(0, files.markUploaded(other, file, Instant.EPOCH))
                    assertEquals(0, ops.deleteIfStatus(other, op, "PENDING_REVIEW"))
                    files.delete(other, file)
                }
                assertEquals("PENDING_REVIEW", ops.find(owner, op)?.status)
                assertEquals(0L, files.get(owner, file)?.nextOffset)
                assertEquals(1, files.pendingCount(owner))
                listOf("op_queue", "file_queue").forEach { table ->
                    val query =
                        if (table ==
                            "op_queue"
                        ) {
                            "SELECT COUNT(*) FROM op_queue WHERE ownerKey IS NULL"
                        } else {
                            "SELECT COUNT(*) FROM file_queue WHERE ownerKey IS NULL"
                        }
                    db.openHelper.readableDatabase.query(query).use {
                        check(it.moveToFirst())
                        assertEquals(1, it.getInt(0))
                    }
                }
            }
        } finally {
            context.deleteDatabase(name)
            secret.fill(0)
        }
    }
}
