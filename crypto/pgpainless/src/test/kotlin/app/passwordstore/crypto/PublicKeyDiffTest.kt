/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.crypto

import app.passwordstore.crypto.KeyUtils.tryGetKeyId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PublicKeyDiffTest {

  private val secretKeyA = PGPKey(TestUtils.getArmoredSecretKey())
  private val publicKeyA = PGPKey(TestUtils.getArmoredPublicKey())
  private val foreignPublicKey = PGPKey(TestUtils.getAEADPublicKey())

  @Test
  fun repoKeyMatchingLocalSecretKeyIsNotMissing() {
    val missing =
      PublicKeyDiff.findMissing(repoKeys = listOf(publicKeyA), localKeys = listOf(secretKeyA))
    assertEquals(emptyList(), missing)
  }

  @Test
  fun repoKeyMatchingLocalPublicKeyIsNotMissing() {
    val missing =
      PublicKeyDiff.findMissing(repoKeys = listOf(publicKeyA), localKeys = listOf(publicKeyA))
    assertEquals(emptyList(), missing)
  }

  @Test
  fun unknownRepoKeyIsReportedAsMissing() {
    // Sanity check that the two fixtures really are different keys.
    assertNotEquals(tryGetKeyId(secretKeyA), tryGetKeyId(foreignPublicKey))

    val missing =
      PublicKeyDiff.findMissing(repoKeys = listOf(foreignPublicKey), localKeys = listOf(secretKeyA))

    assertEquals(1, missing.size)
    val key = missing.single()
    assertEquals(tryGetKeyId(foreignPublicKey), key.keyId)
    assertTrue(key.userIds.isNotEmpty(), "missing key should carry its user IDs")
    // The exported key must round-trip back to the same primary key ID so it can be imported.
    assertEquals(key.keyId, tryGetKeyId(key.publicKey))
  }

  @Test
  fun duplicateRepoKeysAreReportedOnce() {
    val missing =
      PublicKeyDiff.findMissing(
        repoKeys = listOf(foreignPublicKey, foreignPublicKey),
        localKeys = listOf(secretKeyA),
      )
    assertEquals(1, missing.size)
  }

  @Test
  fun concatenatedCertificatesInOneFileAreSplit() {
    val multiCertFile = PGPKey(publicKeyA.contents + foreignPublicKey.contents)
    val missing =
      PublicKeyDiff.findMissing(repoKeys = listOf(multiCertFile), localKeys = emptyList())
    assertEquals(2, missing.size)
  }

  @Test
  fun emptyInputsProduceEmptyResult() {
    assertEquals(
      emptyList(),
      PublicKeyDiff.findMissing(repoKeys = emptyList(), localKeys = emptyList()),
    )
  }

  @Test
  fun localKeysWithoutRepoKeysProduceEmptyResult() {
    val missing = PublicKeyDiff.findMissing(repoKeys = emptyList(), localKeys = listOf(secretKeyA))
    assertEquals(emptyList(), missing)
  }

  @Test
  fun resultIsSortedByUserId() {
    val otherForeignKey = PGPKey(TestUtils.getExpiredKey())
    val missing =
      PublicKeyDiff.findMissing(
        repoKeys = listOf(foreignPublicKey, otherForeignKey),
        localKeys = listOf(secretKeyA),
      )
    assertEquals(2, missing.size)
    val sortedIds = missing.map { (it.userIds.firstOrNull() ?: it.keyId.toString()).lowercase() }
    assertEquals(sortedIds.sorted(), sortedIds)
  }
}
