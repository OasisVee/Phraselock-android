# PhraseLock for Android

An Android port of [PhraseLock](https://github.com/nanana677777/phraselock) (MIT, © nanana677777): every time you
unlock the phone, a full-screen typing challenge appears and you have to type the phrase before you can use the phone.

> Personal discipline tool, **not** a security feature. Android never lets an ordinary app block the
> notification shade, power menu or a reboot, and that is deliberate.

## How it works

| Piece | What it does |
|---|---|
| `UnlockService` | Foreground service that registers a runtime receiver for `ACTION_USER_PRESENT` (sent whenever the keyguard is dismissed). That broadcast can't be declared in the manifest on modern Android, hence the service. |
| `LockOverlay` | Draws the challenge as a `TYPE_APPLICATION_OVERLAY` window (needs "Display over other apps"). An overlay, rather than an Activity, avoids Android's background-activity-start limits and stays on top if you press Home or open Recents. Back is swallowed. |
| `BootReceiver` | Restarts the service after reboot and shows the challenge right away (boot completes *after* the first unlock). |
| `PhrasesActivity` | Phrase manager for big lists: search, difficulty/category filters, sorting, a virtualized list, per-phrase edit/delete, paste-several, remove duplicates, delete-shown. |
| `MainActivity` | Settings: phrases (+ TXT/CSV/JSON import, same formats as the Windows app), rounds, difficulty, case, paste block, wait, attempts/lockout, theme, background image, schedule, emergency password, pause, stats. |

Ported from the Windows app: custom phrases + import, difficulty weighting, rounds, typo handling
(clear / keep the correct beginning), paste blocking, wait before typing, max attempts + lockout, schedule,
emergency password (PBKDF2) with "are you sure?" screens, pause, XP/level/first-try streak, themes, background image.

Not ported: multi-monitor, GIF backgrounds, sounds, tray, watchdog, hotkeys, focus sessions, theme packs.

## Build

**No Android Studio:** open *Actions → Build APK → Run workflow*, download the `phraselock-debug-apk`
artifact, and install `app-debug.apk` (allow "install unknown apps"). To publish a release, push a tag
in `vMAJOR.MINOR.PATCH` format (for example `v1.2.1`); the workflow attaches the APK to a GitHub release.
Configure the repository secret `DEBUG_KEYSTORE_BASE64` with a base64-encoded stable `debug.keystore`
(alias `androiddebugkey`, password `android`) before publishing releases, so users can install updates
over earlier versions.

**Android Studio:** open the folder, let it sync, Run.

## First-run setup

1. Open the app and tap **Allow "Display over other apps"** (required; without it nothing can be shown).
2. Allow notifications (Android 13+) so the ongoing notification and its **Pause** button are visible.
3. Exempt the app from battery optimization so the OS doesn't kill the watcher.
4. Set an emergency password and test it, then flip **Show the challenge after every unlock** on.
5. Use **Preview the challenge now** to try it without locking the phone.

## Safety

* The notification has **Pause 15 min** / **Resume**. The shade draws above the overlay, so this always works unless you
  turn it off in Safety settings. Leave it on until you trust your setup.
* If the service is stopped or crashes, the overlay disappears with it.
* Worst case: reboot into safe mode (disables third-party apps) and uninstall.
* Paste blocking blocks the paste menu and any single insert of 30+ characters; a keyboard's clipboard strip may
  still insert short phrases.
* Phrases can contain `|` when added or edited one at a time in the phrase manager. In **Paste several phrases** `|` separates phrase / category / difficulty; use a CSV/JSON import for bulk phrases that contain it.
* **Export phrases** (settings card or the phrase manager's ⋯ menu) saves TXT, CSV or JSON files that the importers can read back.
* Importing with **Import & add** (and pasting several) skips phrases already in the list, ignoring case.

## Notes

* targetSdk is 34 (minSdk 26). Foreground service type is `specialUse`.
* Overnight schedules (e.g. 22:00–06:00) work; the day filter applies to the current day.
* PhraseLock checks the latest GitHub release on launch and offers its release page when a newer APK is available.
