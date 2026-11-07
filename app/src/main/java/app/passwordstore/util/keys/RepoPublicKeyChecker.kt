/*
 * Copyright © 2014-2026 The Android Password Store Authors. All Rights Reserved.
 * SPDX-License-Identifier: GPL-3.0-only
 */

package app.passwordstore.util.keys

import app.passwordstore.crypto.MissingPublicKey
import app.passwordstore.crypto.PGPKey
import app.passwordstore.crypto.PGPKeyManager
import app.passwordstore.crypto.PublicKeyDiff
import com.github.michaelbull.result.get
import java.io.File
import java.io.IOException

/**
 * Checks the public keys shipped with a gopass-style password repository (`.public-keys/`
 * directories) against the keys imported into this device's key store.
 */
internal object RepoPublicKeyChecker {

  private const val PUBLIC_KEYS_DIR = ".public-keys"
  private const val GIT_DIR = ".git"

  /**
   * Reads every file stored in a `.public-keys` directory anywhere inside [repoRoot], skipping
   * `.git`. Files are returned as raw [PGPKey] payloads; unparseable material is filtered out later
   * by [PublicKeyDiff.findMissing].
   */
  fun readRepoPublicKeys(repoRoot: File): List<PGPKey> {
    if (!repoRoot.isDirectory) return emptyList()
    return repoRoot
      .walkTopDown()
      .onEnter { it.name != GIT_DIR }
      .filter { it.isDirectory && it.name == PUBLIC_KEYS_DIR }
      .flatMap { dir ->
        (dir.listFiles() ?: emptyArray())
          .asSequence()
          .filter { it.isFile }
          .mapNotNull { file ->
            try {
              PGPKey(file.readBytes())
            } catch (e: IOException) {
              // Unreadable key files are skipped; the rest of the store is still checked.
              null
            }
          }
      }
      .toList()
  }

  /**
   * Returns the repository public keys whose primary key IDs are absent from the local key store
   * managed by [keyManager].
   */
  fun findMissing(repoRoot: File, keyManager: PGPKeyManager): List<MissingPublicKey> {
    val repoKeys = readRepoPublicKeys(repoRoot)
    if (repoKeys.isEmpty()) return emptyList()
    val localKeys = keyManager.getAllKeys().get() ?: emptyList()
    return PublicKeyDiff.findMissing(repoKeys, localKeys)
  }
}
