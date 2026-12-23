package moe.ouom.neriplayer.mod.manifest

/** 清单里 `@permission network` 后面的一条主机规则：`api.example.com`、`*.example.com`、`host:端口` 或 `*` */
class NetworkRule private constructor(val pattern: String, private val host: String, private val port: Int?) {
    val matchesEverything: Boolean get() = pattern == ANY

    fun matches(host: String, port: Int): Boolean {
        if (matchesEverything) return true
        if (this.port != null && this.port != port) return false
        val candidate = host.lowercase().trimEnd('.')
        return if (this.host.startsWith(WILDCARD_PREFIX)) {
            candidate.endsWith(this.host.drop(1))
        } else {
            candidate == this.host
        }
    }

    override fun equals(other: Any?): Boolean = other is NetworkRule && other.pattern == pattern
    override fun hashCode(): Int = pattern.hashCode()
    override fun toString(): String = pattern

    companion object {
        const val ANY = "*"
        private const val WILDCARD_PREFIX = "*."
        private const val MAX_PORT = 65_535
        private val label = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")

        fun parse(text: String): NetworkRule? {
            val pattern = text.trim().lowercase()
            if (pattern == ANY) return NetworkRule(ANY, ANY, null)
            val host = pattern.substringBeforeLast(':')
            val port = if (':' in pattern) readPort(pattern.substringAfterLast(':')) ?: return null else null
            return if (isHost(host)) NetworkRule(pattern, host, port) else null
        }

        private fun readPort(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..MAX_PORT }

        private fun isHost(host: String): Boolean {
            val labels = host.removePrefix(WILDCARD_PREFIX).split('.')
            // "*.com" 等于放行整个顶级域，要全网访问就该直接写 "*" 让用户看清楚
            if (host.startsWith(WILDCARD_PREFIX) && labels.size < 2) return false
            return labels.all(label::matches)
        }
    }
}
