package moe.ouom.neriplayer.core.download.storage.migration

import android.content.SharedPreferences
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedDownloadMigrationCopyReceiptCacheTest {
    /** 和 Android 一样：commit 先改内存，再报告落盘结果 */
    private class MemoryFirstPreferences : SharedPreferences {
        val values = linkedMapOf<String, Any?>()
        var commits = 0
        var failNextCommit = false

        override fun contains(key: String) = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
        override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (values[key] as? MutableSet<String> ?: defValues)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit

        inner class Editor : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            override fun commit(): Boolean {
                removals.forEach(values::remove)
                values.putAll(updates)
                commits++
                if (failNextCommit) {
                    failNextCommit = false
                    return false
                }
                return true
            }
            override fun apply() {
                commit()
            }
            override fun clear() = apply { values.clear() }
            override fun remove(key: String) = apply { removals += key }
            override fun putString(key: String, value: String?) = apply { updates[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { updates[key] = values }
            override fun putInt(key: String, value: Int) = apply { updates[key] = value }
            override fun putLong(key: String, value: Long) = apply { updates[key] = value }
            override fun putFloat(key: String, value: Float) = apply { updates[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { updates[key] = value }
        }
    }

    private fun receipt(name: String) = ManagedMigrationCopyReceipt(
        sourceReference = "content://source/$name",
        sourceName = name,
        sourceSubdirectory = null,
        sourceSizeBytes = 12L,
        sourceLastModifiedMs = 8L,
        targetEntry = StoredEntry(
            name = name,
            reference = "content://target/$name",
            mediaUri = "content://target/$name",
            localFilePath = null,
            sizeBytes = 12L,
            lastModifiedMs = 9L
        ),
        sourceDigest = "a".repeat(64),
        verifiedTargetDigest = "a".repeat(64),
        createdNew = true,
        sourceAuthoritative = true,
        replacementBackup = null
    )

    @Test
    fun `resubmitting stored receipts writes nothing`() {
        val preferences = MemoryFirstPreferences()
        val store = ManagedDownloadMigrationCheckpointStore(preferences)
        store.recordCopyReceipts("work", listOf(receipt("a.flac"), receipt("b.flac")))
        store.recordCopyReceipts("work", listOf(receipt("c.flac")))
        assertEquals(2, preferences.commits)

        store.recordCopyReceipts("work", listOf(receipt("a.flac"), receipt("c.flac")))

        assertEquals(2, preferences.commits)
        assertEquals(
            setOf("a.flac", "b.flac", "c.flac"),
            store.readCopyReceipts("work").map { it.sourceName }.toSet()
        )
    }

    @Test
    fun `a failed commit is retried even though memory already holds the values`() {
        val preferences = MemoryFirstPreferences()
        val store = ManagedDownloadMigrationCheckpointStore(preferences)
        store.recordCopyReceipts("work", listOf(receipt("a.flac")))
        preferences.failNextCommit = true

        assertThrows(ManagedDownloadMigrationException::class.java) {
            store.recordCopyReceipts("work", listOf(receipt("b.flac")))
        }
        val commitsAfterFailure = preferences.commits
        store.recordCopyReceipts("work", listOf(receipt("b.flac")))

        assertEquals(commitsAfterFailure + 1, preferences.commits)
        // 已经确认落盘后，同样的凭据不再重复提交
        store.recordCopyReceipts("work", listOf(receipt("b.flac")))
        assertEquals(commitsAfterFailure + 1, preferences.commits)
    }

    @Test
    fun `a receipt cleared between batches is not brought back by the cached index`() {
        val preferences = MemoryFirstPreferences()
        val store = ManagedDownloadMigrationCheckpointStore(preferences)
        store.recordCopyReceipts("work", listOf(receipt("a.flac"), receipt("b.flac")))
        assertTrue(store.clearCopyReceipt("work", receipt("b.flac").sourceReference))

        store.recordCopyReceipts("work", listOf(receipt("c.flac")))

        assertEquals(
            setOf("a.flac", "c.flac"),
            store.readCopyReceipts("work").map { it.sourceName }.toSet()
        )
    }

    @Test
    fun `cached index is per work id`() {
        val preferences = MemoryFirstPreferences()
        val store = ManagedDownloadMigrationCheckpointStore(preferences)
        store.recordCopyReceipts("work-1", listOf(receipt("a.flac")))
        store.recordCopyReceipts("work-2", listOf(receipt("b.flac")))
        store.recordCopyReceipts("work-1", listOf(receipt("c.flac")))

        assertEquals(setOf("a.flac", "c.flac"), store.readCopyReceipts("work-1").map { it.sourceName }.toSet())
        assertEquals(setOf("b.flac"), store.readCopyReceipts("work-2").map { it.sourceName }.toSet())
    }
}
