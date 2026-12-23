package moe.ouom.neriplayer.ui.screen.mod.trace

import android.content.res.Resources
import androidx.annotation.StringRes
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceKind
import moe.ouom.neriplayer.mod.trace.TraceProblem
import moe.ouom.neriplayer.mod.trace.TraceResult
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText

/** 把一条记录说成一句平常话。[manual] 是接口大全，读好之前是空的；[platforms] 是平台标识对应的名字 */
internal class ModTraceText(
    private val resources: Resources,
    private val mod: InstalledMod,
    private val manual: ApiManual?,
    private val platforms: Map<String, String>
) {
    private val locale: Locale = resources.configuration.locales[0]
    private val clock = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
    private val exactClock = DateFormat.getTimeInstance(DateFormat.MEDIUM, locale)
    private val calendar = DateFormat.getDateInstance(DateFormat.LONG, locale)

    // ---------- 做了什么 ----------

    fun title(entry: TraceEntry): String = when (entry.name) {
        ModTraces.GRANTED -> text(CoreCommonR.string.mod_trace_granted_of, permission(entry.permission).orEmpty())
        ModTraces.REVOKED -> text(CoreCommonR.string.mod_trace_revoked_of, permission(entry.permission).orEmpty())
        else -> called(entry) ?: known(entry) ?: about(entry.name)?.let { if (entry.kind == TraceKind.Event) told(it) else it }
            ?: permission(entry.permission) ?: text(CoreCommonR.string.mod_trace_other)
    }

    /** 模组自己起过名字的：菜单、按钮和定时任务 */
    private fun called(entry: TraceEntry): String? {
        if (entry.kind != TraceKind.Call) return null
        val id = entry.name.substringAfter('.')
        return when (entry.name.substringBefore('.')) {
            "menu" -> text(CoreCommonR.string.mod_trace_menu_of, mod.contributions.menu.firstOrNull { it.id == id }?.title ?: id)
            "button" -> text(CoreCommonR.string.mod_trace_button_of, mod.manifest.settings.firstOrNull { it.key == id }?.let(ModSetting::title) ?: id)
            "task" -> text(CoreCommonR.string.mod_trace_task_of, id)
            "lx" -> text(CoreCommonR.string.mod_trace_source)
            "source" -> if (entry.name in MOD_TRACE_TITLES) null else text(
                if (id.startsWith("login")) CoreCommonR.string.mod_trace_source_login else CoreCommonR.string.mod_trace_source
            )
            else -> null
        }
    }

    private fun known(entry: TraceEntry): String? {
        val title = MOD_TRACE_UNDONE[entry.name]?.takeIf { entry.on == false } ?: MOD_TRACE_TITLES[entry.name] ?: return null
        val subject = entry.subject
        return if (subject == null || title.named == null) text(title.plain) else text(title.named, subject)
    }

    /** 接口大全里的说明只取第一小句，后面讲的是怎么写 */
    private fun about(name: String): String? {
        val topic = manual?.find(name) ?: manual?.find("neri." + (MOD_TRACE_MANUAL_NAMES[name] ?: name)) ?: return null
        return topic.about.substringBefore(". ").split(CLAUSE_END).first().trim().ifEmpty { null }
    }

    private fun told(what: String) = text(CoreCommonR.string.mod_trace_event_of, what.replaceFirstChar { it.lowercase(locale) })

    /** 起因只存了名字，歌名这些看它自己那一条 */
    private fun cause(name: String): String = title(TraceEntry(TraceKind.Call, name))

    private fun permission(id: String?): String? = id?.let(ModPermission::find)?.let { text(modPermissionText(it).title) }

    // ---------- 什么时候，多少，多久 ----------

    /** 标题下面的一行 */
    fun detail(entry: TraceEntry): String = listOfNotNull(
        time(entry, clock),
        entry.subject?.takeUnless { it in title(entry) },
        entry.place?.let(::platform),
        songs(entry),
        took(entry.micros).takeIf { entry.count == 1 && entry.micros >= MIN_SHOWN_MICROS },
        entry.cause?.let { text(CoreCommonR.string.mod_trace_cause, cause(it)) }
    ).joinToString(" · ")

    private fun songs(entry: TraceEntry): String? =
        if (entry.items == 0 || entry.kind == TraceKind.App) null else text(CoreCommonR.string.mod_trace_song_count, entry.items)

    private fun platform(id: String): String = platforms[id] ?: id

    private fun time(entry: TraceEntry, format: DateFormat): String {
        val since = format.format(Date(entry.since))
        val until = format.format(Date(entry.until))
        return if (since == until) since else "$since – $until"
    }

    private fun took(micros: Long): String = when {
        micros < MICROS_PER_MILLI -> text(CoreCommonR.string.mod_trace_instant)
        micros < MICROS_PER_SECOND -> text(CoreCommonR.string.mod_trace_millis, "${micros / MICROS_PER_MILLI}")
        else -> text(CoreCommonR.string.mod_trace_seconds, String.format(locale, "%.1f", micros / MICROS_PER_SECOND.toFloat()))
    }

    // ---------- 结果 ----------

    /** 顺利做完的不用说 */
    fun result(entry: TraceEntry): String? = when (entry.result) {
        TraceResult.Done -> null
        TraceResult.Refused -> text(CoreCommonR.string.mod_trace_refused)
        TraceResult.Failed -> text(CoreCommonR.string.mod_trace_failed)
        TraceResult.Cancelled -> text(CoreCommonR.string.mod_trace_cancelled)
    }

    fun problem(entry: TraceEntry): String? {
        val problem = entry.problem ?: return if (entry.result != TraceResult.Refused) null
        else text(CoreCommonR.string.mod_trace_problem_permission, permission(entry.permission) ?: entry.permission.orEmpty())
        val detail = problem.substringAfter(':', "")
        return when (problem.substringBefore(':')) {
            TraceProblem.STATUS -> text(CoreCommonR.string.mod_trace_problem_status, detail)
            TraceProblem.SCRIPT -> if (detail.isEmpty()) text(CoreCommonR.string.mod_trace_problem_script)
            else text(CoreCommonR.string.mod_trace_problem_script_line, detail)
            else -> PROBLEMS[problem]?.let(::text) ?: problem
        }
    }

    // ---------- 点开以后 ----------

    fun fields(entry: TraceEntry): List<Pair<Int, String>> = buildList {
        add(CoreCommonR.string.mod_trace_label_time to time(entry, exactClock))
        if (entry.kind != TraceKind.App && entry.kind != TraceKind.Host) {
            val outcome = result(entry) ?: text(CoreCommonR.string.mod_trace_done)
            add(CoreCommonR.string.mod_trace_label_result to listOfNotNull(outcome, problem(entry)).joinToString(" · "))
            if (entry.micros > 0) add(CoreCommonR.string.mod_trace_label_took to duration(entry))
        }
        entry.place?.let { add(CoreCommonR.string.mod_trace_label_platform to platform(it)) }
        permission(entry.permission)?.let { add(CoreCommonR.string.mod_trace_label_permission to it) }
        entry.cause?.let { add(CoreCommonR.string.mod_trace_label_cause to cause(it)) }
        add(CoreCommonR.string.mod_trace_label_name to entry.name)
    }

    private fun duration(entry: TraceEntry): String =
        if (entry.count == 1) took(entry.micros)
        else text(CoreCommonR.string.mod_trace_average, took(entry.micros / entry.count), took(entry.micros))

    fun day(time: Long): String {
        val today = Calendar.getInstance()
        val day = Calendar.getInstance().apply { timeInMillis = time }
        if (day.sameDay(today)) return text(CoreCommonR.string.mod_trace_today)
        today.add(Calendar.DAY_OF_YEAR, -1)
        return if (day.sameDay(today)) text(CoreCommonR.string.mod_trace_yesterday) else calendar.format(Date(time))
    }

    private fun Calendar.sameDay(other: Calendar) =
        get(Calendar.YEAR) == other.get(Calendar.YEAR) && get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)

    /** 搜索时看得见的字都算，技术名称也算 */
    fun matches(entry: TraceEntry, query: String): Boolean = query.isBlank() ||
        listOfNotNull(title(entry), detail(entry), problem(entry), entry.name, permission(entry.permission))
            .any { it.contains(query.trim(), ignoreCase = true) }

    /** 复制和分享用的文字，和屏幕上看到的一样，再加上技术名称 */
    fun share(entries: List<TraceEntry>): String = buildString {
        appendLine("${mod.manifest.name} ${mod.manifest.version} · ${text(CoreCommonR.string.mod_trace)}")
        var shown = ""
        for (entry in entries) {
            val day = day(entry.until)
            if (day != shown) append('\n').appendLine(day)
            shown = day
            val count = if (entry.count > 1) "×${entry.count}" else null
            appendLine(listOfNotNull(title(entry), count, result(entry), problem(entry), detail(entry), entry.name).joinToString(" | "))
        }
    }

    fun text(@StringRes id: Int, vararg values: Any): String = if (values.isEmpty()) resources.getString(id) else resources.getString(id, *values)

    private companion object {
        val CLAUSE_END = Regex("[，。：；（,:;(]")
        const val MICROS_PER_MILLI = 1_000L
        const val MICROS_PER_SECOND = 1_000_000L

        /** 几毫秒的都一样快，一列数字反而看不出哪个慢 */
        const val MIN_SHOWN_MICROS = 100 * MICROS_PER_MILLI
        val PROBLEMS = mapOf(
            TraceProblem.TIMEOUT to CoreCommonR.string.mod_trace_problem_timeout,
            TraceProblem.HOST to CoreCommonR.string.mod_trace_problem_host,
            TraceProblem.CONNECT to CoreCommonR.string.mod_trace_problem_connect,
            TraceProblem.SECURE to CoreCommonR.string.mod_trace_problem_secure,
            TraceProblem.ARGUMENTS to CoreCommonR.string.mod_trace_problem_arguments,
            TraceProblem.DECLINED to CoreCommonR.string.mod_trace_problem_declined,
            TraceProblem.UNASKED to CoreCommonR.string.mod_trace_problem_unasked,
            TraceProblem.OUTSIDE to CoreCommonR.string.mod_trace_problem_outside
        )
    }
}
