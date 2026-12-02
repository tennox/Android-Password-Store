/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class IgnoredFoldersTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun repo(): File = tempFolder.root.apply { mkdirs() }

  private fun file(relative: String): File = repo().resolve(relative)

  @Test
  fun encodesAndDecodesLosslessly() {
    val folders = setOf("gotjosh", "teams/shared/x")

    val roundTripped = IgnoredFolders.decode(IgnoredFolders.encode(folders))

    assertEquals(folders, roundTripped)
  }

  @Test
  fun preferenceNameIsUsableAsASharedPreferencesFileName() {
    // SharedPreferences rejects file names containing a path separator, and the repository
    // directory always has one, so the name must not embed the path verbatim.
    val name = IgnoredFolders.preferenceNameFor(file("store"))

    assertFalse(name.contains('/'))
    assertTrue(name.startsWith("app.passwordstore"))
  }

  @Test
  fun preferenceNameIsStableForTheSameRepository() {
    assertEquals(
      IgnoredFolders.preferenceNameFor(file("store")),
      IgnoredFolders.preferenceNameFor(file("store")),
    )
  }

  @Test
  fun preferenceNameDiffersPerRepository() {
    assertTrue(
      IgnoredFolders.preferenceNameFor(file("store")) !=
        IgnoredFolders.preferenceNameFor(file("other-store"))
    )
  }

  @Test
  fun encodesInStableOrder() {
    assertEquals(
      "a\nb\nc",
      IgnoredFolders.encode(setOf("c", "a", "b")),
    )
  }

  @Test
  fun decodingNullYieldsEmptySet() {
    assertEquals(emptySet(), IgnoredFolders.decode(null))
  }

  @Test
  fun decodingDropsEmptyLines() {
    assertEquals(setOf("gotjosh"), IgnoredFolders.decode("\ngotjosh\n\n"))
  }

  @Test
  fun entryIgnoresItsWholeSubtree() {
    val ignored = setOf("gotjosh")

    assertTrue(IgnoredFolders.isIgnored(ignored, "gotjosh"))
    assertTrue(IgnoredFolders.isIgnored(ignored, "gotjosh/site.com/user.gpg"))
    assertTrue(IgnoredFolders.isIgnored(ignored, "gotjosh/deep/er/file.gpg"))
  }

  @Test
  fun namePrefixIsNotASubtreeMatch() {
    val ignored = setOf("gotjosh")

    assertFalse(IgnoredFolders.isIgnored(ignored, "gotjoshua/site.com/user.gpg"))
    assertFalse(IgnoredFolders.isIgnored(ignored, "gotjoshua"))
  }

  @Test
  fun siblingAndRootEntriesStayVisible() {
    val ignored = setOf("gotjosh")

    assertFalse(IgnoredFolders.isIgnored(ignored, "mine/site.com/user.gpg"))
    assertFalse(IgnoredFolders.isIgnored(ignored, "site.com/user.gpg"))
  }

  @Test
  fun nothingIsIgnoredWithoutEntries() {
    assertFalse(IgnoredFolders.isIgnored(emptySet(), "gotjosh/site.com/user.gpg"))
  }

  @Test
  fun nestedEntriesAreEachHonoured() {
    val ignored = setOf("teams/shared/x")

    assertTrue(IgnoredFolders.isIgnored(ignored, "teams/shared/x/mail.gpg"))
    assertFalse(IgnoredFolders.isIgnored(ignored, "teams/shared/y/mail.gpg"))
    assertFalse(IgnoredFolders.isIgnored(ignored, "teams/other/x/mail.gpg"))
  }

  @Test
  fun checkingAFolderIgnoresIt() {
    val folders = listOf("gotjosh", "mine")

    val result = IgnoredFolders.reconcile(folders, mapOf("gotjosh" to true, "mine" to false))

    assertEquals(setOf("gotjosh"), result)
  }

  @Test
  fun uncheckingAnIgnoredFolderClearsItsChildrenToo() {
    // The dialog shows the descendants of an ignored folder as checked as well; unchecking the
    // parent means the whole subtree is no longer ignored.
    val folders = listOf("gotjosh", "gotjosh/example.com", "mine")

    val result = IgnoredFolders.reconcile(folders, mapOf("mine" to true))

    assertEquals(setOf("mine"), result)
  }

  @Test
  fun anIgnoredParentSubsumesItsCheckedChildren() {
    val folders = listOf("gotjosh", "gotjosh/example.com")

    val result =
      IgnoredFolders.reconcile(
        folders,
        mapOf("gotjosh" to true, "gotjosh/example.com" to true),
      )

    assertEquals(setOf("gotjosh"), result)
  }

  @Test
  fun uncheckingAParentWinsOverItsStillCheckedChild() {
    // On device: `gotjosh` is ignored, so the dialog shows `gotjosh/example.com` as checked too.
    // Unchecking only `gotjosh` used to leave the child entry behind, which kept the folder
    // ignored even though the user had just unchecked it.
    val folders = listOf("gotjosh", "gotjosh/example.com")

    val result =
      IgnoredFolders.reconcile(
        folders,
        mapOf("gotjosh" to false, "gotjosh/example.com" to true),
      )

    assertEquals(emptySet(), result)
  }

  @Test
  fun noChecksClearsTheList() {
    assertEquals(emptySet(), IgnoredFolders.reconcile(listOf("gotjosh"), mapOf("gotjosh" to false)))
  }

  @Test
  fun foldersMissingFromTheSelectionAreNotIgnored() {
    assertEquals(emptySet(), IgnoredFolders.reconcile(listOf("gotjosh", "mine"), mapOf()))
  }

  @Test
  fun reconcileRoundTripsWithIsIgnored() {
    val folders = listOf("gotjosh", "gotjosh/example.com", "mine", "mine/example.com")
    val result = IgnoredFolders.reconcile(folders, mapOf("gotjosh/example.com" to true))

    assertEquals(setOf("gotjosh/example.com"), result)
    assertTrue(IgnoredFolders.isIgnored(result, "gotjosh/example.com/user.gpg"))
    assertFalse(IgnoredFolders.isIgnored(result, "gotjosh/other.com/user.gpg"))
  }

  @Test
  fun keepsEntriesOutsideIgnoredFolders() {
    val kept = file("mine/site.com/user.gpg")
    val dropped = file("gotjosh/site.com/user.gpg")

    val filtered = IgnoredFolders.filterSuggestions(listOf(kept, dropped), setOf("gotjosh"), repo())

    assertEquals(listOf(kept.absoluteFile), filtered)
  }

  @Test
  fun keepsOrderOfRemainingEntries() {
    val a = file("a/user.gpg")
    val b = file("b/user.gpg")
    val c = file("c/user.gpg")

    val filtered = IgnoredFolders.filterSuggestions(listOf(c, b, a), setOf("b"), repo())

    assertEquals(listOf(c.absoluteFile, a.absoluteFile), filtered)
  }

  @Test
  fun keepsEveryEntryWhenNothingIsIgnored() {
    val files = listOf(file("a/user.gpg"), file("b/user.gpg"))

    assertEquals(files, IgnoredFolders.filterSuggestions(files, emptySet(), repo()))
  }

  @Test
  fun keepsEntriesOutsideTheRepository() {
    val outside = tempFolder.newFolder("elsewhere").resolve("user.gpg")

    val filtered = IgnoredFolders.filterSuggestions(listOf(outside), setOf("gotjosh"), repo())

    assertEquals(listOf(outside), filtered)
  }

  @Test
  fun subfoldersAreListedSortedAndRelative() {
    file("gotjosh/example.com").mkdirs()
    file("mine/example.com").mkdirs()

    assertEquals(
      listOf("gotjosh", "gotjosh/example.com", "mine", "mine/example.com"),
      IgnoredFolders.subfoldersOf(repo()),
    )
  }

  @Test
  fun subfoldersSkipTheRepositoryRoot() {
    file("gotjosh").mkdirs()

    assertFalse(IgnoredFolders.subfoldersOf(repo()).contains(""))
  }

  @Test
  fun subfoldersDoNotDescendIntoGit() {
    file(".git/objects").mkdirs()
    file("gotjosh").mkdirs()

    assertEquals(listOf("gotjosh"), IgnoredFolders.subfoldersOf(repo()))
  }

  @Test
  fun ignoresWholeFolderInSuggestionList() {
    val files =
      listOf(
        file("gotjosh/site.com/user.gpg"),
        file("gotjosh/site.com/other.gpg"),
        file("mine/site.com/user.gpg"),
      )

    val filtered = IgnoredFolders.filterSuggestions(files, setOf("gotjosh"), repo())

    assertEquals(listOf(file("mine/site.com/user.gpg").absoluteFile), filtered)
  }
}
