/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.keys

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RepoPublicKeyCheckerTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun writeKey(dir: File, name: String, contents: String): File =
    dir.apply { mkdirs() }.resolve(name).apply { writeText(contents) }

  @Test
  fun readsKeysFromRootPublicKeysDirectory() {
    val repo = tempFolder.root
    writeKey(File(repo, ".public-keys"), "0xABC", "key-material-a")
    writeKey(File(repo, ".public-keys"), "0xDEF", "key-material-b")

    val keys = RepoPublicKeyChecker.readRepoPublicKeys(repo)

    assertEquals(
      setOf("key-material-a", "key-material-b"),
      keys.map { String(it.contents) }.toSet(),
    )
  }

  @Test
  fun readsKeysFromNestedPublicKeysDirectories() {
    val repo = tempFolder.root
    writeKey(File(repo, "team/.public-keys"), "0x123", "nested-key")

    val keys = RepoPublicKeyChecker.readRepoPublicKeys(repo)

    assertEquals(listOf("nested-key"), keys.map { String(it.contents) })
  }

  @Test
  fun skipsGitDirectory() {
    val repo = tempFolder.root
    writeKey(File(repo, ".public-keys"), "0xABC", "real-key")
    writeKey(File(repo, ".git/.public-keys"), "0xDEF", "git-should-not-be-read")

    val keys = RepoPublicKeyChecker.readRepoPublicKeys(repo)

    assertEquals(listOf("real-key"), keys.map { String(it.contents) })
  }

  @Test
  fun returnsEmptyListForMissingRepository() {
    val missingRepo = File(tempFolder.root, "does-not-exist")
    assertEquals(emptyList(), RepoPublicKeyChecker.readRepoPublicKeys(missingRepo))
  }

  @Test
  fun returnsEmptyListWhenNoPublicKeysDirectoryExists() {
    val repo = tempFolder.root
    writeKey(repo, "some-password.gpg", "not-a-key-dir")
    assertTrue(RepoPublicKeyChecker.readRepoPublicKeys(repo).isEmpty())
  }
}
