# Mark folders as ignored so a shared store stops suggesting what isn't yours

Memo `8z1z6cHUF0` (02.12.2026 21:32): *"The ability to mark folders as ignored, because we're
sharing a password store with some stuff shared, but some stuff private. So the `gotjosh` folder,
for example, just isn't encrypted for me, so I don't want it suggested for my password entry."*

Branch `feat/ignore-folders`, worktree `~/dev/ext/aps__ignore-folders`, based on
`feat/repo-public-key-check` (`b21b9dcd`).

## What changed

| File | Role |
|---|---|
| `app/.../util/autofill/IgnoredFolders.kt` | new: the per-repository ignore list, its persistence, and the path/subtree matching |
| `app/.../util/autofill/AutofillResponseBuilder.kt` | new `filterIgnoredFolders()`, applied where matches become suggestions |
| `app/.../util/autofill/Api26AutofillResponseBuilder.kt`, `Api30AutofillResponseBuilder.kt` | filter `matchedFiles` before building the `FillResponse` |
| `app/.../ui/autofill/AutofillFilterView.kt` | filter the search-and-fill popup list |
| `app/.../ui/settings/RepositorySettings.kt` | "Ignored folders" preference + folder checkbox dialog |
| `app/.../util/settings/PreferenceKeys.kt` | the preference key |
| `app/src/main/res/values/strings.xml` | strings and plurals |
| `app/src/test/.../IgnoredFoldersTest.kt`, `IgnoredFoldersPersistenceTest.kt` | new: 32 tests |

## Where the ignore list lives

In `SharedPreferences`, one file per repository, named
`<applicationId>_ignored_folders-<sha256 of the repository directory path>`. The path is hashed
because SharedPreferences rejects file names containing a path separator (this crashed Settings
on the first on-device run — the fix is in this branch and covered by
`preferenceNameIsUsableAsASharedPreferencesFileName`).

Deliberately **not** in the repository itself: the store is shared with people who *do* want those
entries, and pushing an ignore list into their git repo would tell them about your preference and
create conflicts.

Entries are repository-relative paths (`gotjosh`, `teams/shared/x`) rather than absolute paths or
file IDs. Consequences:

- deleting and re-cloning/re-importing the store into the same place keeps the list (tested:
  `listSurvivesRecreatingTheRepositoryDirectory`);
- moving the store elsewhere loses it, and needs re-marking;
- renaming/moving a folder on disk does **not** silently un-ignore it — the recorded path simply
  stops matching and the folder reappears in suggestions until marked again. Silent carries would
  be worse: paths identify folders without trusting file IDs that change on every clone.

## The affordance

**Repository settings → Ignored folders.** A checkbox list of every folder in the store (checked =
ignored), with the repository root itself excluded so nobody accidentally ignores everything.
The preference summary shows the state ("No folder is ignored." / "2 folders ignored") plus the
one-line explanation.

I chose the settings entry over a long-press in the store browser because the list makes the
current state visible in one place, and because it is the same screen people already visit for
repository management. A long-press affordance would have to double as the un-ignore affordance —
which is exactly the "buried password looks lost" trap.

Because ignoring is subtree-based, the dialog shows every descendant of an ignored folder as
checked, and **unchecking a parent un-ignores its whole subtree** — including descendants whose
boxes were still checked (`uncheckingAParentWinsOverItsStillCheckedChild`). Checking a parent
subsumes its already-checked children, so the stored list stays minimal (`gotjosh`, not
`gotjosh` plus `gotjosh/example.com`).

## What exactly gets filtered

Only **Autofill suggestions**:

1. the match datasets built by `Api26AutofillResponseBuilder` and `Api30AutofillResponseBuilder`
   (what shows up in the autofill popup / inline suggestions);
2. the list in the `AutofillFilterView` popup, i.e. the "search and fill" list.

Not filtered, on purpose:

- the store browser — the folder and its entries stay visible, so you can see they exist and get
  back to the settings to un-ignore them;
- in-app search;
- the generated "Generate password"/"Save" datasets (they are not entries from the store);
- anything on disk.

Matching is a path-prefix test on component boundaries, so `gotjosh` ignores `gotjosh/...` but not
`gotjoshua/...` (tested).

## Testing

- `./gradlew test -PslimTests` — green, all modules. 32 new tests covering encode/decode, prefix
  vs. name-prefix matching, subtree behaviour, dialog reconcile semantics, ordering, entries outside the
  repository, per-repository isolation, preference-file naming and survival across a re-clone.
- `./gradlew spotlessCheck` — clean.
- On-device (cheetah, `100.64.0.5:13337`), installed as the separate debug package
  `app.passwordstore.agrahn.debug` against a fixture store (two folders, `gotjosh/` and `mine/`,
  fake `.gpg` files, never the real store):
  - Settings → Repository → "Ignored folders" renders with the state summary;
  - the dialog lists all four folders with checkboxes;
  - checking `gotjosh` persists (`shared_prefs/app.passwordstore.agrahn.debug_ignored_folders-<hash>.xml`
    contains `gotjosh`) and the summary becomes "1 folder ignored"; the ignore list survives an
    app reinstall;
  - re-opening the dialog shows both `gotjosh` and `gotjosh/example.com` checked, and unchecking
    the parent then saving clears the list back to "No folder is ignored";
  - the store browser still shows `gotjosh` after the reinstall — the "suggestions only" boundary.

Not verified on-device: the popup actually dropping an entry. I could not trigger a real Autofill
request on cheetah — Chromium never issues fill requests, and every native app with a login form
there is already logged in. The filter sits on the same `matchedFiles` list both builders hand to
`makeFillResponse`, and is unit-tested, but the popup itself is worth a hands-on check (steps
below).

## What to tap on cheetah to see it

The debug build installs as a **separate package** (`app.passwordstore.agrahn.debug`), so it does
not touch your release app or its store. It was set up with a fixture store:

1. Open the "Password Store" app — the debug icon, separately from your everyday one.
2. Two folders are listed: `gotjosh` and `mine` (fixture `.gpg` files, contents are dummies).
3. Settings (⋮ → Settings) → **Repository** → scroll to **Ignored folders**.
4. Tick `gotjosh`, tap **OK**. The summary changes to "1 folder ignored" plus the explanation.
5. Go back to the store list: `gotjosh` is **still there** — on purpose.
6. To see the actual filtering, trigger autofill on a real login form and note that entries under
   `gotjosh/` are gone from the suggestion popup, while `mine/...` entries still show. Untick
   `gotjosh` and they come back.

If you want the fixture store on your own phone instead, copy it into the app's `files/store` —
but the fixture is throwaway; the settings entry works against whatever store the app is pointed
at.

## Follow-up I would consider later, but did not build

Auto-ignoring folders whose `.gpg-id` does not list your key. It is a different feature with a
different trust story: it has to read every `.gpg-id`, and being wrong means hiding a password you
need. If you want it, it should be an explicit opt-in on top of this list, not a silent default.
