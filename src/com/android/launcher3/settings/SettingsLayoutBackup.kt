/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.settings

import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.InputFilter
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.android.launcher3.R
import com.android.launcher3.model.BackupError
import com.android.launcher3.model.BackupKind
import com.android.launcher3.model.LayoutBackup
import com.android.launcher3.model.LayoutBackupManager
import com.android.launcher3.model.LayoutManifest
import com.android.launcher3.model.RestorePreview
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import java.io.IOException
import java.util.concurrent.Executor

/** Saves the home screen layout, and puts a saved one back. */
class SettingsLayoutBackup : SettingsCategoryActivity() {

    override fun getSettingsFragmentName(): String = getString(R.string.layout_backup_fragment_name)

    class LayoutBackupFragment : CategorySettingsFragment() {
        private lateinit var list: PreferenceCategory
        private var exportId: String? = null
        private var isFull = false

        private val importFile =
            registerForActivityResult(OpenDocument()) { uri -> if (uri != null) importFrom(uri) }
        private val exportFile =
            registerForActivityResult(CreateDocument(MIME_TYPE)) { uri ->
                val id = exportId
                exportId = null
                if (uri != null && id != null) exportTo(id, uri)
            }

        override fun getPreferencesXmlResId(): Int = R.xml.launcher_layout_backup_preferences

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            super.onCreatePreferences(savedInstanceState, rootKey)
            exportId = savedInstanceState?.getString(STATE_EXPORT)
            // Added here because the page removes a category that has no rows yet.
            list =
                PreferenceCategory(requireContext()).apply {
                    key = KEY_LIST
                    setTitle(R.string.layout_backup_list_title)
                    isPersistent = false
                }
            preferenceScreen.addPreference(list)
            findPreference<Preference>(KEY_CREATE)?.setOnPreferenceClickListener {
                show(BackupDialog.NAME, null)
                true
            }
            findPreference<Preference>(KEY_IMPORT)?.setOnPreferenceClickListener {
                importFile.launch(arrayOf("*/*"))
                true
            }
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putString(STATE_EXPORT, exportId)
        }

        override fun onStart() {
            super.onStart()
            shown = this
            updateEnabled()
            refresh()
        }

        override fun onDestroy() {
            super.onDestroy()
            if (shown === this) shown = null
        }

        private fun refresh() {
            LayoutBackupManager.run(
                requireContext(),
                THREAD_POOL_EXECUTOR,
                { it.list() },
                { backups, error ->
                    if (isAdded) {
                        if (backups != null) showList(backups)
                        else error?.let { toast(requireContext(), message(it)) }
                    }
                },
            )
        }

        private fun showList(backups: List<LayoutBackup>) {
            SettingsRows.onBackupsListed(backups)
            isFull =
                backups.count { it.manifest?.kind == BackupKind.MANUAL } >=
                    LayoutBackupManager.MAX_MANUAL
            list.removeAll()
            if (backups.isEmpty()) {
                list.addPreference(
                    Preference(requireContext()).apply {
                        setTitle(R.string.layout_backup_empty)
                        isPersistent = false
                        isSelectable = false
                    }
                )
            }
            for (backup in backups) {
                list.addPreference(
                    Preference(requireContext()).apply {
                        key = backup.id
                        isPersistent = false
                        isSingleLineTitle = true
                        title = title(context, backup)
                        summary = backup.manifest?.let { summary(context, it) }
                        setOnPreferenceClickListener {
                            show(BackupDialog.ACTIONS, backup)
                            true
                        }
                    }
                )
            }
            updateEnabled()
        }

        private fun updateEnabled() {
            for (i in 0 until preferenceScreen.preferenceCount) {
                preferenceScreen.getPreference(i).isEnabled = !isWorking
            }
            for (key in listOf(KEY_CREATE, KEY_IMPORT)) {
                findPreference<Preference>(key)?.apply {
                    isEnabled = !isWorking && !isFull
                    summary = if (isFull) message(BackupError.TOO_MANY) else null
                }
            }
        }

        private fun show(kind: String, backup: LayoutBackup?, message: String? = null) {
            // A result can come after the page was left.
            if (childFragmentManager.isStateSaved) return
            BackupDialog()
                .apply {
                    arguments =
                        bundleOf(
                            BackupDialog.KIND to kind,
                            BackupDialog.ID to backup?.id,
                            BackupDialog.TITLE to
                                backup?.let {
                                    title(this@LayoutBackupFragment.requireContext(), it)
                                },
                            BackupDialog.FILE_NAME to
                                backup?.manifest?.let {
                                    fileName(this@LayoutBackupFragment.requireContext(), it)
                                },
                            BackupDialog.USABLE to (backup?.manifest != null),
                            BackupDialog.MESSAGE to message,
                        )
                }
                .show(childFragmentManager, null)
        }

        fun create(name: String) = work(MODEL_EXECUTOR, { it.create(name) })

        private fun importFrom(uri: Uri) {
            val resolver = requireContext().applicationContext.contentResolver
            work(
                THREAD_POOL_EXECUTOR,
                { manager ->
                    val input = resolver.openInputStream(uri) ?: throw IOException("No content")
                    input.use { manager.importFrom(it, fileName(resolver, uri)) }
                },
            )
        }

        fun export(id: String, fileName: String) {
            exportId = id
            exportFile.launch(fileName.replace(Regex("[\\\\/:*?\"<>|]"), "-") + FILE_EXTENSION)
        }

        private fun exportTo(id: String, uri: Uri) {
            val app = requireContext().applicationContext
            work(
                THREAD_POOL_EXECUTOR,
                { manager ->
                    try {
                        val out =
                            app.contentResolver.openOutputStream(uri, "wt")
                                ?: throw IOException("No file")
                        out.use { manager.export(id, it) }
                    } catch (e: Exception) {
                        // Do not leave a part of a backup that looks like a whole one.
                        runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
                        throw e
                    }
                },
            ) { hidden ->
                toast(
                    app,
                    app.getString(
                        if (hidden > 0) R.string.layout_backup_exported_without_hidden
                        else R.string.layout_backup_exported
                    ),
                )
            }
        }

        fun delete(id: String) = work(THREAD_POOL_EXECUTOR, { it.delete(id) })

        fun prepareRestore(id: String) =
            work(THREAD_POOL_EXECUTOR, { it.preview(id) }) { preview ->
                shown?.let { page ->
                    page.show(
                        BackupDialog.RESTORE,
                        LayoutBackup(id, preview.manifest, 0),
                        restoreMessage(page.requireContext(), preview),
                    )
                }
            }

        /** Ends the process if it succeeds. */
        fun restore(id: String) = work(MODEL_EXECUTOR, { it.restore(id) })

        /** Runs one task at a time, also when the page is created again meanwhile. */
        private fun <T : Any> work(
            executor: Executor,
            task: (LayoutBackupManager) -> T,
            done: (T) -> Unit = {},
        ) {
            if (isWorking) return
            isWorking = true
            updateEnabled()
            val app = requireContext().applicationContext
            LayoutBackupManager.run(
                app,
                executor,
                { task(it) },
                { result, error ->
                    isWorking = false
                    if (error != null) toast(app, message(app, error))
                    else if (result != null) done(result)
                    shown
                        ?.takeIf { it.isAdded }
                        ?.let {
                            it.updateEnabled()
                            it.refresh()
                        }
                },
            )
        }

        private fun message(error: BackupError) = message(requireContext(), error)
    }

    /** The name of a new backup, what to do with one, or a confirmation. */
    class BackupDialog : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val args = requireArguments()
            val page = requireParentFragment() as LayoutBackupFragment
            val id = args.getString(ID).orEmpty()
            val title = args.getString(TITLE).orEmpty()
            val builder = AlertDialog.Builder(requireContext())
            when (args.getString(KIND)) {
                NAME -> return createNameDialog(builder, page)
                ACTIONS -> {
                    val actions = buildList {
                        if (args.getBoolean(USABLE)) {
                            add(R.string.layout_backup_restore to { page.prepareRestore(id) })
                            val fileName = args.getString(FILE_NAME).orEmpty()
                            add(R.string.layout_backup_export to { page.export(id, fileName) })
                        }
                        add(
                            R.string.layout_backup_delete to
                                {
                                    BackupDialog()
                                        .apply {
                                            arguments =
                                                Bundle(args).apply { putString(KIND, DELETE) }
                                        }
                                        .show(page.childFragmentManager, null)
                                }
                        )
                    }
                    builder.setTitle(title).setItems(
                        actions.map { getText(it.first) }.toTypedArray()
                    ) { _, which ->
                        actions[which].second()
                    }
                }
                DELETE ->
                    builder
                        .setTitle(R.string.layout_backup_delete_title)
                        .setMessage(title)
                        .setPositiveButton(R.string.layout_backup_delete) { _, _ ->
                            page.delete(id)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                RESTORE ->
                    builder
                        .setTitle(title)
                        .setMessage(args.getString(MESSAGE))
                        .setPositiveButton(R.string.layout_backup_restore) { _, _ ->
                            page.restore(id)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
            }
            return builder.create()
        }

        private fun createNameDialog(
            builder: AlertDialog.Builder,
            page: LayoutBackupFragment,
        ): Dialog {
            val content =
                LayoutInflater.from(builder.context)
                    .inflate(R.layout.layout_backup_name_dialog, null)
            val edit = content.requireViewById<EditText>(android.R.id.edit)
            edit.filters = arrayOf(InputFilter.LengthFilter(LayoutBackupManager.MAX_NAME_LENGTH))
            edit.setText(formatTime(builder.context, System.currentTimeMillis()))
            val dialog =
                builder
                    .setTitle(R.string.layout_backup_create)
                    .setView(content)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        page.create(edit.text.toString())
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
            fun update() {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = edit.text.isNotBlank()
            }
            edit.doAfterTextChanged { update() }
            dialog.setOnShowListener { update() }
            return dialog
        }

        companion object {
            const val KIND = "kind"
            const val ID = "id"
            const val TITLE = "title"
            const val FILE_NAME = "file_name"
            const val USABLE = "usable"
            const val MESSAGE = "message"
            const val NAME = "name"
            const val ACTIONS = "actions"
            const val DELETE = "delete"
            const val RESTORE = "restore"
        }
    }

    private companion object {
        const val KEY_CREATE = "layout_backup_create"
        const val KEY_IMPORT = "layout_backup_import"
        const val KEY_LIST = "layout_backup_list"
        const val STATE_EXPORT = "layout_backup_export_id"
        const val MIME_TYPE = "application/octet-stream"
        const val FILE_EXTENSION = ".homebackup"

        // Only used on the main thread.
        var isWorking = false
        var shown: LayoutBackupFragment? = null

        fun title(context: Context, backup: LayoutBackup): String =
            backup.manifest?.let { title(context, it) }
                ?: context.getString(R.string.layout_backup_error_damaged)

        private fun title(context: Context, manifest: LayoutManifest): String =
            when (manifest.kind) {
                BackupKind.AUTOMATIC -> context.getString(R.string.layout_backup_auto_name)
                BackupKind.SAFETY -> context.getString(R.string.layout_backup_safety_name)
                BackupKind.GRID_CHANGE -> context.getString(R.string.layout_backup_grid_name)
                BackupKind.MANUAL -> manifest.name.ifEmpty { formatTime(context, manifest.time) }
            }

        /** Has the time, as all automatic backups have the same title. */
        fun fileName(context: Context, manifest: LayoutManifest): String {
            val title = title(context, manifest)
            return if (manifest.kind == BackupKind.MANUAL) title
            else "$title ${formatTime(context, manifest.time)}"
        }

        fun fileName(resolver: ContentResolver, uri: Uri): String =
            runCatching {
                    resolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }
                .getOrNull()
                .orEmpty()
                .removeSuffix(FILE_EXTENSION)

        fun summary(context: Context, manifest: LayoutManifest): String {
            val time = formatTime(context, manifest.time)
            val grid = gridSize(context, manifest)
            // The proposed name is the time already.
            val isNamedByTime = manifest.name.isEmpty() || manifest.name == time
            if (manifest.kind == BackupKind.MANUAL && isNamedByTime) return grid
            return context.getString(R.string.layout_backup_details, time, grid)
        }

        fun gridSize(context: Context, manifest: LayoutManifest): String =
            context.getString(R.string.grid_size_value, manifest.columns, manifest.rows)

        fun formatTime(context: Context, time: Long): String =
            DateUtils.formatDateTime(
                context,
                time,
                DateUtils.FORMAT_SHOW_DATE or
                    DateUtils.FORMAT_SHOW_YEAR or
                    DateUtils.FORMAT_SHOW_TIME or
                    DateUtils.FORMAT_ABBREV_ALL,
            )

        fun restoreMessage(context: Context, preview: RestorePreview): String {
            val resources = context.resources
            val changes = listOfNotNull(preview.shown, preview.other)
            val widgets = changes.maxOfOrNull { it.widgetsToBind } ?: 0
            // The grid and the free layout mostly hold the same items.
            val leftOut = changes.maxOfOrNull { it.itemsLeftOut } ?: 0
            return buildList {
                    add(context.getString(R.string.layout_backup_restore_message))
                    if (preview.changesGrid) {
                        add(
                            context.getString(
                                R.string.layout_backup_grid_message,
                                gridSize(context, preview.manifest),
                            )
                        )
                    }
                    if (widgets > 0) {
                        add(
                            resources.getQuantityString(
                                R.plurals.layout_backup_widgets_message,
                                widgets,
                                widgets,
                            )
                        )
                    }
                    if (leftOut > 0) {
                        add(
                            resources.getQuantityString(
                                R.plurals.layout_backup_left_out_message,
                                leftOut,
                                leftOut,
                            )
                        )
                    }
                }
                .joinToString("\n\n")
        }

        fun message(context: Context, error: BackupError): String =
            when (error) {
                BackupError.DAMAGED -> context.getString(R.string.layout_backup_error_damaged)
                BackupError.NEWER_VERSION -> context.getString(R.string.layout_backup_error_newer)
                BackupError.UNSUPPORTED_GRID -> context.getString(R.string.layout_backup_error_grid)
                BackupError.TOO_MANY ->
                    context.getString(
                        R.string.layout_backup_error_too_many,
                        LayoutBackupManager.MAX_MANUAL,
                    )
                else -> context.getString(R.string.layout_backup_error_failed)
            }

        fun toast(context: Context, message: String) =
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
