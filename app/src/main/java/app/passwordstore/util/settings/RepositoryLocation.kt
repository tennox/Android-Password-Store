/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.passwordstore.util.settings

import java.io.File

/**
 * Resolution and validation of the directory the password store lives in.
 *
 * The store is opened through [File] and JGit all over the app, so its location has to be a real
 * filesystem path — a document tree URI cannot back it. Locations outside the app's own directories
 * are only reachable with the storage permission the app already asks for: all-files access on
 * Android 11 and later, the legacy external storage permission below that.
 */
object RepositoryLocation {

  const val STORE_DIR_NAME = "store"
  const val EXTERNAL_PARENT_DIR_NAME = "PasswordStore"

  /** Location used when no path is configured, mirroring the "External repository" switch. */
  fun defaultDirectory(shared: Boolean, filesDir: File, externalStorage: File): File =
    if (shared) File(externalStorage, EXTERNAL_PARENT_DIR_NAME).resolve(STORE_DIR_NAME)
    else filesDir.resolve(STORE_DIR_NAME)

  /** The configured path when there is one, [defaultDirectory] otherwise. */
  fun resolve(
    configuredPath: String?,
    shared: Boolean,
    filesDir: File,
    externalStorage: File,
  ): File =
    configuredPath?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)
      ?: defaultDirectory(shared, filesDir, externalStorage)

  /**
   * Whether [dir] lies outside all of [privateDirs] and therefore needs the external storage
   * permission instead of plain app storage access.
   */
  fun needsStoragePermission(dir: File, privateDirs: List<File>): Boolean = privateDirs.none {
    dir.isWithin(it)
  }

  /**
   * Maps a document ID to a filesystem path: `primary:Documents/pass` becomes
   * `<externalStorage>/Documents/pass`, the `home:` form of the internal storage root becomes
   * `<externalStorage>`, `1A2B-3C4D:pass` becomes `/storage/1A2B-3C4D/pass` and the `raw:` form of
   * the downloads provider is taken verbatim. Returns `null` for document IDs that do not describe
   * a filesystem path (media and cloud providers).
   */
  fun pathForDocumentId(
    documentId: String,
    externalStorage: File,
    volumeRoot: (String) -> File? = { File("/storage", it) },
  ): String? {
    val separator = documentId.indexOf(':')
    if (separator < 0) return null
    val volumeId = documentId.substring(0, separator)
    val relativePath = documentId.substring(separator + 1)
    if (volumeId == "raw") return relativePath.takeIf { it.startsWith("/") }
    val root =
      when (volumeId) {
        "primary",
        "home" -> externalStorage
        else -> volumeRoot(volumeId) ?: return null
      }
    return if (relativePath.isEmpty()) root.absolutePath
    else root.resolve(relativePath).absolutePath
  }

  /** Checks a user-typed path, touching the filesystem with reads only. */
  fun checkDirectory(input: String): RepositoryPathCheck {
    val trimmed = input.trim()
    if (!trimmed.startsWith("/")) return RepositoryPathCheck.NotAbsolute(trimmed)
    val dir = File(trimmed).toPath().toAbsolutePath().normalize().toFile()
    if (dir.exists()) {
      if (!dir.isDirectory) return RepositoryPathCheck.NotADirectory(dir)
      if (!dir.canRead() || dir.listFiles() == null) return RepositoryPathCheck.Unreadable(dir)
      if (!dir.canWrite()) return RepositoryPathCheck.NotWritable(dir)
      return RepositoryPathCheck.Usable(dir)
    }
    val parent = dir.parentFile ?: return RepositoryPathCheck.NotAbsolute(trimmed)
    if (!parent.isDirectory || !parent.canRead() || !parent.canWrite()) {
      return RepositoryPathCheck.MissingParent(dir)
    }
    return RepositoryPathCheck.Creatable(dir)
  }

  /** [this] is [parent] or lies below it. */
  private fun File.isWithin(parent: File): Boolean =
    toPath().toAbsolutePath().normalize().startsWith(parent.toPath().toAbsolutePath().normalize())
}

/** Outcome of [RepositoryLocation.checkDirectory], one case per distinct problem. */
sealed interface RepositoryPathCheck {
  data class Usable(val dir: File) : RepositoryPathCheck

  /** Missing, but creatable because the parent directory is writable. */
  data class Creatable(val dir: File) : RepositoryPathCheck

  data class NotAbsolute(val input: String) : RepositoryPathCheck

  data class NotADirectory(val dir: File) : RepositoryPathCheck

  data class Unreadable(val dir: File) : RepositoryPathCheck

  data class NotWritable(val dir: File) : RepositoryPathCheck

  /** Missing, and the parent directory cannot be written to either. */
  data class MissingParent(val dir: File) : RepositoryPathCheck
}
