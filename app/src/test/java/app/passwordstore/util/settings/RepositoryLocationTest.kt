/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RepositoryLocationTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private val filesDir: File
    get() = File(tempFolder.root, "app/files")

  private val externalStorage: File
    get() = File(tempFolder.root, "emulated/0")

  @Test
  fun defaultLocationFollowsTheSharedRepositorySwitch() {
    assertEquals(
      File(externalStorage, "PasswordStore/store"),
      RepositoryLocation.defaultDirectory(true, filesDir, externalStorage),
    )
    assertEquals(
      File(filesDir, "store"),
      RepositoryLocation.defaultDirectory(false, filesDir, externalStorage),
    )
  }

  @Test
  fun configuredPathWinsOverTheDefault() {
    assertEquals(
      File("/storage/emulated/0/pass"),
      RepositoryLocation.resolve("/storage/emulated/0/pass", true, filesDir, externalStorage),
    )
    assertEquals(
      File("/storage/emulated/0/pass"),
      RepositoryLocation.resolve("/storage/emulated/0/pass", false, filesDir, externalStorage),
    )
  }

  @Test
  fun blankConfiguredPathFallsBackToTheDefault() {
    assertEquals(
      File(filesDir, "store"),
      RepositoryLocation.resolve(null, false, filesDir, externalStorage),
    )
    assertEquals(
      File(filesDir, "store"),
      RepositoryLocation.resolve("   ", false, filesDir, externalStorage),
    )
  }

  @Test
  fun appStorageNeedsNoExtraPermissionWhileSharedStorageDoes() {
    val privateDirs = listOf(filesDir, File(tempFolder.root, "app/cache"))

    assertFalse(RepositoryLocation.needsStoragePermission(File(filesDir, "store"), privateDirs))
    assertTrue(
      RepositoryLocation.needsStoragePermission(File(externalStorage, "pass"), privateDirs)
    )
    // A sibling directory that merely shares the name prefix is not app storage.
    assertTrue(
      RepositoryLocation.needsStoragePermission(
        File(tempFolder.root, "app/files-other"),
        privateDirs,
      )
    )
  }

  @Test
  fun documentIdsMapToFilesystemPaths() {
    assertEquals(
      File(externalStorage, "Documents/pass").absolutePath,
      RepositoryLocation.pathForDocumentId("primary:Documents/pass", externalStorage),
    )
    assertEquals(
      externalStorage.absolutePath,
      RepositoryLocation.pathForDocumentId("primary:", externalStorage),
    )
    // "Internal storage" itself is exposed as the `home:` document ID.
    assertEquals(
      externalStorage.absolutePath,
      RepositoryLocation.pathForDocumentId("home:", externalStorage),
    )
    assertEquals(
      "/storage/1A2B-3C4D/pass",
      RepositoryLocation.pathForDocumentId("1A2B-3C4D:pass", externalStorage),
    )
    assertEquals(
      "/storage/emulated/0/Download",
      RepositoryLocation.pathForDocumentId("raw:/storage/emulated/0/Download", externalStorage),
    )
  }

  @Test
  fun documentIdsFromUriOnlyProvidersAreRejected() {
    assertNull(RepositoryLocation.pathForDocumentId("images:1234", externalStorage) { null })
    assertNull(RepositoryLocation.pathForDocumentId("1234:pass", externalStorage) { null })
    assertNull(RepositoryLocation.pathForDocumentId("not-a-document-id", externalStorage))
  }

  @Test
  fun existingWritableDirectoryIsUsable() {
    val dir = File(tempFolder.root, "pass").apply { mkdirs() }

    val check = RepositoryLocation.checkDirectory(dir.absolutePath)

    assertTrue(check is RepositoryPathCheck.Usable, "expected usable, got $check")
    assertEquals(dir, (check as RepositoryPathCheck.Usable).dir)
  }

  @Test
  fun trailingSlashesAndDotSegmentsAreNormalized() {
    val dir = File(tempFolder.root, "pass").apply { mkdirs() }

    val check = RepositoryLocation.checkDirectory("${tempFolder.root.path}/./pass/")

    assertEquals(dir.canonicalPath, (check as RepositoryPathCheck.Usable).dir.canonicalPath)
  }

  @Test
  fun relativePathsAreRejected() {
    val check = RepositoryLocation.checkDirectory("Documents/pass")

    assertTrue(check is RepositoryPathCheck.NotAbsolute, "expected NotAbsolute, got $check")
  }

  @Test
  fun filesAreNotDirectories() {
    val file = File(tempFolder.root, "pass").apply { writeText("not a store") }

    val check = RepositoryLocation.checkDirectory(file.absolutePath)

    assertTrue(check is RepositoryPathCheck.NotADirectory, "expected NotADirectory, got $check")
  }

  @Test
  fun missingDirectoryWithWritableParentIsCreatable() {
    val check = RepositoryLocation.checkDirectory(File(tempFolder.root, "new-store").absolutePath)

    assertTrue(check is RepositoryPathCheck.Creatable, "expected Creatable, got $check")
  }

  @Test
  fun missingDirectoryWithMissingParentIsNotCreatable() {
    val check =
      RepositoryLocation.checkDirectory(File(tempFolder.root, "absent/new-store").absolutePath)

    assertTrue(check is RepositoryPathCheck.MissingParent, "expected MissingParent, got $check")
  }

  @Test
  fun unwritableDirectoryIsReportedSeparately() {
    val dir = File(tempFolder.root, "read-only").apply { mkdirs() }
    assertTrue(dir.setWritable(false), "could not make $dir read-only")
    try {
      val check = RepositoryLocation.checkDirectory(dir.absolutePath)

      assertTrue(check is RepositoryPathCheck.NotWritable, "expected NotWritable, got $check")
    } finally {
      dir.setWritable(true)
    }
  }
}
