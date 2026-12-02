/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.autofill

import android.content.Context
import com.github.ivanshafran.sharedpreferencesmock.SPMockBuilder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class IgnoredFoldersPersistenceTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private val context: Context = SPMockBuilder().createContext()

  private fun repo(): File = tempFolder.root.apply { mkdirs() }

  @Test
  fun readReturnsEmptySetForFreshRepository() {
    assertEquals(emptySet(), IgnoredFolders.read(context, repo()))
  }

  @Test
  fun writtenFoldersAreReadBack() {
    val repositoryDirectory = repo()

    IgnoredFolders.write(context, repositoryDirectory, setOf("gotjosh", "teams/shared/x"))

    assertEquals(
      setOf("gotjosh", "teams/shared/x"),
      IgnoredFolders.read(context, repositoryDirectory),
    )
  }

  @Test
  fun writeReplacesTheWholeList() {
    val repositoryDirectory = repo()

    IgnoredFolders.write(context, repositoryDirectory, setOf("gotjosh"))
    IgnoredFolders.write(context, repositoryDirectory, setOf("mine"))

    assertEquals(setOf("mine"), IgnoredFolders.read(context, repositoryDirectory))
  }

  @Test
  fun eachRepositoryKeepsItsOwnList() {
    val first = repo().resolve("first").apply { mkdirs() }
    val second = repo().resolve("second").apply { mkdirs() }

    IgnoredFolders.write(context, first, setOf("gotjosh"))
    IgnoredFolders.write(context, second, setOf("someone-else"))

    assertEquals(setOf("gotjosh"), IgnoredFolders.read(context, first))
    assertEquals(setOf("someone-else"), IgnoredFolders.read(context, second))
  }

  @Test
  fun listSurvivesRecreatingTheRepositoryDirectory() {
    val repositoryDirectory = repo()
    IgnoredFolders.write(context, repositoryDirectory, setOf("gotjosh"))

    // Simulates the repository being deleted and cloned/imported again into the same location:
    // the preferences live outside the repository, so the ignore list is still there.
    repositoryDirectory.deleteRecursively()
    repositoryDirectory.mkdirs()

    assertEquals(setOf("gotjosh"), IgnoredFolders.read(context, repositoryDirectory))
  }
}
