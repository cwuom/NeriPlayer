package moe.ouom.neriplayer.common.storage

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger

/** 账户在系统密钥不可用时使用本机软件加密，兼容文件一旦存在便优先读取，防止旧凭据复活 */
object AccountPreferencesOpener {
    /** 新兼容文件保留旧凭据迁移机会，历史无标记空文件仍表示退出 */
    const val LEGACY_MIGRATION_PENDING = "__neriplayer_legacy_migration_pending"

    private const val TAG = "AccountPreferences"
    private val lock = Any()
    private val sharedByPath = HashMap<String, SharedPreferences>()

    fun open(
        context: Context,
        name: String,
        create: () -> SharedPreferences,
        delete: () -> Unit,
        report: (SecurePreferencesEvent, Throwable) -> Unit = { _, _ -> }
    ): SharedPreferences = synchronized(lock) {
        existing(context, name, report)?.let { return@synchronized it }
        val preferences = try {
            SecurePreferencesOpener.open(
                name = "account-primary:${storage(context, name).dataFile.absolutePath}",
                create = create,
                delete = delete,
                rebuildCorrupted = false,
                retryVolatile = true,
                report = report
            )
        } catch (_: Exception) {
            return@synchronized fallback(context, name, report)
        }
        if (SecurePreferencesOpener.isPersistent(preferences)) preferences else fallback(context, name, report)
    }

    fun fallback(
        context: Context,
        name: String,
        report: (SecurePreferencesEvent, Throwable) -> Unit = { _, _ -> }
    ): SharedPreferences = synchronized(lock) {
        val storage = storage(context, name)
        sharedByPath[storage.dataFile.absolutePath]?.takeIf(SecurePreferencesOpener::isPersistent)
            ?: openCompatibility(storage, report).also {
                NPLogger.w(TAG, "Account storage $name falls back to the software encrypted file, persistent=${SecurePreferencesOpener.isPersistent(it)}")
                sharedByPath[storage.dataFile.absolutePath] = it
            }
    }

    fun existing(
        context: Context,
        name: String,
        report: (SecurePreferencesEvent, Throwable) -> Unit = { _, _ -> }
    ): SharedPreferences? = synchronized(lock) {
        val storage = storage(context, name)
        if (!storage.hasArtifacts() || storage.hasUnpublishedInitialization()) return@synchronized null
        if (storage.dataFile.exists()) {
            sharedByPath[storage.dataFile.absolutePath]?.takeIf(SecurePreferencesOpener::isPersistent)
                ?.let { return@synchronized it }
        }
        openCompatibility(storage, report).also {
            NPLogger.i(TAG, "Account storage $name uses the software encrypted file, persistent=${SecurePreferencesOpener.isPersistent(it)}")
            sharedByPath[storage.dataFile.absolutePath] = it
        }
    }

    fun isCompatibilityStorage(preferences: SharedPreferences): Boolean =
        preferences is SoftwareEncryptedSharedPreferences

    private fun storage(context: Context, name: String) =
        CompatibilityPreferencesFile(File(context.noBackupFilesDir, "account_preferences"), name)

    private fun openCompatibility(
        storage: CompatibilityPreferencesFile,
        report: (SecurePreferencesEvent, Throwable) -> Unit
    ): SharedPreferences = try {
        storage.openDeferred()
    } catch (error: Exception) {
        NPLogger.e(TAG, "Software encrypted account storage cannot be opened, login state is kept in memory only", error)
        report(SecurePreferencesEvent.OPEN_FAILED, error)
        report(SecurePreferencesEvent.VOLATILE_FALLBACK, error)
        VolatileSharedPreferences.shared("account:${storage.dataFile.absolutePath}")
    }
}
