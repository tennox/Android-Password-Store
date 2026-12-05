# Moving the password store to the fork — the concrete steps

Memo `3kyyDwUUAR` (05.12.2026): the fork becomes the main password store. This is the practical
version of the earlier plan (`~/dev/tmp/aps-neo-migration/MIGRATION.md`): what is carried, what is
redone, what survives an uninstall, and whether the nix-config setup can simply be re-run.

Assumes the phone is **Neo** (`app.passwordstore.agrahn` v2.1.0-SNAPSHOT installed, store cloned
to the app-private `files/store`, the phone's own PGP key plus 5 recipient public keys in the key
manager, an Ed25519 Keystore SSH key registered on GitLab as `neo-aps`).

The old Schelling point worth naming once: the earlier plan assumed a *second* `applicationId` for
side-by-side coexistence. That is not what is happening — the fork lands under the same id
`app.passwordstore.agrahn`, exactly like agrahn's own builds, so nothing is retyped because of a
new id and there is never two password stores on the phone.

## The short answer to the three questions

| question | answer |
|---|---|
| **GPG key + repo** | Yes — reuse both. The PGP key material is a flat file in app-private storage (`files/pgp_keys/keys/<primary-id>.key`), not special about the *fork*, so pulling it from the old install and copying it in is the whole job. The repo is ciphertext in git; a clone in the new app is equivalent to a copy. All 6 keys (phone + 5 recipients) live in the same directory, so one `adb pull` takes the lot. |
| **SSH key** | A new key is the sane path — the old one is an AndroidKeyStore alias (`sshkey`), non-exportable and bound to the old install's UID. The SSH key is not on the critical path: decryption only needs the PGP key, so the new key is only needed for pushing. |
| **The nix-config setup** | Yes, re-running it works, and it does **not** touch the app. It is the nix-on-droid home-manager activation (`home/manu/droid.nix` → `droid-home.nix`, per `docs/nix-on-droid/setup.md`); nothing in it configures APS, imports a PGP key or clones the store into the app. It writes the shell, git, ssh-config, editor and agent plumbing — irrelevant here, so it neither helps nor hurts. Only the laptop-side module `home/_common/features/secrets/pass.nix` knows about the store/GPG at all, and the droid config does not import it. |

## Before anything: back up what cannot be regenerated

The PGP private key is the one irreplaceable artifact and it never leaves the phone except in this
step. Do not uninstall until the file is on the laptop and opens with the known passphrase.

Neo is rooted, so this works as root over adb (`$SERIAL` is the device's serial):

```bash
export SERIAL=$(adb devices -l | awk '/model:/{print $1; exit}')
adb -s "$SERIAL" root
adb -s "$SERIAL" exec-out "tar -C /data/data/app.passwordstore.agrahn/files/pgp_keys -cf - ." \
  > ~/tmp/aps-pgp-keys-$(date +%F).tar
```

Without root, `adb shell su -c 'tar …'` from the app's own UID does the same job.

On the laptop, without printing anything secret, check shape only:

```bash
mkdir -p ~/tmp/aps-pgp-keys && tar -C ~/tmp/aps-pgp-keys -xf ~/tmp/aps-pgp-keys-<date>.tar
ls ~/tmp/aps-pgp-keys/keys/        # expect 6 files: <primary-id>.key for the phone + 5 recipients
gpg --list-packets ~/tmp/aps-pgp-keys/keys/<phone-key>.key | head -5
# Expect: ":secret key packet:" and "iter+salt S2K, algo: 9, SHA1 protection" — i.e. a
# passphrase-protected PRIVATE key. That confirms it is the real thing.
```

Keep that tarball until the new app unlocks an entry. It is the only copy that exists outside the
phone's app-private storage.

## What survives the switch, and what does not

| artifact | survives? | why |
|---|---|---|
| PGP private key + recipient keys | **yes, if exported first** (above) | plain files in app-private storage; the *app* does not survive, the files do |
| password repo | **yes** | ciphertext in git on tamera; a fresh clone in the new app is identical |
| `.public-keys/` recipient keys | **yes, automatically** — the fork offers the missing ones after the first clone (`b21b9dcd`), so the 5-key hand-copy from the Neo runbook is not needed again | this is the feature whose only remaining path was manual imports |
| remote URL, git identity, domains, password-file structure, sync settings | **no — retype once** (5–6 fields, ~2 min) | stored in `<applicationId>_preferences` (plain prefs file), which the uninstall deletes |
| quick-unlock (fingerprint) setup | **no — re-enrol once** | the unlock pin and the registered biometric live in the old app's storage |
| ignored-folder list (the new feature) | **no — re-mark once** (if used) | a pref bucket in the old app's storage |
| autofill app matches | **no — re-associate per app** | matches are pinned to the APK's certificate, which changes with the rebuild; web/domain matches survive, app matches drop |
| the SSH key | **no — mint a new one** | Keystore alias, non-exportable |

## The steps

### 1. Build and install the fork's APK

The rebuild carries **the same `applicationId`**; whether it can install over the existing app depends
on the signing certificate:

- **Different cert than the installed app** (a locally built APK: `keystore.properties` is absent, so
  `AppSigning.kt` leaves the release config undefined and Gradle signs with `debug.keystore`) → Android
  refuses the update (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). An uninstall is required, and that
  deletes the app-private storage.
- **Same cert** (the CI-signed release, `scripts/signing-setup.sh` + `keystore.jks`) → in-place update,
  nothing is deleted. Check the installed app's certificate against the APK's before deciding:
  `adb shell dumpsys package app.passwordstore.agrahn | grep -i -A2 signatures` vs.
  `apksigner verify --print-certs <apk>`.

If the certs match, skip the uninstall path entirely and go to step 2 as an update (everything
survives; only the new feature's settings start empty). Otherwise:

```bash
adb -s "$SERIAL" uninstall app.passwordstore.agrahn      # only after the keys are backed up
adb -s "$SERIAL" install -r <built apk>
```

What you should see: `Success` twice, and a fresh install with the onboarding welcome screen.

*Signing note:* the release APK built by the project's CI is signed with `keystore.jks`
(`scripts/signing-setup.sh` decrypts `secrets/keystore.cipher` with the CI passphrase), which is
what keeps the app identical to agrahn's from Android's and from GitLab's point of view. A locally
built APK falls back to `~/.android/debug.keystore` and therefore **cannot** update this install
later — pick one signer and stay with it.

### 2. First launch — keys before anything else

1. Onboarding welcome → complete it (temporary "store" selection is fine, it is re-pointed below).
2. **Settings → PGP settings → Key manager → the `+` button** (its content description is "Import
   PGP key") → pick the tarball's `keys/` content. To import all six in one go, concatenate them
   first (`cat keys/*.key > all.asc` — the app takes a multi-key file since 1.16.4), or import them
   one by one.
3. The Key manager list must show **6 keys** (the phone key plus the 5 recipients; manu Main, px7,
   CodingInGrace, gotjosh ×2).

If a recipient is missing here, saving an entry encrypts to the *subset* the app has and git-commits
it before showing a non-blocking "Encryption partially failed" dialog — the other recipients lose
access to that revision until someone re-encrypts. Import all 6 first.

### 3. Point the app at the store and clone

1. **Settings → Repository → Git server settings** (`Remote repository`): remote URL
   `git@gitlab.tamera.org:onezoomin/pass.git`.
2. **Settings → Git → Local Git config & utilities**: author name `manu neo`, email
   `manu+aps-neo@txlab.io` (the default `aps@<device model>` is never right here).
3. **Settings → Repository → Authentication key → generate**, "protect with screen lock
   credential" ON (step 4 covers registering it).
4. Clone/sync. First connection shows the host-key prompt; the ed25519 fingerprint must be
   `SHA256:xjKJptcM0yhay/Nr7ehAL5TGpv2kw9SC2mA6FJcymUE` (verify on the laptop:
   `ssh-keyscan -t ed25519 gitlab.tamera.org | ssh-keygen -lf -`). If it does not match, stop.
5. After the clone, the fork offers the missing `.public-keys/` recipients — accept;
   Key Manager should stay at 6.

What you should see: the folder tree with `manu/`, `shared/`, `gotjosh/` (the last one visible but
not decryptable — its recipient set excludes the phone, by design), and an entry under `manu/`
opening with the PGP passphrase.

### 4. Register the new SSH key (the one step that is not mechanical)

The new public key is shown at **Settings → Repository → Authentication key** (or the same dialog's
"show key"). Its fragment looks like `ssh-ed25519 AAAA… aps@<device>`.

Registering is **manual today** — no API token exists on the laptop for tamera GitLab, and the
`neo-aps` entry from the old install is now dead (the key behind it no longer exists). Two ways:

- **Browser** (as before): GitLab → Preferences → SSH Keys → delete `neo-aps`, add a new key with a
  name like `neo-aps-fork` and the public half.
- **Manually via the API** with a personal access token, if one is minted later:
  `POST /api/v4/user/keys` with `{"title":"neo-aps-fork","key":"ssh-ed25519 AAAA…"}`.

Then press sync once to prove push works (a no-op sync with nothing to push is enough — any
`oauth2`/`permission denied` error means the key was not registered on the right account). Delete
the stale `neo-aps` entry in the same sitting; it will never authenticate anything again.

### 5. Re-do the app-level settings (the 6-field list)

| setting | value (from the Neo runbook, unchanged) |
|---|---|
| Fast unlocking | fingerprint, expiry infinite |
| App-launch biometric | off |
| Autofill service + passkey provider | APS, inline suggestions on (the in-app "Enable Autofill & Passkeys" toggle wires both) |
| Custom domains | `tam.ma`, `txlab.io` |
| Password file organisation | `file` |
| Sync posture | sync-on-launch + manual sync button |
| Ignored folders (optional) | mark `gotjosh` if you want it out of autofill suggestions |

### 6. Re-associate autofill apps

Open the Autofill settings → "apps" list; every app match that existed before is gone (cert pinning).
Re-associate the ones you fill into. Web matches by domain keep working.

### 7. Verify, then clean up

- [ ] `manu/` and `shared/` entries open with the PGP passphrase
- [ ] Key Manager shows 6 keys
- [ ] one test entry saved under `manu/` syncs (and you see it in the laptop's `git pull`)
- [ ] autofill offers entries in the browser
- [ ] the old install is gone, the tarball is still on the laptop → delete it once all the above pass

If the tarball is ever lost *and* the phone is wiped, the phone key is gone: entries encrypted to it
stay unreadable, and recovery means adding a replacement key to the `.gpg-id`s and re-encrypting
from a machine that can still read them (the laptop, if it holds the same key).

## What the nix-config setup actually writes (read, not run)

Source: `~/dev/nix/config`, `home/manu/droid.nix` → `home/manu/droid-home.nix`.

It is a nix-on-droid **home-manager** activation: shells (fish/nu/helix), atuin, git identity,
ssh config (`fw` alias), the biometric-ssh launcher, quick-action bar, ai-instruction slices, the
`hm-mutable` module, and the `nix.substituters` for attic. It never touches APS, its `files/`, any
PGP key or any git remote of the password store, so re-running it after the switch is a no-op for
the migration. The laptop-side store plumbing — `home/_common/features/secrets/pass.nix` (gopass
wrapper + a `git-repos` auto-clone of `~/.password-store` from
`git@gitlab.tamera.org:onezoomin/pass.git`) — is **not** imported by the droid config: `base.nix`
brings feature directories, not that module, and the clone helper only acts when the directory is
missing. There is no `~/.password-store` on the phone today. If you want one, add that import to
`droid-home.nix`; it cannot clobber an existing store, it only clones when absent.
