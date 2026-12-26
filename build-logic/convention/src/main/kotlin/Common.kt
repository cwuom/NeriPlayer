import org.gradle.api.Project
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

object Common {
    fun getBuildVersionCode(buildTimestamp: String? = null): Int {
        val buildDate = buildTimestamp?.let { value ->
            val timestamp = value.toLongOrNull()?.takeIf { it > 0L }
                ?: throw IllegalArgumentException("buildTimestamp must be positive epoch milliseconds")
            Date(timestamp)
        } ?: Date()
        val appVerCode: Int by lazy {
            val versionCode = SimpleDateFormat("yyMMddHH", Locale.ENGLISH).format(buildDate)
            versionCode.toInt()
        }
        return appVerCode
    }

    private fun getCurrentDate(project: Project): String {
        val override = project.findProperty("buildVersionTimestamp") as String?
        if (!override.isNullOrBlank()) {
            return override
        }

        return versionDate(Date())
    }

    private fun versionDate(date: Date): String {
        val sdf = SimpleDateFormat("MMddHHmm", Locale.ENGLISH)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Taipei")
        return sdf.format(date)
    }


    private fun getShortGitRevision(): String {
        val command = "git rev-parse --short HEAD"
        val processBuilder = ProcessBuilder(*command.split(" ").toTypedArray())
        val process = processBuilder.start()

        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()

        return if (exitCode == 0) {
            output.trim()
        } else {
            "no_commit"
        }
    }

    fun getBuildVersionName(project: Project): String {
        return "${getShortGitRevision()}.${getCurrentDate(project)}"
    }

    /** 本地调试包的编号，每小时才换一次；每次都换的话，什么都没改也要重新编译整个 App */
    data class LocalIdentity(val uuid: UUID, val timestamp: Long, val versionName: String)

    fun localIdentity(now: Long = System.currentTimeMillis(), revision: String = getShortGitRevision()): LocalIdentity {
        val hour = now - now % MILLIS_PER_HOUR
        val versionName = "$revision.${versionDate(Date(hour))}"
        return LocalIdentity(UUID.nameUUIDFromBytes(versionName.toByteArray()), hour, versionName)
    }

    private const val MILLIS_PER_HOUR = 3_600_000L
}

