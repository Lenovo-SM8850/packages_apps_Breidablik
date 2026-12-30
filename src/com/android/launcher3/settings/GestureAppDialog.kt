/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.ConstantItem
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.icons.cache.CacheLookupFlag
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.search.StringMatcherUtility
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.GestureApp
import java.util.Locale
import org.lineageos.internal.util.DeviceKeysConstants.Action
import org.lineageos.internal.util.KeyActions

/** Chooses the app that a home screen gesture opens, and only then stores its action. */
class GestureAppDialog : DialogFragment() {

    private class Row(val app: AppInfo, val serial: Long, val isPaused: Boolean)

    private val gestureKey: String
        get() = requireArguments().getString(ARG_KEY).orEmpty()

    private var rows: List<Row>? = null
    private var visibleRows: List<Row> = emptyList()
    private var query = ""
    private var chosen: GestureApp? = null
    private val adapter = RowAdapter()

    private var list: RecyclerView? = null
    private var noResults: TextView? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        chosen = getAppItem(gestureKey)?.let { GestureApp.decode(it.get(context)) }

        val builder = AlertDialog.Builder(context)
        val content =
            LayoutInflater.from(builder.context).inflate(R.layout.gesture_app_dialog, null)
        noResults = content.requireViewById(R.id.gesture_app_no_results)
        list =
            content.requireViewById<RecyclerView>(R.id.gesture_app_list).also {
                it.layoutManager = LinearLayoutManager(builder.context)
                it.adapter = adapter
                it.itemAnimator = null
            }
        content
            .requireViewById<EditText>(R.id.gesture_app_search)
            .addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence, start: Int, n: Int, to: Int) {}

                    override fun onTextChanged(s: CharSequence, start: Int, before: Int, n: Int) {}

                    override fun afterTextChanged(s: Editable) {
                        val text = s.toString().trim()
                        if (text == query) return
                        query = text
                        showRows()
                        list?.scrollToPosition(0)
                    }
                }
            )
        load(context.applicationContext)
        return builder
            .setTitle(KeyActions.getLabel(context, Action.LAUNCH_APP))
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .apply {
                window?.setSoftInputMode(SOFT_INPUT_STATE_HIDDEN or SOFT_INPUT_ADJUST_RESIZE)
            }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        list = null
        noResults = null
    }

    private fun load(context: Context) {
        MODEL_EXECUTOR.execute {
            val loaded = loadRows(context)
            MAIN_EXECUTOR.execute {
                if (list != null) {
                    rows = loaded
                    showRows()
                    val position = visibleRows.indexOfFirst(::isChosen)
                    if (position > 0) list?.scrollToPosition(position)
                }
            }
        }
    }

    private fun showRows() {
        val all = rows ?: return
        val text = query.lowercase(Locale.getDefault())
        val matcher = StringMatcherUtility.StringMatcher.getInstance()
        visibleRows =
            if (text.isEmpty()) all
            else {
                all.filter {
                    StringMatcherUtility.matches(text, it.app.title?.toString().orEmpty(), matcher)
                }
            }
        adapter.notifyDataSetChanged()
        noResults?.apply {
            isVisible = visibleRows.isEmpty()
            if (isVisible) this.text = context.getString(R.string.all_apps_no_search_results, query)
        }
    }

    private fun isChosen(row: Row) =
        row.app.componentName == chosen?.component && row.serial == chosen?.serial

    private fun choose(row: Row) {
        val component = row.app.componentName ?: return
        val action = getActionItem(gestureKey) ?: return
        val app = getAppItem(gestureKey) ?: return
        LauncherPrefs.get(requireContext())
            .put(
                app.to(GestureApp(component, row.serial).encode()),
                action.to(Action.LAUNCH_APP.value.toString()),
            )
        dismiss()
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = visibleRows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.folder_apps_row, parent, false)
            )

        override fun onBindViewHolder(holder: RowHolder, position: Int) =
            holder.bind(visibleRows[position])
    }

    private inner class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.requireViewById(R.id.folder_apps_row_icon)
        private val name: TextView = view.requireViewById(R.id.folder_apps_row_name)
        private val check: CheckBox = view.requireViewById(R.id.folder_apps_row_check)

        init {
            view.requireViewById<View>(R.id.folder_apps_row_folder).isVisible = false
            check.isChecked = true
            view.setOnClickListener {
                visibleRows.getOrNull(bindingAdapterPosition)?.let { row -> choose(row) }
            }
        }

        fun bind(row: Row) {
            icon.setImageDrawable(row.app.newIcon(itemView.context))
            name.text = row.app.title
            name.alpha = if (row.isPaused) DISABLED_ALPHA else 1f
            check.isVisible = isChosen(row)
            itemView.isSelected = isChosen(row)
            itemView.isEnabled = !row.isPaused
            // The description of an app tells work apps and clones apart.
            itemView.contentDescription =
                row.app.contentDescription?.takeUnless { it.isEmpty() } ?: row.app.title
        }
    }

    companion object {
        const val TAG = "GestureAppDialog"
        private const val ARG_KEY = "key"
        private const val DISABLED_ALPHA = 0.38f

        /** Creates the dialog for the gesture whose action is stored with [gestureKey]. */
        @JvmStatic
        fun create(gestureKey: String) =
            GestureAppDialog().apply {
                arguments = Bundle().apply { putString(ARG_KEY, gestureKey) }
            }

        private fun getActionItem(gestureKey: String): ConstantItem<String>? =
            listOf(
                    LauncherPrefs.SWIPE_DOWN_ACTION,
                    LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION,
                    LauncherPrefs.HOME_BUTTON_ACTION,
                )
                .find { it.sharedPrefKey == gestureKey }

        /** Where the app of a gesture is stored. Null if [gestureKey] has no app. */
        @JvmStatic
        fun getAppItem(gestureKey: String): ConstantItem<String>? =
            when (gestureKey) {
                LauncherPrefs.SWIPE_DOWN_ACTION.sharedPrefKey -> LauncherPrefs.SWIPE_DOWN_APP
                LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION.sharedPrefKey ->
                    LauncherPrefs.TWO_FINGER_DOUBLE_TAP_APP
                LauncherPrefs.HOME_BUTTON_ACTION.sharedPrefKey -> LauncherPrefs.HOME_BUTTON_APP
                else -> null
            }

        /** Like the folders, this leaves out the private space. */
        private fun loadRows(context: Context): List<Row> {
            val launcherApps = context.getSystemService(LauncherApps::class.java)!!
            val iconCache = LauncherAppState.getInstance(context).iconCache
            val hiddenApps = HiddenApps.INSTANCE.get(context)
            val users = UserCache.INSTANCE.get(context).userManagerState
            val rows = mutableListOf<Row>()
            for (user in users.userProfiles) {
                val userInfo = users.getUserInfo(user)
                if (userInfo.isPrivate) continue
                val isPaused = users.isUserQuiet(user)
                for (activity in launcherApps.getActivityList(null, user)) {
                    if (hiddenApps.isHidden(activity.componentName.packageName, user)) continue
                    val app = AppInfo(context, activity, user)
                    iconCache.getTitleAndIcon(app, activity, CacheLookupFlag.DEFAULT_LOOKUP_FLAG)
                    rows.add(Row(app, userInfo.userSerial, isPaused))
                }
            }
            // Without preparation this sorts by name.
            val order = AppInfoComparator(context)
            return rows.sortedWith { a, b -> order.compare(a.app, b.app) }
        }
    }
}
