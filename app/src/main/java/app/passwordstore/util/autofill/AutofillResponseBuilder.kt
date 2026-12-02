/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.autofill

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import app.passwordstore.data.repo.PasswordRepository
import com.github.androidpasswordstore.autofillparser.AutofillAction
import com.github.androidpasswordstore.autofillparser.AutofillScenario
import com.github.androidpasswordstore.autofillparser.Credentials
import com.github.androidpasswordstore.autofillparser.FillableForm
import com.github.androidpasswordstore.autofillparser.fillWith
import java.io.File
import java.nio.file.Files
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import logcat.LogPriority
import logcat.logcat

interface AutofillResponseBuilder {
  fun fillCredentials(context: Context, fillRequest: FillRequest, callback: FillCallback)

  interface Factory {
    fun create(form: FillableForm): AutofillResponseBuilder
  }

  fun findKnownUsernamesFor(origin: String): List<String> =
    PasswordRepository.findByParentName(
        startPath = PasswordRepository.getRepositoryDirectory().absolutePath,
        name = origin,
        ignoreCase = true,
      )
      .map {
        if (Files.isRegularFile(it)) it.nameWithoutExtension else it.name
      }
      .distinct()

  /**
   * Drops entries that live in a folder the user marked as ignored, so that a shared store stops
   * suggesting entries that are not encrypted for them.
   *
   * This deliberately only affects the suggestions derived from matches: the store browser, search
   * and the "match with" dialog still list every entry, so an ignored folder stays visible and can
   * be un-ignored.
   */
  fun filterIgnoredFolders(context: Context, matchedFiles: List<File>): List<File> {
    val repositoryDirectory = PasswordRepository.getRepositoryDirectory()
    val ignoredFolders = IgnoredFolders.read(context, repositoryDirectory)
    if (ignoredFolders.isEmpty()) return matchedFiles
    return IgnoredFolders.filterSuggestions(matchedFiles, ignoredFolders, repositoryDirectory)
  }

  companion object {
    fun makeFillInDataset(
      context: Context,
      credentials: Credentials,
      clientState: Bundle,
      action: AutofillAction,
    ): Dataset {
      val scenario = AutofillScenario.fromClientState(clientState)
      // Before Android P, Datasets used for fill-in had to come with a RemoteViews, even
      // though they are rarely shown.
      // FIXME: We should clone the original dataset here and add the credentials to be filled
      // in. Otherwise, the entry in the cached list of datasets will be overwritten by the
      // fill-in dataset without any visual representation. This causes it to be missing from
      // the Autofill suggestions shown after the user clears the filled out form fields.
      val builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          Dataset.Builder()
        } else {
          @Suppress("DEPRECATION") Dataset.Builder(makeRemoteView(context, makeEmptyMetadata()))
        }
      return builder.run {
        if (scenario != null) fillWith(scenario, action, credentials)
        else logcat(LogPriority.ERROR) { "Failed to recover scenario from client state" }
        build()
      }
    }
  }
}
