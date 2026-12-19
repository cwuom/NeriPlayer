package moe.ouom.neriplayer.data.sync.host

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.Locale
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.api.sync.webdav.WebDavApiClient
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeChallenge
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeRequiredException
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException
import moe.ouom.neriplayer.data.sync.store.webdav.WebDavStorage

private val Context.syncProtocolUpgradeDataStore by preferencesDataStore("sync_protocol_upgrade")

class SyncProtocolUpgradeRepository(
    private val dataStore: DataStore<Preferences>,
    private val requiredMessage: () -> String = {
        "Confirm that all sync devices are updated before upgrading the sync database"
    }
) {
    constructor(context: Context) : this(
        context.applicationContext.syncProtocolUpgradeDataStore,
        localizedRequiredMessage(context.applicationContext)
    )

    // 文件替换失败后内存缓存可能已变化，所有许可读取都核对正式文件
    private val verifiedFlow = dataStore.data.map { verifiedPreferences() }

    val approvedFlow: Flow<Boolean> = verifiedFlow
        .map { supported(it) && pending(it).isEmpty() && startupTargets(it).isEmpty() }
        .distinctUntilChanged()

    val startupPendingFlow: Flow<Set<String>> = verifiedFlow
        .map { ensureSupported(it); startupPromptTargets(it) }
        .distinctUntilChanged()

    val pendingFlow: Flow<List<SyncProtocolUpgradeChallenge>> = verifiedFlow
        .map { ensureSupported(it); pending(it) }
        .distinctUntilChanged()

    val pendingChallengeFlow: Flow<SyncProtocolUpgradeChallenge?> = pendingFlow
        .map { it.firstOrNull() }
        .distinctUntilChanged()

    fun versionFlow(targetId: String): Flow<Int> = verifiedFlow.map { preferences ->
        val storedVersion = targetProtocolVersion(preferences, targetId)
        if (storedVersion > CURRENT_PROTOCOL_VERSION) storedVersion
        else migrationForTarget(preferences, targetId)?.fromVersion
            ?: observedVersion(preferences, targetId)
            ?: if (targetId in startupTargets(preferences)) LEGACY_PROTOCOL_VERSION else BASELINE_PROTOCOL_VERSION
    }.distinctUntilChanged()

    suspend fun initializeStartupTargets(targetIds: Set<String>) {
        val targets = targetIds.toSet()
        require(targets.all { it.matches(TargetHash) }) { "Invalid sync target" }
        currentCoroutineContext().ensureActive()
        ensureSupported(verifiedPreferences())
        dataStore.edit { preferences ->
            currentCoroutineContext().ensureActive()
            ensureSupported(preferences)
            migrateObservedTargets(preferences)
            if ((preferences[StartupRegistrationVersion] ?: 0) < BASELINE_PROTOCOL_VERSION) {
                // 只为基线协议登记已有地址，更高协议按容量需要单独确认；新配置仍等待真实远端检测
                preferences[StartupLegacyTargets] = startupTargets(preferences) + targets.filter { target ->
                    (observedVersion(preferences, target) ?: LEGACY_PROTOCOL_VERSION) < BASELINE_PROTOCOL_VERSION &&
                        preferences[pendingKey(target)] == null && preferences[approvalKey(target)] == null
                }
                preferences[StartupRegistrationVersion] = BASELINE_PROTOCOL_VERSION
            }
        }
        ensureSupported(verifiedPreferences())
    }

    suspend fun completeStartupUpgrade(targetId: String) {
        currentCoroutineContext().ensureActive()
        ensureSupported(verifiedPreferences())
        dataStore.edit { preferences ->
            currentCoroutineContext().ensureActive()
            ensureSupported(preferences)
            preferences[StartupLegacyTargets] = startupTargets(preferences) - targetId
        }
        ensureSupported(verifiedPreferences())
    }

    suspend fun requireLegacyMigration(challenge: SyncProtocolUpgradeChallenge) {
        ensureSupportedChallenge(challenge)
        currentCoroutineContext().ensureActive()
        checkReadable(verifiedPreferences())
        dataStore.edit { preferences ->
            currentCoroutineContext().ensureActive()
            checkReadable(preferences)
            reclaimFromNewerApp(preferences, challenge.targetId)
            preferences[observedKey(challenge.targetId)] = challenge.fromVersion
            if (!approved(preferences, challenge)) {
                preferences[pendingKey(challenge.targetId)] = encodeChallenge(challenge)
                preferences.remove(approvalKey(challenge.targetId))
            }
        }
        val preferences = verifiedPreferences()
        ensureTargetSupported(preferences, challenge.targetId)
        if (!approved(preferences, challenge)) {
            NPLogger.w(TAG, "Sync paused until the user confirms the remote upgrade from protocol " +
                "${challenge.fromVersion} to ${challenge.toVersion}")
            throw SyncProtocolUpgradeRequiredException(requiredMessage(), challenge)
        }
    }

    /**
     * 基线之上的许可按目标生效：已同意升到更高协议，说明所有设备都读得懂中间版本，途中不必再问一次。
     *
     * 升到基线的许可绑定远端内容，只能逐字比较。
     */
    private fun approved(preferences: Preferences, challenge: SyncProtocolUpgradeChallenge): Boolean {
        val stored = preferences[approvalKey(challenge.targetId)] ?: return false
        if (stored == encodeChallenge(challenge)) return true
        val granted = decodeChallenge(challenge.targetId, stored).toVersion
        return granted > BASELINE_PROTOCOL_VERSION && granted >= challenge.toVersion
    }

    suspend fun confirmAllDevicesUpdated(allDevicesUpdated: Boolean, challenge: SyncProtocolUpgradeChallenge) {
        require(allDevicesUpdated) { "All sync devices must be updated before upgrading the sync database" }
        ensureSupportedChallenge(challenge)
        currentCoroutineContext().ensureActive()
        ensureSupported(verifiedPreferences())
        dataStore.edit { preferences ->
            currentCoroutineContext().ensureActive()
            ensureSupported(preferences)
            val detected = preferences[pendingKey(challenge.targetId)]?.let { decodeChallenge(challenge.targetId, it) }
            // 主动升级没有待确认的记录；已有其他待确认的升级时必须先处理那一个
            val voluntary = detected == null && isVoluntary(preferences, challenge)
            if (detected != challenge && !voluntary) throw SyncProtocolUpgradeRequiredException(requiredMessage(), detected)
            preferences[approvalKey(challenge.targetId)] = encodeChallenge(challenge)
            preferences.remove(pendingKey(challenge.targetId))
            preferences[ApprovedProtocolVersion] = challenge.toVersion
        }
        val confirmed = verifiedPreferences()
        ensureSupported(confirmed)
        if (confirmed[approvalKey(challenge.targetId)] != encodeChallenge(challenge)) {
            throw SyncProtocolUpgradeRequiredException(requiredMessage(), challenge)
        }
        NPLogger.i(TAG, "User confirmed the remote upgrade from protocol ${challenge.fromVersion} to ${challenge.toVersion}")
    }

    private fun isVoluntary(preferences: Preferences, challenge: SyncProtocolUpgradeChallenge): Boolean =
        challenge == expansionChallenge(challenge.targetId, BASELINE_PROTOCOL_VERSION) &&
            (observedVersion(preferences, challenge.targetId) ?: BASELINE_PROTOCOL_VERSION) == BASELINE_PROTOCOL_VERSION

    /** 用户已确认所有设备都能读取更高协议，即使旧格式仍放得下也应当使用它 */
    suspend fun expansionApproved(targetId: String): Boolean {
        val preferences = verifiedPreferences()
        val approval = preferences[approvalKey(targetId)]?.let { decodeChallenge(targetId, it) } ?: return false
        return approval.toVersion == CURRENT_PROTOCOL_VERSION
    }

    suspend fun confirmAllDevicesUpdated(allDevicesUpdated: Boolean) {
        require(allDevicesUpdated) { "All sync devices must be updated before upgrading the sync database" }
        val challenge = pendingFlow.first().singleOrNull()
            ?: throw IllegalStateException("Confirm a detected sync database upgrade")
        confirmAllDevicesUpdated(true, challenge)
    }

    /**
     * 记录远端当前的协议。读取到的版本只了结不高于它的升级，尚未完成的更高升级继续保留；
     * [published] 表示本机刚成功发布，说明这个版本已经放得下全部数据，其余升级都不再需要。
     */
    suspend fun markCurrent(targetId: String, version: Int = BASELINE_PROTOCOL_VERSION, published: Boolean = false) {
        require(targetId.matches(TargetHash)) { "Invalid sync target" }
        require(version in 3..CURRENT_PROTOCOL_VERSION) { "Unsupported observed sync protocol" }
        currentCoroutineContext().ensureActive()
        checkReadable(verifiedPreferences())
        dataStore.edit { preferences ->
            currentCoroutineContext().ensureActive()
            checkReadable(preferences)
            reclaimFromNewerApp(preferences, targetId)
            preferences[observedKey(targetId)] = version
            if (version >= BASELINE_PROTOCOL_VERSION) {
                for (key in listOf(pendingKey(targetId), approvalKey(targetId))) settleUpgrade(preferences, key, targetId, version, published)
                preferences[StartupLegacyTargets] = startupTargets(preferences) - targetId
            }
        }
        ensureTargetSupported(verifiedPreferences(), targetId)
    }

    private fun settleUpgrade(preferences: MutablePreferences, key: Preferences.Key<String>, targetId: String, version: Int, published: Boolean) {
        val record = decodeChallenge(targetId, preferences[key] ?: return)
        if (published || record.toVersion <= version) preferences.remove(key)
        else preferences[key] = encodeChallenge(record.copy(fromVersion = version))
    }

    suspend fun canSyncTarget(targetId: String): Boolean {
        val preferences = verifiedPreferences()
        // 新版本留下的状态本地无法判断，交给同步时重新读取的远端归档决定
        if (targetProtocolVersion(preferences, targetId) > CURRENT_PROTOCOL_VERSION) return true
        return targetId !in startupTargets(preferences) && preferences[pendingKey(targetId)] == null
    }

    suspend fun <T> executeIfApproved(action: suspend () -> Result<T>): Result<T> = try {
        currentCoroutineContext().ensureActive()
        checkReadable(verifiedPreferences())
        val result = runAction(action)
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        // 远端仍读不懂时新版本的标记保留下来，失败按需要更新应用报告
        if (error != null && !supported(verifiedPreferences())) {
            Result.failure(SyncProtocolUpgradeRequiredException(requiredMessage()).apply { initCause(error) })
        } else result
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun <T> runAction(action: suspend () -> Result<T>): Result<T> = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun verifiedPreferences(): Preferences = dataStore.updateData { it }

    private fun supported(preferences: Preferences): Boolean =
        storedProtocolVersion(preferences) <= CURRENT_PROTOCOL_VERSION

    private fun storedProtocolVersion(preferences: Preferences): Int = maxOf(
        preferences[ApprovedProtocolVersion] ?: BASELINE_PROTOCOL_VERSION,
        preferences[StartupRegistrationVersion] ?: BASELINE_PROTOCOL_VERSION,
        storedMigrationProtocolVersion(preferences),
        storedObservedProtocolVersion(preferences)
    )

    private fun checkReadable(preferences: Preferences) {
        storedProtocolVersion(preferences)
    }

    private fun targetProtocolVersion(preferences: Preferences, targetId: String): Int {
        // 先完整解析，其他目标的损坏记录也必须拒绝
        checkReadable(preferences)
        return maxOf(
            preferences[ApprovedProtocolVersion] ?: BASELINE_PROTOCOL_VERSION,
            preferences[StartupRegistrationVersion] ?: BASELINE_PROTOCOL_VERSION,
            targetMigrationRecords(preferences, targetId).maxOfOrNull { it.toVersion } ?: BASELINE_PROTOCOL_VERSION,
            preferences[observedKey(targetId)] ?: BASELINE_PROTOCOL_VERSION
        )
    }

    private fun ensureTargetSupported(preferences: Preferences, targetId: String) {
        if (targetProtocolVersion(preferences, targetId) > CURRENT_PROTOCOL_VERSION) {
            throw SyncProtocolUpgradeRequiredException(requiredMessage())
        }
    }

    // 本版本刚读懂了该目标的远端，新版本留下的全局标记和该目标的记录不再代表现状
    private fun reclaimFromNewerApp(preferences: MutablePreferences, targetId: String) {
        for (key in listOf(ApprovedProtocolVersion, StartupRegistrationVersion)) {
            if ((preferences[key] ?: BASELINE_PROTOCOL_VERSION) > CURRENT_PROTOCOL_VERSION) preferences[key] = BASELINE_PROTOCOL_VERSION
        }
        for (key in listOf(pendingKey(targetId), approvalKey(targetId))) {
            val record = preferences[key]?.let { decodeChallenge(targetId, it) } ?: continue
            if (record.toVersion > CURRENT_PROTOCOL_VERSION) preferences.remove(key)
        }
    }

    private fun targetMigrationRecords(preferences: Preferences, targetId: String): List<SyncProtocolUpgradeChallenge> =
        listOfNotNull(preferences[pendingKey(targetId)], preferences[approvalKey(targetId)]).map { decodeChallenge(targetId, it) }

    private fun storedMigrationProtocolVersion(preferences: Preferences): Int =
        migrationRecords(preferences).maxOfOrNull { it.toVersion } ?: BASELINE_PROTOCOL_VERSION

    private fun storedObservedProtocolVersion(preferences: Preferences): Int = preferences.asMap()
        .filterKeys { it.name.startsWith(ObservedProtocolPrefix) }.values
        .map { it as? Int ?: throw IOException("Invalid observed sync protocol") }
        .maxOrNull() ?: BASELINE_PROTOCOL_VERSION

    private fun ensureSupportedChallenge(challenge: SyncProtocolUpgradeChallenge) {
        val sources = when (challenge.toVersion) {
            BASELINE_PROTOCOL_VERSION -> listOf(LEGACY_PROTOCOL_VERSION, 3)
            CURRENT_PROTOCOL_VERSION -> listOf(LEGACY_PROTOCOL_VERSION, 3, BASELINE_PROTOCOL_VERSION)
            else -> emptyList()
        }
        if (challenge.fromVersion !in sources) {
            throw SyncProtocolUpgradeRequiredException(requiredMessage(), challenge)
        }
    }

    private fun observedVersion(preferences: Preferences, targetId: String): Int? =
        preferences[observedKey(targetId)] ?: targetId.takeIf { it in preferences[ObservedCurrentTargets].orEmpty() }?.let { 3 }

    private fun migrateObservedTargets(preferences: MutablePreferences) {
        for (target in preferences[ObservedCurrentTargets].orEmpty()) {
            require(target.matches(TargetHash)) { "Invalid observed sync target" }
            if (preferences[observedKey(target)] == null) preferences[observedKey(target)] = 3
        }
    }

    private fun migrationForTarget(preferences: Preferences, targetId: String): SyncProtocolUpgradeChallenge? =
        (preferences[pendingKey(targetId)] ?: preferences[approvalKey(targetId)])?.let { decodeChallenge(targetId, it) }

    private fun migrationRecords(preferences: Preferences): List<SyncProtocolUpgradeChallenge> = preferences.asMap()
        .filterKeys { it.name.startsWith(PendingPrefix) || it.name.startsWith(ApprovalPrefix) }
        .map { (key, value) ->
            val target = key.name.removePrefix(PendingPrefix).removePrefix(ApprovalPrefix)
            decodeChallenge(target, value as? String ?: throw IOException("Invalid sync upgrade state"))
        }

    private fun encodeChallenge(challenge: SyncProtocolUpgradeChallenge): String =
        "${challenge.fromVersion}:${challenge.toVersion}:${challenge.fingerprint}"

    private fun decodeChallenge(targetId: String, value: String): SyncProtocolUpgradeChallenge {
        if (value.matches(TargetHash)) return SyncProtocolUpgradeChallenge(targetId, value)
        val parts = value.split(':')
        if (parts.size != 3) throw IOException("Invalid sync upgrade state")
        val from = parts[0].toIntOrNull() ?: throw IOException("Invalid sync upgrade source version")
        val to = parts[1].toIntOrNull() ?: throw IOException("Invalid sync upgrade destination version")
        return SyncProtocolUpgradeChallenge(targetId, parts[2], from, to)
    }

    private fun startupTargets(preferences: Preferences): Set<String> =
        preferences[StartupLegacyTargets].orEmpty()

    private fun startupPromptTargets(preferences: Preferences): Set<String> = startupTargets(preferences) +
        preferences.asMap().keys.filter { it.name.startsWith(ApprovalPrefix) }
            .map { it.name.removePrefix(ApprovalPrefix) }
            // 基线之上的升级获准后由下一次同步自动完成，不再占用启动提示
            .filter { target -> targetMigrationRecords(preferences, target).any { it.fromVersion < BASELINE_PROTOCOL_VERSION } }

    private fun ensureSupported(preferences: Preferences) {
        if (!supported(preferences)) throw SyncProtocolUpgradeRequiredException(requiredMessage())
    }

    private fun pending(preferences: Preferences): List<SyncProtocolUpgradeChallenge> = preferences.asMap()
        .filterKeys { it.name.startsWith(PendingPrefix) }
        .map { (key, value) -> decodeChallenge(key.name.removePrefix(PendingPrefix),
            value as? String ?: throw IOException("Invalid sync upgrade state")) }
        .sortedBy { it.targetId }

    private fun pendingKey(targetId: String) = stringPreferencesKey("$PendingPrefix$targetId")
    private fun approvalKey(targetId: String) = stringPreferencesKey("$ApprovalPrefix$targetId")
    private fun observedKey(targetId: String) = intPreferencesKey("$ObservedProtocolPrefix$targetId")

    companion object {
        private const val TAG = "SyncProtocolUpgrade"
        /** 数据放得下时使用的协议，旧设备也能读取 */
        const val BASELINE_PROTOCOL_VERSION = 4
        /** 本版本能读写的最高协议 */
        const val CURRENT_PROTOCOL_VERSION = 5
        const val LEGACY_PROTOCOL_VERSION = 0
        private val ApprovedProtocolVersion = intPreferencesKey("approved_protocol_version")
        private val StartupRegistrationVersion = intPreferencesKey("startup_registration_version")
        private val StartupLegacyTargets = stringSetPreferencesKey("startup_legacy_targets")
        private val ObservedCurrentTargets = stringSetPreferencesKey("observed_current_targets")
        private val TargetHash = Regex("[0-9a-f]{64}")
        private const val PendingPrefix = "pending_legacy_"
        private const val ApprovalPrefix = "approved_legacy_"
        private const val ObservedProtocolPrefix = "observed_protocol_"

        /**
         * 升到当前协议只取决于其他设备是否都已更新，与远端这一刻的内容无关。
         *
         * 指纹用目标自身，其他设备在确认期间继续同步也不会让许可失效、反复弹出确认。
         */
        fun expansionChallenge(targetId: String, version: Int): SyncProtocolUpgradeChallenge =
            SyncProtocolUpgradeChallenge(targetId, targetId, version, CURRENT_PROTOCOL_VERSION)

        fun isUpToDate(version: Int): Boolean = version in BASELINE_PROTOCOL_VERSION..CURRENT_PROTOCOL_VERSION

        fun configuredTargetIds(context: Context): Set<String> =
            configuredTargetIds(SecureTokenStorage(context), WebDavStorage(context))

        internal fun configuredTargetIds(github: SecureTokenStorage, webDav: WebDavStorage): Set<String> = buildSet {
            // 降级的内存存储读不到已保存的地址，登记结果会被持久化，不能把它当成“未配置”
            if (!github.isPersistent || !webDav.isPersistent) throw SyncStorageUnavailableException()
            if (github.isConfigured()) {
                val configuration = github.snapshot()
                add(githubTargetHash(configuration.repoOwner, configuration.repoName))
            }
            if (webDav.isConfigured()) {
                val configuration = webDav.snapshot()
                add(webDavTargetHash(configuration.serverUrl, configuration.basePath, configuration.username))
            }
        }

        fun githubTargetHash(owner: String, repo: String): String = targetHash(
            listOf("github", owner.trim().lowercase(Locale.ROOT), repo.trim().lowercase(Locale.ROOT))
        )

        fun webDavTargetHash(serverUrl: String, basePath: String, username: String): String = targetHash(
            listOf("webdav", WebDavApiClient.buildRemoteFileUrl(serverUrl, basePath), username)
        )

        private fun targetHash(parts: List<String>): String = WebDavApiClient.calculateFingerprint(
            parts.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8)
        )

        private fun localizedRequiredMessage(context: Context): () -> String = {
            LanguageManager.applyLanguage(context).getString(CoreCommonR.string.sync_upgrade_required)
        }
    }
}
