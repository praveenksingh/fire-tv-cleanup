# Shared rules for the cleanup pass (all three engineers)

Repo: TVLauncherIPTV, Android TV / Fire TV launcher + IPTV player, package `com.gathin.tvhome`, plain Java 17, no Kotlin.
Source: `launcher/app/src/main/java/com/gathin/tvhome/`, tests: `launcher/app/src/test/java/com/gathin/tvhome/LogicTest.java`.
Target device: Fire TV Stick 4K 1st gen (AFTMM), Fire OS 6 / Android 7.1.2 (API 25), ~1.5 GB RAM. minSdk 25, targetSdk 29.

## Goal
Fix the verified bugs/risks, delete verified dead code, remove duplication, and split oversized files in YOUR area only.
**No intended change in behaviour or look** unless it is fixing a bug listed in your brief. Read `notes/CONTEXT.md`
section 3 (Rules) and 6 (decisions) once; the design rules there still apply (white selected controls with dark ink,
three motion timings `Ui.FOCUS_MS/REVEAL_MS/MOVE_MS`, Left/Right never leave a screen's content, etc.).

## Hard rules
1. **Only edit the files you own** (listed in your brief). You may READ anything.
   - `Kit.java` and `Ui.java` are owned by the launcher engineer. Others must not edit them; if you need a helper, put it in a file you own (or a new file you create).
   - Never change or remove a non-private method/field signature that another area's file calls. Check with `grep -rn` across `launcher/app/src/` before changing anything non-private. Adding new methods is fine.
   - `LogicTest.java` is shared: only touch tests for your own classes, keep edits local to those tests.
2. **Never** print/log/copy IPTV credentials, never `cat` `shared_prefs/iptv.xml`. Do not touch the Fire TV (no adb, no install). This is a code-only pass.
3. Keep the **on-device test hooks** (Intent extras like `snapshot`, `test_*`, `menu`, `section`, `item`, `find`, `closepicker`, `panel`, `today`, `search`, `edit`, `transfer`, the `com.gathin.tvhome.AUDIT` broadcast). The owner's audit tooling depends on them. You may move them into a helper class, but they must keep working exactly.
4. Keep `HomeRedirectService` (used on Fire OS 8 sticks) and `HomeWatchService`/`ShellMain`/`LocalAdb`/`HomeCover` behaviour.
5. Use the shared HTTP helper `Net.java` (already committed: `Net.get`, `Net.post`, `Net.bytes`, `Net.save`, `Net.open`, `Net.read`, caps `TEXT_CAP` 8 MB / `IMAGE_CAP` 3 MB) for HTTP in your files instead of hand-rolled `HttpURLConnection`. Big provider downloads must stream to disk (`Net.save`) or use a cap large enough not to break 60k+-title catalogues; do not shrink anything that works today below what real data needs.
6. Dead code: before deleting anything, prove it has no callers with `grep -rn '<symbol>' launcher/app/src/` (also check XML layouts and reflection/`getIdentifier` string lookups). If in doubt, keep it.
7. Splitting files: move code into new package-private classes in the same package; keep names/comments; prefer moving whole cohesive methods with their fields. No new libraries. Aim for no file over ~1,500 lines in your area, but correctness beats line counts.

## Build & verify (must pass after every logical step, and before you report)
```
cd launcher
[ -f local.properties ] || echo "sdk.dir=/opt/homebrew/share/android-commandlinetools" > local.properties
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ./gradlew testDebugUnitTest assembleDebug --console=plain -q
```
Gradle needs `~/.gradle`, so run it with `BypassSandbox: true`. All 54 existing tests must keep passing; add JVM tests for pure logic you fix where cheap (e.g. SQL chunking).

## Git
You are in your own working copy. Create and work on your own branch (named in your brief) off the current HEAD
(`cleanup-pass`). Commit in small logical steps with clear messages (phase 1: fixes, phase 2: dead code, phase 3: dedup/splits). Git writes may need `BypassSandbox: true`. Do not push. Do not merge other branches.

## Report back
When done, send ONE message to the coordinator: branch name, list of commits, what was fixed/deleted/split (with
LOC before/after per file), anything you deliberately skipped and why, and anything that needs on-device checking.
