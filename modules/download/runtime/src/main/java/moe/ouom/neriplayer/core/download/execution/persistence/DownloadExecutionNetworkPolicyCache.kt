package moe.ouom.neriplayer.core.download.execution.persistence

import java.util.concurrent.ConcurrentHashMap

internal class DownloadExecutionNetworkPolicyCache {
    data class CachedNetworkPolicy(
        val requiresWifiNetwork: Boolean,
        val updatedAtMs: Long
    )

    private val policies = ConcurrentHashMap<String, CachedNetworkPolicy>()

    fun get(operationId: String): Boolean? = policies[operationId]?.requiresWifiNetwork

    fun put(operationId: String, requiresWifiNetwork: Boolean, updatedAtMs: Long) {
        if (operationId.isNotBlank()) {
            putPersisted(operationId, CachedNetworkPolicy(requiresWifiNetwork, updatedAtMs))
        }
    }

    fun putPersisted(operationId: String, policy: CachedNetworkPolicy) {
        policies.compute(operationId) { _, current ->
            if (current == null || policy.updatedAtMs >= current.updatedAtMs) policy else current
        }
    }

    fun clear() = policies.clear()

    fun remove(operationId: String) {
        policies.remove(operationId)
    }
}
