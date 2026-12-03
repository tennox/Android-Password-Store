/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Button
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.FragmentActivity
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.passwordstore.BuildConfig
import app.passwordstore.R
import app.passwordstore.data.repo.PasswordRepository
import app.passwordstore.ui.git.config.GitConfigActivity
import app.passwordstore.ui.git.config.GitServerConfigActivity
import app.passwordstore.ui.proxy.ProxySelectorActivity
import app.passwordstore.ui.sshkeygen.PgpAuthKeySelectionActivity
import app.passwordstore.ui.sshkeygen.ShowSshKeyFragment
import app.passwordstore.ui.sshkeygen.SshKeyGenActivity
import app.passwordstore.ui.sshkeygen.SshKeyImportActivity
import app.passwordstore.util.autofill.IgnoredFolders
import app.passwordstore.util.coroutines.DispatcherProvider
import app.passwordstore.util.extensions.credentialUsernames
import app.passwordstore.util.extensions.getString
import app.passwordstore.util.extensions.gitSecrets
import app.passwordstore.util.extensions.launchActivity
import app.passwordstore.util.extensions.passwordHistory
import app.passwordstore.util.extensions.sharedPrefs
import app.passwordstore.util.extensions.snackbar
import app.passwordstore.util.extensions.unsafeLazy
import app.passwordstore.util.git.sshj.SshKey
import app.passwordstore.util.settings.GitSettings
import app.passwordstore.util.settings.PreferenceKeys
import app.passwordstore.util.settings.RepositoryLocation
import app.passwordstore.util.settings.RepositoryPathCheck
import com.github.michaelbull.result.fold
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.runCatching
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.Maxr1998.modernpreferences.Preference
import de.Maxr1998.modernpreferences.PreferenceScreen
import de.Maxr1998.modernpreferences.helpers.onClick
import de.Maxr1998.modernpreferences.helpers.pref
import de.Maxr1998.modernpreferences.helpers.subScreen
import de.Maxr1998.modernpreferences.helpers.switch
import de.Maxr1998.modernpreferences.preferences.SwitchPreference
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.withContext
import logcat.asLog
import logcat.logcat

class RepositorySettings(private val activity: FragmentActivity) : SettingsProvider {

  private val hiltEntryPoint by unsafeLazy {
    EntryPointAccessors.fromApplication(
      activity.applicationContext,
      RepositorySettingsEntryPoint::class.java,
    )
  }

  private var sharedRepoPref: SwitchPreference? = null

  private val requestAllFilesPermissionAction =
    activity.registerForActivityResult(StartActivityForResult()) { _ ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.sharedPrefs.edit {
          putBoolean(PreferenceKeys.PREF_SHARED_REPO, Environment.isExternalStorageManager())
        }
        sharedRepoPref?.run {
          checked = Environment.isExternalStorageManager()
          requestRebind()
        }
      }
    }

  private val requestReadWriteAccessAction =
    activity.registerForActivityResult(RequestMultiplePermissions()) { result ->
      activity.sharedPrefs.edit {
        putBoolean(PreferenceKeys.PREF_SHARED_REPO, result.all { it.value })
      }
      sharedRepoPref?.run {
        checked = result.all { it.value }
        requestRebind()
      }
    }

  private val storeExportAction =
    activity.registerForActivityResult(
      object : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?): Intent {
          return super.createIntent(context, input).apply {
            flags =
              Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
          }
        }
      }
    ) { uri: Uri? ->
      if (uri == null) return@registerForActivityResult

      val exportWork =
        OneTimeWorkRequestBuilder<ExportPasswordsWorker>()
          .setInputData(workDataOf("uri" to uri.toString()))
          .build()

      val workId = exportWork.id

      val workManager = WorkManager.getInstance(activity.applicationContext)

      val progressDialog =
        MaterialAlertDialogBuilder(activity)
          .setTitle(R.string.prefs_export_passwords_dialog_title)
          .setMessage(R.string.prefs_export_passwords_dialog_message)
          .setCancelable(false)
          .create()

      workManager.getWorkInfoByIdLiveData(workId).observe(activity) { workInfo ->
        logcat { "Repository export: ${workInfo?.state}" }
        when (workInfo?.state) {
          WorkInfo.State.RUNNING -> progressDialog.show()
          WorkInfo.State.SUCCEEDED,
          WorkInfo.State.FAILED,
          WorkInfo.State.CANCELLED -> progressDialog.dismiss()
          else -> {} // ENQUEUED, BLOCKED states - keep current state
        }
      }

      workManager.enqueueUniqueWork("EXPORT_STORE", ExistingWorkPolicy.REPLACE, exportWork)
    }

  private val storeImportAction =
    activity.registerForActivityResult(
      object : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?): Intent {
          return super.createIntent(context, input).apply {
            flags =
              Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
          }
        }
      }
    ) { uri: Uri? ->
      if (uri == null) return@registerForActivityResult

      // Minimal check to see if the source directory is a git repo
      val sourceDirectory =
        DocumentFile.fromTreeUri(activity.applicationContext, uri)
          ?: return@registerForActivityResult
      if (!(sourceDirectory.findFile(".git")?.isDirectory() ?: false)) {
        MaterialAlertDialogBuilder(activity)
          .setTitle(R.string.prefs_repo_invalid_source_dialog_title)
          .setIcon(R.drawable.ic_crossmark_red_24dp)
          .setMessage(R.string.prefs_repo_invalid_source_dialog_summary)
          .setPositiveButton(R.string.dialog_ok) { dialog, _ -> dialog.dismiss() }
          .show()
      } else {
        val importWork =
          OneTimeWorkRequestBuilder<ImportPasswordsWorker>()
            .setInputData(workDataOf("uri" to uri.toString()))
            .build()

        val workId = importWork.id

        val workManager = WorkManager.getInstance(activity.applicationContext)

        val progressDialog =
          MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.prefs_import_passwords_dialog_title)
            .setMessage(R.string.prefs_export_passwords_dialog_message)
            .setCancelable(false)
            .create()

        workManager.getWorkInfoByIdLiveData(workId).observe(activity) { workInfo ->
          logcat { "Repository import: ${workInfo?.state}" }
          when (workInfo?.state) {
            WorkInfo.State.RUNNING -> progressDialog.show()
            WorkInfo.State.SUCCEEDED,
            WorkInfo.State.FAILED,
            WorkInfo.State.CANCELLED -> progressDialog.dismiss()
            else -> {} // ENQUEUED, BLOCKED states - keep current state
          }
        }

        workManager.enqueueUniqueWork("IMPORT_STORE", ExistingWorkPolicy.REPLACE, importWork)
      }
    }

  private var repositoryLocationPref: Preference? = null
  private var repositoryPathDialog: AlertDialog? = null
  private var repositoryPathContainer: TextInputLayout? = null
  private var repositoryPathEditText: TextInputEditText? = null

  private val pickRepositoryDirectoryAction =
    activity.registerForActivityResult(
      object : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?): Intent {
          return super.createIntent(context, input).apply {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
          }
        }
      }
    ) { uri: Uri? ->
      if (uri == null) return@registerForActivityResult
      val container = repositoryPathContainer ?: return@registerForActivityResult
      val editText = repositoryPathEditText ?: return@registerForActivityResult
      val path = pathFromTreeUri(uri)
      if (path == null) {
        container.error = activity.getString(R.string.prefs_repository_location_browse_unsupported)
      } else {
        editText.setText(path)
        editText.setSelection(path.length)
      }
    }

  private val requestStorageAccessAction =
    activity.registerForActivityResult(StartActivityForResult()) { applyPendingRepositoryPath() }

  private val requestPathPermissionsAction =
    activity.registerForActivityResult(RequestMultiplePermissions()) {
      applyPendingRepositoryPath()
    }

  /**
   * Whether this process may read paths outside the app's own directories. Locations elsewhere on
   * shared storage are only reachable with the all-files access permission on Android 11+ and the
   * legacy external storage permission below that.
   */
  private fun hasStorageAccess(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
    else
      activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        PackageManager.PERMISSION_GRANTED

  private fun privateDirs(): List<File> =
    listOfNotNull(
      activity.filesDir,
      activity.cacheDir,
      activity.noBackupFilesDir,
      activity.getExternalFilesDir(null),
      activity.getExternalCacheDir(),
    )

  private fun requestStorageAccess() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      requestStorageAccessAction.launch(
        Intent(
          android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
          "package:${BuildConfig.APPLICATION_ID}".toUri(),
        )
      )
    } else {
      requestPathPermissionsAction.launch(
        arrayOf(
          Manifest.permission.READ_EXTERNAL_STORAGE,
          Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
      )
    }
  }

  /** Re-runs the submission after the storage permission dialog, keeping the typed path posted. */
  private fun applyPendingRepositoryPath() {
    if (hasStorageAccess()) {
      submitRepositoryPath()
    } else {
      val input = repositoryPathEditText?.text?.toString()?.trim().orEmpty()
      repositoryPathContainer?.error =
        activity.getString(R.string.prefs_repository_location_error_permission, input)
    }
  }

  private fun Preference.updateRepositoryLocationPref() {
    summary = PasswordRepository.getRepositoryDirectory().absolutePath
    requestRebind()
  }

  /**
   * Turns the tree URI the picker returns into a filesystem path, or null for URI-only providers.
   */
  private fun pathFromTreeUri(uri: Uri): String? {
    val documentId =
      try {
        DocumentsContract.getTreeDocumentId(uri)
      } catch (e: Exception) {
        logcat { e.asLog() }
        null
      } ?: return null
    return RepositoryLocation.pathForDocumentId(
      documentId,
      Environment.getExternalStorageDirectory(),
    ) { volumeId ->
      File("/storage", volumeId).takeIf { it.isDirectory }
    }
  }

  private fun showRepositoryLocationDialog() {
    val currentPath = PasswordRepository.getRepositoryDirectory().absolutePath
    val view = activity.layoutInflater.inflate(R.layout.dialog_repository_path, null)
    val container = view.findViewById<TextInputLayout>(R.id.repo_path_container)
    val editText = view.findViewById<TextInputEditText>(R.id.repo_path_text)
    editText.setText(currentPath)
    editText.setSelection(currentPath.length)
    repositoryPathContainer = container
    repositoryPathEditText = editText

    val dialog =
      MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.prefs_repository_location_title)
        .setView(view)
        .setPositiveButton(R.string.dialog_apply, null)
        .setNeutralButton(R.string.prefs_repository_location_browse, null)
        .setNegativeButton(R.string.dialog_cancel) { dialogWindow, _ -> dialogWindow.dismiss() }
        .create()
    repositoryPathDialog = dialog

    var applyButton: Button? = null
    editText.doAfterTextChanged {
      container.error = null
      applyButton?.setText(applyButtonLabel(it?.toString().orEmpty()))
    }
    dialog.setOnShowListener {
      applyButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
      applyButton?.setText(applyButtonLabel(editText.text?.toString().orEmpty()))
      applyButton?.setOnClickListener { submitRepositoryPath() }
      dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        pickRepositoryDirectoryAction.launch(null)
      }
    }
    dialog.setOnDismissListener {
      repositoryPathDialog = null
      repositoryPathContainer = null
      repositoryPathEditText = null
    }
    dialog.show()
  }

  /**
   * "Apply", or "Create & apply" when the typed directory does not exist yet but can be created.
   */
  private fun applyButtonLabel(input: String): CharSequence {
    val creatable =
      input.trim().isNotEmpty() &&
        RepositoryLocation.checkDirectory(input) is RepositoryPathCheck.Creatable
    return activity.getString(
      if (creatable) R.string.prefs_repository_location_create_and_apply else R.string.dialog_apply
    )
  }

  private fun submitRepositoryPath() {
    val container = repositoryPathContainer ?: return
    val input = repositoryPathEditText?.text?.toString()?.trim().orEmpty()
    if (input.isEmpty()) {
      // An empty field is a deliberate reset to the location the app picks itself.
      applyRepositoryPath(null)
      return
    }
    if (!input.startsWith("/")) {
      container.error = activity.getString(R.string.prefs_repository_location_error_relative)
      return
    }
    if (
      RepositoryLocation.needsStoragePermission(File(input), privateDirs()) && !hasStorageAccess()
    ) {
      requestStorageAccess()
      return
    }
    when (val check = RepositoryLocation.checkDirectory(input)) {
      is RepositoryPathCheck.Usable -> applyRepositoryPath(check.dir.absolutePath)
      is RepositoryPathCheck.Creatable -> {
        if (check.dir.mkdirs()) {
          applyRepositoryPath(check.dir.absolutePath)
        } else {
          container.error =
            activity.getString(
              R.string.prefs_repository_location_error_create_failed,
              check.dir.absolutePath,
            )
        }
      }
      is RepositoryPathCheck.NotADirectory ->
        container.error =
          activity.getString(
            R.string.prefs_repository_location_error_not_a_directory,
            check.dir.absolutePath,
          )
      is RepositoryPathCheck.Unreadable ->
        container.error =
          activity.getString(
            R.string.prefs_repository_location_error_unreadable,
            check.dir.absolutePath,
          )
      is RepositoryPathCheck.NotWritable ->
        container.error =
          activity.getString(
            R.string.prefs_repository_location_error_not_writable,
            check.dir.absolutePath,
          )
      is RepositoryPathCheck.MissingParent ->
        container.error =
          activity.getString(
            R.string.prefs_repository_location_error_missing_parent,
            check.dir.absolutePath,
          )
      is RepositoryPathCheck.NotAbsolute ->
        container.error = activity.getString(R.string.prefs_repository_location_error_relative)
    }
  }

  /**
   * Points the app at [configuredPath] (null: the default location), moving an existing store along
   * so no data is stranded behind the old path.
   */
  private fun applyRepositoryPath(configuredPath: String?) {
    val previousDir = PasswordRepository.getRepositoryDirectory()
    val targetDir =
      configuredPath?.let(::File)
        ?: RepositoryLocation.defaultDirectory(
          shared = activity.sharedPrefs.getBoolean(PreferenceKeys.PREF_SHARED_REPO, false),
          filesDir = activity.filesDir,
          externalStorage = Environment.getExternalStorageDirectory(),
        )
    val previousHasStore = previousDir.isDirectory && previousDir.listFiles()?.isNotEmpty() == true
    val targetIsEmpty = targetDir.listFiles()?.isEmpty() != false
    if (previousDir.absolutePath != targetDir.absolutePath && previousHasStore && targetIsEmpty) {
      MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.prefs_repository_location_move_title)
        .setMessage(
          activity.getString(
            R.string.prefs_repository_location_move_message,
            previousDir.absolutePath,
            targetDir.absolutePath,
          )
        )
        .setPositiveButton(R.string.prefs_repository_location_move_confirm) { _, _ ->
          if (moveRepository(previousDir, targetDir)) {
            persistRepositoryPath(configuredPath, targetDir)
          } else {
            activity.snackbar(
              message =
                activity.getString(
                  R.string.prefs_repository_location_move_failed,
                  targetDir.absolutePath,
                )
            )
          }
        }
        .setNegativeButton(R.string.dialog_cancel) { dialogWindow, _ -> dialogWindow.dismiss() }
        .show()
      return
    }
    persistRepositoryPath(configuredPath, targetDir)
  }

  private fun persistRepositoryPath(configuredPath: String?, targetDir: File) {
    val shared = RepositoryLocation.needsStoragePermission(targetDir, privateDirs())
    activity.sharedPrefs.edit {
      if (configuredPath == null) remove(PreferenceKeys.PREF_REPO_PATH)
      else putString(PreferenceKeys.PREF_REPO_PATH, configuredPath)
      putBoolean(PreferenceKeys.PREF_SHARED_REPO, shared)
      putBoolean(PreferenceKeys.REPO_CHANGED, true)
    }
    // Re-read the store from its new location; the password list picks the change up on resume.
    PasswordRepository.initialize()
    sharedRepoPref?.run {
      checked = shared
      requestRebind()
    }
    repositoryLocationPref?.updateRepositoryLocationPref()
    repositoryPathDialog?.dismiss()
    activity.snackbar(
      message =
        activity.getString(R.string.prefs_repository_location_applied, targetDir.absolutePath)
    )
  }

  private fun moveRepository(from: File, to: File): Boolean {
    if (to.exists() && !to.delete()) return false
    if (from.renameTo(to)) return true
    return try {
      from.copyRecursively(to, overwrite = true)
      from.deleteRecursively()
      true
    } catch (e: IOException) {
      logcat { e.asLog() }
      to.deleteRecursively()
      false
    }
  }

  private fun Preference.updateProxyPref() {
    titleRes = R.string.pref_edit_proxy_settings
    visible =
      hiltEntryPoint.gitSettings().url?.startsWith("http") == true && PasswordRepository.isGitRepo()
    requestRebind()
  }

  private var proxySettingsPref: Preference? = null

  private val configureGitServer =
    activity.registerForActivityResult(StartActivityForResult()) {
      proxySettingsPref?.updateProxyPref()
      clearSavedPassPref?.updateClearSavedPassPref()
    }

  private fun Preference.updateShowSshKeyPref() {
    visible = SshKey.canShowSshPublicKey
    requestRebind()
  }

  private var showSshKeyPref: Preference? = null

  private fun Preference.updateClearSavedPassPref() {
    val sshPass = activity.gitSecrets.getString(PreferenceKeys.SSH_KEY_LOCAL_PASSPHRASE)
    val httpsPass = activity.gitSecrets.getString(PreferenceKeys.HTTPS_PASSWORD)
    if (sshPass == null && httpsPass == null) {
      visible = false
    } else {
      titleRes =
        when {
          httpsPass != null -> R.string.clear_saved_passphrase_https
          else -> R.string.clear_saved_passphrase_ssh
        }
      visible = true
    }
    requestRebind()
  }

  private var clearSavedPassPref: Preference? = null

  private var ignoredFoldersPref: Preference? = null

  private fun Preference.updateIgnoredFoldersPref() {
    val repositoryDirectory = PasswordRepository.getRepositoryDirectory()
    val ignoredCount = IgnoredFolders.read(activity, repositoryDirectory).size
    val state =
      if (ignoredCount == 0) activity.getString(R.string.pref_ignored_folders_none_summary)
      else
        activity.resources.getQuantityString(
          R.plurals.pref_ignored_folders_count_summary,
          ignoredCount,
          ignoredCount,
        )
    summary = state + "\n" + activity.getString(R.string.ignored_folders_dialog_hint)
    requestRebind()
  }

  /**
   * Lists the folders of the repository with a checkbox each, so a folder can be marked as ignored
   * without having to hunt for it in the store browser.
   *
   * Only subfolders are offered; the repository root itself is not, since ignoring everything would
   * be more confusing than helpful.
   */
  private fun showIgnoredFoldersDialog() {
    val repositoryDirectory = PasswordRepository.getRepositoryDirectory()
    val folders = IgnoredFolders.subfoldersOf(repositoryDirectory)
    if (folders.isEmpty()) {
      MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.ignored_folders_dialog_title)
        .setMessage(R.string.ignored_folders_dialog_empty)
        .setPositiveButton(R.string.dialog_ok) { dialog, _ -> dialog.dismiss() }
        .show()
      return
    }
    val ignored = IgnoredFolders.read(activity, repositoryDirectory)
    // A folder inside an ignored folder shows as checked too, so the dialog always presents the
    // effective state of the whole subtree.
    val checked =
      folders.map { folder -> IgnoredFolders.isIgnored(ignored, folder) }.toBooleanArray()
    val selection =
      folders.withIndex().associateTo(mutableMapOf()) { (index, folder) ->
        folder to checked[index]
      }

    MaterialAlertDialogBuilder(activity)
      .setTitle(R.string.ignored_folders_dialog_title)
      .setMultiChoiceItems(folders.toTypedArray(), checked) { _, which, isChecked ->
        selection[folders[which]] = isChecked
      }
      .setPositiveButton(R.string.dialog_ok) { _, _ ->
        IgnoredFolders.write(
          activity,
          repositoryDirectory,
          IgnoredFolders.reconcile(folders, selection),
        )
        ignoredFoldersPref?.updateIgnoredFoldersPref()
      }
      .setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.dismiss() }
      .show()
  }

  val sshKeyAction =
    activity.registerForActivityResult(StartActivityForResult()) {
      showSshKeyPref?.updateShowSshKeyPref()
      clearSavedPassPref?.updateClearSavedPassPref()
    }

  override fun provideSettings(builder: PreferenceScreen.Builder) {
    builder.apply {
      pref(PreferenceKeys.GIT_SERVER_INFO) {
        titleRes = R.string.title_activity_git_remote
        onClick {
          configureGitServer.launch(Intent(activity, GitServerConfigActivity::class.java))
          true
        }
      }
      subScreen {
        collapseIcon = true
        titleRes = R.string.pref_git_server_auth_key

        pref(PreferenceKeys.SSH_USE_PGP_KEY) {
          titleRes = R.string.pref_ssh_use_pgp_key_title
          onClick {
            sshKeyAction.launch(Intent(activity, PgpAuthKeySelectionActivity::class.java))
            true
          }
        }
        pref(PreferenceKeys.SSH_KEYGEN) {
          titleRes = R.string.pref_ssh_keygen_title
          onClick {
            sshKeyAction.launch(Intent(activity, SshKeyGenActivity::class.java))
            true
          }
        }
        pref(PreferenceKeys.SSH_KEY) {
          titleRes = R.string.pref_import_ssh_key_title
          onClick {
            sshKeyAction.launch(Intent(activity, SshKeyImportActivity::class.java))
            true
          }
        }
        showSshKeyPref =
          pref(PreferenceKeys.SSH_SEE_KEY) {
            titleRes = R.string.pref_ssh_see_key_title
            onClick {
              ShowSshKeyFragment().show(activity.supportFragmentManager, "public_key")
              true
            }
            updateShowSshKeyPref()
          }
      }
      clearSavedPassPref =
        pref(PreferenceKeys.CLEAR_SAVED_PASS) {
          onClick {
            activity.gitSecrets.edit {
              remove(PreferenceKeys.SSH_KEY_LOCAL_PASSPHRASE)
              remove(PreferenceKeys.HTTPS_PASSWORD)
            }
            updateClearSavedPassPref()
            true
          }
          updateClearSavedPassPref()
        }
      proxySettingsPref =
        pref(PreferenceKeys.PROXY_SETTINGS) {
          onClick {
            activity.launchActivity(ProxySelectorActivity::class.java)
            true
          }
          updateProxyPref()
        }
      pref(PreferenceKeys.GIT_CONFIG) {
        titleRes = R.string.pref_edit_git_config
        onClick {
          activity.launchActivity(GitConfigActivity::class.java)
          true
        }
      }
      switch(PreferenceKeys.REBASE_ON_PULL) {
        titleRes = R.string.pref_rebase_on_pull_title
        summaryRes = R.string.pref_rebase_on_pull_summary
        summaryOnRes = R.string.pref_rebase_on_pull_summary_on
        defaultValue = true
      }

      sharedRepoPref =
        switch(PreferenceKeys.PREF_SHARED_REPO) {
          titleRes = R.string.prefs_external_repository_title
          summaryRes = R.string.prefs_external_repository_summary
          summaryOn = activity.getString(R.string.shared_repo_path, android.os.Build.MODEL)
          disableDependents = true
          defaultValue = false
          onClick {
            if (
              checked &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
              requestAllFilesPermissionAction.launch(
                Intent(
                  android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                  "package:${BuildConfig.APPLICATION_ID}".toUri(),
                )
              )
            }

            if (
              checked &&
                Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
                activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                  PackageManager.PERMISSION_GRANTED
            ) {
              requestReadWriteAccessAction.launch(
                arrayOf(
                  Manifest.permission.READ_EXTERNAL_STORAGE,
                  Manifest.permission.WRITE_EXTERNAL_STORAGE,
                )
              )
            }

            false
          }
        }

      repositoryLocationPref =
        pref(PreferenceKeys.REPOSITORY_LOCATION) {
          titleRes = R.string.prefs_repository_location_title
          onClick {
            showRepositoryLocationDialog()
            true
          }
          updateRepositoryLocationPref()
        }

      pref(PreferenceKeys.EXPORT_PASSWORDS) {
        titleRes = R.string.prefs_export_passwords_title
        summaryRes = R.string.prefs_export_passwords_summary
        dependency = PreferenceKeys.PREF_SHARED_REPO
        onClick {
          storeExportAction.launch(null)
          true
        }
      }
      ignoredFoldersPref =
        pref(PreferenceKeys.IGNORED_FOLDERS) {
          titleRes = R.string.pref_ignored_folders_title
          onClick {
            showIgnoredFoldersDialog()
            true
          }
          updateIgnoredFoldersPref()
        }
      pref(PreferenceKeys.IMPORT_PASSWORDS) {
        titleRes = R.string.prefs_import_passwords_title
        summaryRes = R.string.prefs_import_passwords_summary
        dependency = PreferenceKeys.PREF_SHARED_REPO
        onClick {
          if (PasswordRepository.isEmpty()) {
            storeImportAction.launch(null)
            true
          } else {
            MaterialAlertDialogBuilder(activity)
              .setTitle(R.string.prefs_repo_not_empty_dialog_title)
              .setMessage(R.string.prefs_repo_not_empty_dialog_summary)
              .setPositiveButton(R.string.dialog_ok) { dialog, _ -> dialog.dismiss() }
              .show()
            false
          }
        }
      }
      pref(PreferenceKeys.GIT_DELETE_REPO) {
        titleRes = R.string.pref_git_delete_repo_title
        summaryRes = R.string.pref_git_delete_repo_summary
        dependency = PreferenceKeys.PREF_SHARED_REPO
        onClick {
          val repoDir = PasswordRepository.getRepositoryDirectory()
          MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.pref_dialog_delete_title)
            .setMessage(activity.getString(R.string.dialog_delete_msg, repoDir))
            .setCancelable(false)
            .setPositiveButton(R.string.dialog_delete) { dialogInterface, _ ->
              runCatching {
                PasswordRepository.deleteRepository()
              }
                .onErr { it.message?.let { message -> activity.snackbar(message = message) } }

              activity.getSystemService<ShortcutManager>()?.apply {
                removeDynamicShortcuts(dynamicShortcuts.map { it.id }.toMutableList())
              }
              activity.sharedPrefs.edit { putBoolean(PreferenceKeys.REPOSITORY_INITIALIZED, false) }
              activity.passwordHistory.edit { clear() }
              activity.credentialUsernames.edit { clear() }
              dialogInterface.cancel()
              activity.finish()
            }
            .setNegativeButton(R.string.dialog_do_not_delete) { dialogInterface, _ ->
              run { dialogInterface.cancel() }
            }
            .show()
          true
        }
      }
    }
  }

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface RepositorySettingsEntryPoint {
    fun gitSettings(): GitSettings
  }
}

class ExportPasswordsWorker(context: Context, params: WorkerParameters) :
  CoroutineWorker(context, params) {

  private val hiltEntryPoint by unsafeLazy {
    EntryPointAccessors.fromApplication(
      applicationContext,
      ExportPasswordsWorkerEntryPoint::class.java,
    )
  }

  override suspend fun doWork(): Result = runCatching {
    val uriString =
      inputData.getString("uri")
        ?: throw IllegalArgumentException("No URI passed to ImportPasswordsWorker")
    val uri = uriString.toUri()

    val targetDirectory = DocumentFile.fromTreeUri(applicationContext, uri)
    val dateString = LocalDateTime.now().format(DateTimeFormatter.ISO_DATE_TIME).replace(':', '_')
    val passDir =
      targetDirectory?.createDirectory("password_store_$dateString")
        ?: throw IllegalArgumentException(
          "Failed to create target directory ${targetDirectory?.uri?.path}/password_store_$dateString"
        )

    val repositoryDirectory = PasswordRepository.getRepositoryDirectory()
    val internalRepository = DocumentFile.fromFile(repositoryDirectory)

    withContext(hiltEntryPoint.dispatcherProvider().io()) {
      logcat { "Exporting ${repositoryDirectory.path} to ${passDir.uri.path}" }
      copyDirToDir(applicationContext, internalRepository, passDir)
      logcat { "Done with exporting ${repositoryDirectory.path} to ${passDir.uri.path}" }
    }
    Result.success()
  }
    .fold(
      success = { Result.success() },
      failure = {
        logcat { it.asLog() }
        Result.failure()
      },
    )

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface ExportPasswordsWorkerEntryPoint {
    fun dispatcherProvider(): DispatcherProvider
  }
}

class ImportPasswordsWorker(context: Context, params: WorkerParameters) :
  CoroutineWorker(context, params) {

  private val hiltEntryPoint by unsafeLazy {
    EntryPointAccessors.fromApplication(
      applicationContext,
      ImportPasswordsWorkerEntryPoint::class.java,
    )
  }

  override suspend fun doWork(): Result = runCatching {
    val uriString =
      inputData.getString("uri")
        ?: throw IllegalArgumentException("No URI passed to ImportPasswordsWorker")
    val uri = uriString.toUri()

    val sourceDirectory =
      DocumentFile.fromTreeUri(applicationContext, uri)
        ?: throw IllegalArgumentException("Invalid URI passed to ImportPasswordsWorker")

    val repositoryDirectory =
      requireNotNull(PasswordRepository.getRepositoryDirectory()) {
        "Password target directory must be set for import"
      }
    if (!repositoryDirectory.exists()) repositoryDirectory.mkdirs()
    val internalRepository = DocumentFile.fromFile(repositoryDirectory)

    withContext(hiltEntryPoint.dispatcherProvider().io()) {
      logcat { "Importing ${sourceDirectory?.uri?.path} to ${repositoryDirectory.path}" }
      copyDirToDir(applicationContext, sourceDirectory, internalRepository)
      /**
       * When importing an external repo, the .bin extension is appended to the files copied; we
       * walk through the internal repo directory once more and remove the .bin ending from all
       * files we find.
       */
      renameFilesInDirectoryTree(repositoryDirectory.getAbsolutePath(), ".bin", "")
      logcat {
        "Done with importing ${sourceDirectory?.uri?.path} to ${repositoryDirectory.path}"
      }
    }
    Result.success()
  }
    .fold(
      success = { Result.success() },
      failure = {
        logcat { it.asLog() }
        Result.failure()
      },
    )

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface ImportPasswordsWorkerEntryPoint {
    fun dispatcherProvider(): DispatcherProvider
  }
}

/**
 * Recursively copies a directory to a destination.
 *
 * @param sourceDirectory directory to copy from.
 * @param targetDirectory directory to copy to.
 */
private fun copyDirToDir(
  context: Context,
  sourceDirectory: DocumentFile,
  targetDirectory: DocumentFile,
) {
  sourceDirectory.listFiles().forEach { file ->
    if (file.isDirectory()) {
      // Create new directory and recurse
      val newDir = targetDirectory.createDirectory(file.name ?: throw NullPointerException())
      copyDirToDir(context, file, newDir ?: throw NullPointerException())
    } else {
      copyFileToDir(context, file, targetDirectory)
    }
  }
}

/**
 * Copies a password file to a given directory.
 *
 * Note: this does not preserve last modified time.
 *
 * @param passwordFile password file to copy.
 * @param targetDirectory target directory to copy password.
 */
private fun copyFileToDir(
  context: Context,
  passwordFile: DocumentFile,
  targetDirectory: DocumentFile,
) {
  val sourceInputStream = context.contentResolver.openInputStream(passwordFile.uri)
  val name = passwordFile.name
  val targetPasswordFile =
    targetDirectory.createFile("application/octet-stream", name ?: throw NullPointerException())
  if (targetPasswordFile?.exists() == true) {
    val destOutputStream = context.contentResolver.openOutputStream(targetPasswordFile.uri)

    if (destOutputStream != null && sourceInputStream != null) {
      sourceInputStream.use { source -> destOutputStream.use { dest -> source.copyTo(dest) } }
    }
  }
}

private fun renameFilesInDirectoryTree(
  rootDir: String,
  oldExtension: String,
  newExtension: String,
) {
  val startPath = Paths.get(rootDir)
  Files.walkFileTree(
    startPath,
    object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        val fileName = file.fileName.toString()
        if (fileName.endsWith(oldExtension)) {
          val newFileName = fileName.replace(oldExtension, newExtension)
          val newFile = file.resolveSibling(newFileName)
          Files.move(file, newFile)
        }
        return FileVisitResult.CONTINUE
      }

      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
        logcat { "Failed to access file: $file" }
        exc.printStackTrace()
        return FileVisitResult.CONTINUE
      }
    },
  )
}
