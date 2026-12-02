/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.passwordstore.util.autofill

import android.content.Context
import app.passwordstore.BuildConfig
import java.io.File
import java.security.MessageDigest

/** Hex-encoded SHA-256 of [value], usable in filesystem and preference file names. */
internal fun sha256HexOf(value: String): String =
  MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") {
    byte ->
    "%02x".format(byte)
  }

/**
 * Bookkeeping for folders the user has marked as ignored in the current repository.
 *
 * A shared store can contain folders whose `.gpg-id` does not include the user's key, so their
 * entries can never be decrypted and are pure noise in the Autofill suggestion list. Marking such a
 * folder as ignored keeps its entries (and everything below it) out of that list, while leaving the
 * store browser, in-app search and every file on disk untouched — the user still needs to see that
 * the folder exists in order to un-ignore it again.
 *
 * Ignored folders are recorded as repository-relative paths (e.g. `gotjosh`, `teams/shared/x`)
 * rather than absolute paths, so the list keeps working when the repository is cloned or imported
 * again into a different location. A folder renamed on disk is therefore *not* silently still
 * ignored: the recorded path stops matching and the folder reappears in suggestions until the user
 * marks it again.
 */
object IgnoredFolders {

  private const val PREFERENCE_FILE_PREFIX = "${BuildConfig.APPLICATION_ID}_ignored_folders"
  private const val KEY = "ignored_folders"

  /**
   * Name of the preferences file holding the ignore list of the repository at
   * [repositoryDirectory].
   *
   * The list is per repository so that differently-shared stores on the same installation keep
   * separate lists, and it lives outside the repository directory because the store is shared with
   * people who *do* want those entries.
   *
   * The repository path is hashed because SharedPreferences file names may not contain a path
   * separator; the hash is also what makes the list survive the repository being removed and cloned
   * or imported again into the same place.
   */
  fun preferenceNameFor(repositoryDirectory: File): String =
    "$PREFERENCE_FILE_PREFIX-${sha256HexOf(repositoryDirectory.absolutePath)}"

  private fun preferences(context: Context, repositoryDirectory: File) =
    context.getSharedPreferences(preferenceNameFor(repositoryDirectory), Context.MODE_PRIVATE)

  /** Returns the ignored folders recorded for the repository at [repositoryDirectory]. */
  fun read(context: Context, repositoryDirectory: File): Set<String> =
    decode(preferences(context, repositoryDirectory).getString(KEY, null))

  /** Overwrites the ignored folders recorded for the repository at [repositoryDirectory]. */
  fun write(context: Context, repositoryDirectory: File, folders: Set<String>) {
    preferences(context, repositoryDirectory).edit().putString(KEY, encode(folders)).apply()
  }

  /**
   * Encodes [folders] for storage. Paths never contain the newline separator, so a plain
   * newline-delimited list round-trips losslessly and stays readable when the preferences file is
   * inspected.
   */
  fun encode(folders: Set<String>): String =
    folders.map { it.trim('/') }.filter { it.isNotEmpty() }.sorted().joinToString("\n")

  /** Decodes the storage format produced by [encode], dropping empty entries. */
  fun decode(raw: String?): Set<String> =
    raw?.lineSequence()?.map { it.trim('/') }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

  /**
   * Returns whether [relativePath] lies in or below any of [ignoredFolders].
   *
   * An entry ignores its whole subtree; a folder that merely shares a name prefix (`foo` versus
   * `foobar`) is not affected.
   */
  fun isIgnored(ignoredFolders: Set<String>, relativePath: String): Boolean {
    val path = relativePath.trim('/')
    if (path.isEmpty()) return false
    return ignoredFolders.any { ignored ->
      val folder = ignored.trim('/')
      folder.isNotEmpty() && (path == folder || path.startsWith("$folder/"))
    }
  }

  /**
   * Filters [files] down to the ones that are not inside an ignored folder, preserving order.
   *
   * Paths are resolved against [repositoryDirectory]; files outside it are kept, since they cannot
   * be inside a folder of this repository.
   */
  fun filterSuggestions(
    files: List<File>,
    ignoredFolders: Set<String>,
    repositoryDirectory: File,
  ): List<File> {
    if (ignoredFolders.isEmpty()) return files
    val root = repositoryDirectory.absoluteFile
    return files.filter { file -> !isIgnoredFile(file, ignoredFolders, root) }
  }

  /**
   * Recomputes the ignored folders from the dialog's per-folder checkbox state.
   *
   * [checked] maps every known folder to whether the user wants it ignored and is authoritative: a
   * folder whose box is unchecked is not ignored, and neither is anything below it, because the
   * dialog shows every descendant of an ignored folder as checked and unchecking the parent means
   * "stop ignoring this whole subtree". Folders whose box is checked are added unless an ignored
   * ancestor already covers them, which keeps the stored list minimal.
   */
  fun reconcile(folders: List<String>, checked: Map<String, Boolean>): Set<String> {
    val unchecked = folders.filter { checked[it] == false }
    val result = mutableSetOf<String>()
    for (folder in folders.sorted()) {
      if (checked[folder] != true) continue
      if (unchecked.any { parent -> isIgnored(setOf(parent), folder) }) continue
      if (result.any { ancestor -> isIgnored(setOf(ancestor), folder) }) continue
      result.add(folder)
    }
    return result
  }

  /** Returns a predicate over [File]s that keeps only entries outside ignored folders. */
  fun suggestionFilter(
    ignoredFolders: Set<String>,
    repositoryDirectory: File,
  ): (File) -> Boolean {
    val root = repositoryDirectory.absoluteFile
    return { file -> !isIgnoredFile(file, ignoredFolders, root) }
  }

  /**
   * Returns the repository-relative paths of [repositoryDirectory]'s subfolders, sorted, without
   * descending into `.git`.
   *
   * The repository root itself is excluded, since ignoring it would ignore everything.
   */
  fun subfoldersOf(repositoryDirectory: File): List<String> =
    repositoryDirectory
      .walkTopDown()
      .onEnter { it == repositoryDirectory || it.name != ".git" }
      .filter { it != repositoryDirectory && it.isDirectory }
      .map { it.relativeTo(repositoryDirectory).path }
      .sorted()
      .toList()

  private fun isIgnoredFile(file: File, ignoredFolders: Set<String>, root: File): Boolean {
    val relative = file.absoluteFile.relativeToOrNull(root)?.path ?: return false
    return isIgnored(ignoredFolders, relative)
  }
}
