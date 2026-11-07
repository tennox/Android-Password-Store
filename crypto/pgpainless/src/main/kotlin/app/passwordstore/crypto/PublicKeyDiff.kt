/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.crypto

import app.passwordstore.crypto.KeyUtils.parseAllCertificatesOrKeys
import app.passwordstore.crypto.KeyUtils.tryGetKeyId
import app.passwordstore.crypto.PGPIdentifier.KeyId

/** A public key that exists in the password repository but not in the local key store. */
public data class MissingPublicKey(
  /** Long-form primary key ID of the missing key. */
  val keyId: KeyId,
  /** User IDs (name/email) attached to the missing key. */
  val userIds: List<String>,
  /** The key re-encoded as a single ASCII-armored certificate, ready to be imported. */
  val publicKey: PGPKey,
)

/** Compares the public keys shipped with a password repository against the local key store. */
public object PublicKeyDiff {

  /**
   * Returns every distinct key of [repoKeys] whose primary key ID does not appear in [localKeys].
   * Keys are deduplicated by primary key ID and sorted by user ID so callers can present a stable
   * list. Material in [repoKeys] that cannot be parsed as a key or certificate is skipped.
   */
  public fun findMissing(repoKeys: List<PGPKey>, localKeys: List<PGPKey>): List<MissingPublicKey> {
    val localKeyIds = buildSet {
      for (key in localKeys) {
        val cert = KeyUtils.tryParseCertificateOrKey(key) ?: continue
        add(tryGetKeyId(cert).id)
      }
    }
    val seenKeyIds = mutableSetOf<Long>()
    return repoKeys
      .flatMap { parseAllCertificatesOrKeys(it) }
      .mapNotNull { cert ->
        val keyId = tryGetKeyId(cert)
        if (keyId.id in localKeyIds || !seenKeyIds.add(keyId.id)) return@mapNotNull null
        MissingPublicKey(
          keyId = keyId,
          userIds = cert.getAllUserIds().map { it.getUserId() },
          publicKey = PGPKey(cert.toAsciiArmoredString().toByteArray()),
        )
      }
      .sortedBy { (it.userIds.firstOrNull() ?: it.keyId.toString()).lowercase() }
  }
}
