/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.android.settingslib.widget.theme.R as ThemeR

/** An entry of the first settings page, which is marked while its page is open beside it. */
class PagePreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {

    var isPageOpen = false
        set(value) {
            if (field != value) {
                field = value
                notifyChanged()
            }
        }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.isSelected = isPageOpen
        // The background itself is set by the list and depends on the place in the group.
        holder.itemView.backgroundTintList =
            if (isPageOpen) {
                context.getColorStateList(ThemeR.color.settingslib_materialColorSecondaryContainer)
            } else {
                null
            }
    }
}
