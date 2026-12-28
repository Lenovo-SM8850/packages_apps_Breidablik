/*
 * SPDX-FileCopyrightText: Evolution X
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.view.View
import android.view.ViewGroup
import android.widget.ListAdapter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.preference.ListPreference
import androidx.preference.ListPreferenceDialogFragmentCompat
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R

/** Chooses the order of the app drawer while the apps cannot be sorted by color. */
class AppSortDialog : ListPreferenceDialogFragmentCompat() {

    init {
        arguments = bundleOf(ARG_KEY to LauncherPrefs.APP_DRAWER_SORT_MODE.sharedPrefKey)
    }

    override fun onStart() {
        super.onStart()
        val list = (requireDialog() as AlertDialog).listView
        val adapter = list.adapter
        if (adapter is SortAdapter) return
        val chosen = list.checkedItemPosition
        val color = (preference as ListPreference).findIndexOfValue(SORT_BY_COLOR)
        // This clears what is checked.
        list.adapter = SortAdapter(adapter, color)
        if (chosen >= 0) list.setItemChecked(chosen, true)
    }

    private class SortAdapter(private val rows: ListAdapter, private val disabled: Int) :
        ListAdapter by rows {

        override fun areAllItemsEnabled() = false

        override fun isEnabled(position: Int) = position != disabled

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = rows.getView(position, convertView, parent)
            view.isEnabled = isEnabled(position)
            view.alpha = if (view.isEnabled) 1f else DISABLED_ALPHA
            if (!view.isEnabled) {
                view.findViewById<TextView>(android.R.id.text1)?.apply {
                    val reason = context.getString(R.string.app_drawer_sort_color_unavailable)
                    text = "$text\n$reason"
                }
            }
            return view
        }
    }

    companion object {
        const val TAG = "AppSortDialog"
        const val SORT_BY_COLOR = "color"
        private const val DISABLED_ALPHA = 0.38f
    }
}
