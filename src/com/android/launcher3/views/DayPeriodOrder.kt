/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.views

import android.text.format.DateFormat
import java.text.DateFormatSymbols
import java.util.Locale

/** Corrects times of card providers that put AM or PM last in every language. */
object DayPeriodOrder {

    private val QUOTED = Regex("'[^']*'")

    /** Returns [text] with AM and PM before the time, if [locale] writes them there. */
    @JvmStatic
    fun fix(text: String, locale: Locale): String {
        val pattern = DateFormat.getBestDateTimePattern(locale, "hma").replace(QUOTED, "")
        val periodIndex = pattern.indexOfFirst { it == 'a' || it == 'b' || it == 'B' }
        val hourIndex = pattern.indexOfFirst { it == 'h' || it == 'K' }
        if (periodIndex < 0 || hourIndex < periodIndex) return text
        val periods =
            DateFormatSymbols.getInstance(locale)
                .amPmStrings
                .filter { it.isNotEmpty() }
                .joinToString("|") { Regex.escape(it) }
        if (periods.isEmpty()) return text
        val space = if (pattern[hourIndex - 1].isLetter()) "" else " "
        // One AM or PM for both ends of a range belongs before the start.
        val range =
            Regex(
                """(?<!\d)0?(\d{1,2}:\d{2})\s*([-–])\s*0?(\d{1,2}:\d{2})[\s\u00A0\u202F]*($periods)"""
            )
        val time = Regex("""(?<!\d)0?(\d{1,2}:\d{2})[\s\u00A0\u202F]*($periods)""")
        if (!time.containsMatchIn(text)) return text
        return time
            .replace(
                range.replace(text) {
                    val (start, dash, end, period) = it.destructured
                    "$period$space$start $dash $end"
                }
            ) {
                it.groupValues[2] + space + it.groupValues[1]
            }
            .replace(Regex("""(\d)\s*([-–])\s*(?=$periods)"""), "$1 $2 ")
    }
}
