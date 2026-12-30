# Working in this repository

Vesti is a Compose Multiplatform app (Android, desktop JVM, wasm web). The
desktop host draws through Skia in an AWT window (X11; XWayland under Plasma),
so its UI has **no native widgets and no AT-SPI accessibility tree**. Select UI
nodes through Compose's own semantics tree, not through OS accessibility tools.

## Fast UI loop: headless Compose UI tests

Use the shared helper in `ui/src/jvmTest/kotlin/org/vestifeed/ui/test/VestiUiTest.kt`:

```kotlin
@Test
fun openEntry() = runVestiUiTest {            // 800x600, Density(1f) by default
    setContent { VestiApp(platform, db, "test") }
    waitUntil(5_000) {
        onAllNodesWithTag(TestTags.entry("entry")).fetchSemanticsNodes().isNotEmpty()
    }
    onNodeWithTag(TestTags.entry("entry")).performClick()
    onNodeWithTag(TestTags.ENTRY_TITLE).assertTextEquals("Kotlin news")
}
```

- `runVestiUiTest(width, height, density)` runs the real composition, layout and
  input pipeline in an offscreen Skia scene. It takes no display server, opens
  no window, and can run while the real app is open.
- Pass `Density(2.75f)` (or any scale) to cover fractional-Wayland/compact
  layouts without starting KWin or XWayland.
- Single test: `./gradlew :ui:jvmTest --tests 'org.vestifeed.ui.AppFlowTest'`
- All UI tests: `./gradlew :ui:jvmTest`

### Selectors: use `TestTags`

Tags live in `ui/src/commonMain/kotlin/org/vestifeed/ui/TestTags.kt`. When
adding test coverage for a control that has no stable handle:

1. Add a constant/helper to `TestTags`.
2. Attach `Modifier.testTag(TestTags.…)` to the clickable/scrollable/text node
   (place it on the node that owns the semantics action, not only a wrapper).
3. Select with `onNodeWithTag(TestTags.…)` / `onAllNodesWithTag(…)`.

Do not select by localized UI text or `contentDescription`: the test JVM uses
the system locale (often Russian here), and translations change. Text assertions
are fine on known seeded data (titles, body text).

### Input and assertions available

All standard `androidx.compose.ui.test` APIs work on the semantics tree:
`performClick`, `performMouseInput`, `performTouchInput`, `performTrackpadInput`,
`performKeyInput`/`pressKey` (shortcuts), `performTextInput`, `performScrollTo`,
`performScrollToIndex`; assertions `assertIsDisplayed`, `assertTextEquals`,
`assertTextContains`, `assertIsFocused`, `assertIsEnabled`, `assertDoesNotExist`.
`printToString()` / `printToLog()` dump the semantics tree when debugging.

### Screenshots and failure artifacts

- `./gradlew :ui:jvmTest -Pvesti.screenshots` makes tests call
  `saveScreenshotIfEnabled("name")` and writes PNGs to `ui/build/ui-screens/`.
- On any test failure the helper automatically saves
  `ui/build/ui-test-failures/<TestClass>.<testName>.png` and `.txt` (the latter
  is the full semantics tree at failure). Read these first when a UI test fails;
  they usually show the wrong screen/state immediately.
- `saveScreenshot(name)` saves unconditionally from a test if needed.

## When a headless test is not enough

The Compose test harness cannot see the OS host layer: real window/splash and
first-frame, single-instance file lock, file pickers, clipboard, audio, updater
replacement, `BrowserWindow`/KWin focus, actual compositor scaling. For those
use a small smoke check, not the inner loop:

- **Desktop binary, isolated:** since the window is X11/XWayland, Xvfb gives
  deterministic geometry and input without touching the user's desktop. Use a
  throwaway data/cache dir so the app does not share the real database or
  instance lock:
  ```bash
  XDG_DATA_HOME=$(mktemp -d) XDG_CACHE_HOME=$(mktemp -d) \
    xvfb-run -a -s "-screen 0 1280x800x24" ./gradlew :desktopApp:run
  ```
  Wait for the app's `vesti: first composition committed` line in the output,
  then drive it with `xdotool` (`search --name Vesti`, `getwindowgeometry`,
  `mousemove`/`click`/`key`/`type`) and capture with ImageMagick
  `import -window <id> out.png` (ImageMagick is installed; `xdotool` may need
  `pkexec pacman -S --needed xdotool`).
- **Real KDE/Wayland specifics only** (fractional scale reported by the
  compositor, real XWayland focus, KWin integration): run the app on the live
  session and use `ydotool` for input and `spectacle` for screenshots. This
  hijacks the real pointer/keyboard, so keep it rare and deliberate.
- Note `./devtools run` stops an already-running app instance and launches in
  the real session; prefer direct Gradle/Xvfb above for automated checks.

## Representative flow tests

`ui/src/jvmTest/kotlin/org/vestifeed/ui/AppFlowTest.kt` is the example to copy:
seeded in-memory SQLite database, `ConfTable.Backend.Embedded` with
`syncOnStartup = false` (no network), fake `VestiPlatform`, full
`VestiApp` → list → reader → back → search → result flow, plus a cards-layout
check at `Density(2.75f)`. For screen-level tests, existing patterns live in
`ui/src/jvmTest/kotlin/org/vestifeed/ui/screens/`.
