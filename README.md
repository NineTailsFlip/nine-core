# nine-core

The code shared by NineTailsFlip's apps for Android phones with a keypad and no touchscreen.

[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)](LICENSE)

Every [NineTailsFlip](https://github.com/NineTailsFlip) app includes it as a git submodule:
[TG9](https://github.com/NineTailsFlip/tg9), [G9](https://github.com/NineTailsFlip/g9),
[K9](https://github.com/NineTailsFlip/k9), our forks of the Nine suite
([L9](https://github.com/NineTailsFlip/l9), [C9](https://github.com/NineTailsFlip/c9),
[P9](https://github.com/NineTailsFlip/p9), [M9](https://github.com/NineTailsFlip/m9)), and the
system apps of our LineageOS ([Setup](https://github.com/NineTailsFlip/setup9),
[Settings](https://github.com/NineTailsFlip/settings9), [Lock](https://github.com/NineTailsFlip/lock9)).

## Modules

| Module | Package | What it is | Origin |
|---|---|---|---|
| `core/` (`:core`) | `life.furrer.nine.core` | The Nine suite's UI: one column of plain text on black, the D-pad list, the numbered `*` menu, the hint bar, Settings, backup, the manual | [Nine suite](https://git.sr.ht/~timofurrer/nine) at `ab73f97`, **unchanged** |
| `contacts/` (`:contacts`) | `life.furrer.nine.contacts` | Contacts screens and provider access, used by C9, P9, M9 | Nine suite at `ab73f97`, **unchanged** |
| `kit/` (`:kit`) | `dev.g9.kit` | MediaStore photos and videos (folders, trash), day-grouped rows and day jumps, thumbnails, multi-select marks, a zoomable picture view; used by G9 and TG9 | ours |
| `update/` (`:update`) | `io.github.ninetailsflip.update` | `NineUpdates`: the phone's Settings updates every Nine app from GitHub Releases; `SetupChoices`, the look chosen in the phone's first-time setup | ours |

`core/` and `contacts/` stay exactly as upstream, so later versions can be copied over them.
`KNOWN_ISSUE_T9_IME.md` is upstream's note on the T9 input method capturing keys — every app that
types needs to know it.

### `update`

The phone's Settings updates every Nine app from one place: one list of the available updates, an
auto-update setting, and "check now". The apps don't check for updates themselves.

**An app that updates from GitHub** says so in its manifest, inside `<application>`:

```xml
<meta-data android:name="nine.update.repo" android:value="NineTailsFlip/<repo>" />
```

and adopts the look chosen in the phone's first-time setup from `Application.onCreate`, after
`Nine.init`:

```kotlin
SetupChoices.adopt(this)
```

Platform-signed apps (Settings, Lock, Setup) don't declare `nine.update.repo`: they update with the
ROM. Only repositories of the `NineTailsFlip` account count (`NineUpdates.OWNERS`), since Settings
installs without asking.

**Settings** uses `NineUpdates` (all of it blocking except the discovery; call it off the main
thread):

| Call | What it does |
|---|---|
| `NineUpdates.installedApps(context): List<UpdatableApp>` | The installed apps that declare `nine.update.repo`, by label |
| `NineUpdates.installedApp(context, packageName): UpdatableApp?` | One of them as installed now (after an install, say) |
| `NineUpdates.check(app, timeoutMs = 15_000): CheckResult` | Reads `github.com/<repo>/releases/latest/download/update.json` (not counted against GitHub's API limit) |
| `NineUpdates.checkAll(apps, parallelism = 4, timeoutMs = 15_000): List<AppCheck>` | `check` for each, in the same order |
| `NineUpdates.install(context, app, info, progress = { done, total -> }, cancelled = { false }): InstallOutcome` | Downloads the APK for the phone's ABI, checks its size and SHA-256, installs it with a `PackageInstaller` session for `app.packageName` |
| `NineUpdates.canInstallWithoutUser(context): Boolean` | Whether Settings holds `INSTALL_PACKAGES` |
| `NineUpdates.latest(repo)`, `updateJsonUrl(repo)`, `releasesUrl(repo)` | The latest `UpdateInfo` of a repository (null without a release), and its URLs |

- `UpdatableApp(packageName, label, versionCode, versionName, repo)`.
- `CheckResult`: `UpToDate(latest: UpdateInfo?)` (null: no release yet), `Available(info)`,
  `Failed(message)`. `AppCheck(app, result)`.
- `InstallOutcome`: `Installed`; `NeedsUser(confirm: Intent, sessionId)` (start `confirm`; what the
  user decides isn't reported, read the app again or watch the session); `Cancelled`;
  `Failed(message)`, a line fit for the screen.
- `UpdateInfo` (`versionCode`, `versionName`, `notes`, `apks`), `plainNotes(notes)` for the screen,
  `isCheckDue(lastCheckMs, nowMs)` and `NineUpdates.CHECK_INTERVAL_MS` for a daily schedule.

The session asks for `USER_ACTION_NOT_REQUIRED`: with `INSTALL_PACKAGES` (Settings, a privileged
app in the ROM's `privapp-permissions`) Android installs without a prompt; without it Android asks
the user (`NeedsUser`). Android itself refuses an APK for another package or signed with another
key. Settings declares `INTERNET`, `INSTALL_PACKAGES` and `QUERY_ALL_PACKAGES` itself.

The release workflow in [NineTailsFlip/.github](https://github.com/NineTailsFlip/.github) writes
`update.json` next to the APKs.

**Deprecated**, until every app has moved over: `Updates.init`, `UpdateActivity` and
`updatesSection` (the old per-app daily check, prompt and Settings → Updates). They still work,
and the module's manifest still adds what they need (`INTERNET`, `REQUEST_INSTALL_PACKAGES`,
`UPDATE_PACKAGES_WITHOUT_USER_ACTION`, `UpdateActivity`); all of it goes once no app calls them.

`SetupChoices` adopts the font and hint bar the phone's first-time setup serves
(`io.github.ninetailsflip.setup.choices`), once per revision, into the app's own Settings → Theme.

## Usage

Add the submodule and the modules you need:

```bash
git submodule add https://github.com/NineTailsFlip/nine-core.git nine-core
```

```kotlin
// settings.gradle.kts — the modules depend on each other by these names
include(":core")
project(":core").projectDir = file("nine-core/core")
include(":kit")
project(":kit").projectDir = file("nine-core/kit")
include(":update")
project(":update").projectDir = file("nine-core/update")
// C9, P9, M9:
include(":contacts")
project(":contacts").projectDir = file("nine-core/contacts")
```

An app with `:contacts` also needs `android.experimental.enableTestFixturesKotlinSupport=true` in
`gradle.properties`. Every app adopts the setup's look, and an app updated from GitHub declares its
repository (see [`update`](#update)):

```kotlin
SetupChoices.adopt(this)   // Application.onCreate, after Nine.init
```

```xml
<!-- AndroidManifest.xml, inside <application> -->
<meta-data android:name="nine.update.repo" android:value="NineTailsFlip/<repo>" />
```

After a change here, push it, then in each app: `git -C nine-core pull` and commit the new
pointer.

## Building

Requirements: JDK 17+, Android SDK (platform 34), `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest lintDebug
```

## Updating from upstream

When `~timofurrer/nine` moves on, copy its `core/` and `contacts/` over these folders as they
are, run the tests, and bump the submodule in each app.

## Contributing

Issues and pull requests are welcome; see
[CONTRIBUTING](https://github.com/NineTailsFlip/.github/blob/main/CONTRIBUTING.md). Changes to
`core/` and `contacts/` belong upstream: <https://todo.sr.ht/~timofurrer/nine>.

## License

GPL-3.0-or-later — see [LICENSE](LICENSE). `core/` and `contacts/` are GPL-3.0, © Timo Furrer
and the Nine contributors.
