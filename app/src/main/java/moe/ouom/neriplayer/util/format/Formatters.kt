package moe.ouom.neriplayer.util.format

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.util/Formatters
 * Created: 2025/8/10
 */

import android.annotation.SuppressLint
import android.content.Context
import android.icu.math.BigDecimal
import android.icu.text.CompactDecimalFormat
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 各语言自己的缩写：1.2万、1.2K、1,2 Mio. */
fun formatPlayCount(context: Context, count: Long): String =
    CompactCount.format(context.resources.configuration.locales[0], count)

/** 建一个格式对象要读一批地区数据，列表里每行都用，按语言留着 */
private object CompactCount {
    private var locale: Locale? = null
    private var formatter: CompactDecimalFormat? = null

    @Synchronized
    fun format(locale: Locale, count: Long): String {
        val current = formatter?.takeIf { this.locale == locale } ?: create(locale)
        return current.format(count)
    }

    private fun create(locale: Locale): CompactDecimalFormat =
        CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).also {
            it.maximumFractionDigits = 1
            // 截断而不是进位，免得 9999 显示成“1万”
            it.roundingMode = BigDecimal.ROUND_DOWN
            this.locale = locale
            formatter = it
        }
}

@SuppressLint("DefaultLocale")
fun formatDuration(millis: Long): String {
    val minutes = TimeUnit.MILLISECONDS.toMinutes(millis)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) -
            TimeUnit.MINUTES.toSeconds(minutes)
    return String.format("%02d:%02d", minutes, seconds)
}

/** 按界面语言的习惯排年月日 */
fun formatDate(timestamp: Long): String = formatLocalized(timestamp, "yMMdd")

/** 年月日加时间，12 还是 24 小时制跟系统走 */
fun formatDateTime(context: Context, timestamp: Long): String =
    formatLocalized(timestamp, if (DateFormat.is24HourFormat(context)) "yMMddHm" else "yMMddhm")

private fun formatLocalized(timestamp: Long, skeleton: String): String {
    val locale = Locale.getDefault()
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(timestamp))
}
