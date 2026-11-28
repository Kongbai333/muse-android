# Android native browser implementation plan

**Goal:** restore native mobile page zoom, an app-local account bubble, and toolbar-only immersion.
**Architecture:** keep MuseWeb's existing profile/route/worker ownership; use foreground WebSettings and native scale callbacks. Keep one WebView while changing toolbar visibility. A small native bubble owns drag positioning; MainActivity retains AccountChoices and switchQuickAccount.
**Spec:** dispatch task_835ced601aad / ctx_a0e0196fd155, based on exact 6e09cd7e09b10ab0707e03025f926a9abbcbc661.
**Stack:** Java Views / MobileUi, minSdk26, target35, AndroidX WebKit1.9.0.

## Constraints and decisions
- Existing independent Orca workspace verified clean at the required baseline; no additional workspace or worker.
- User explicitly authorizes direct implementation, no repeated design approval. No test framework/cases added, no CI changes. Build and task-local runtime probes only.
- Local candidate first; no version bump, commit, push or release before coordinator review.
- No CSS zoom, viewport rewriting, text zoom, Android View scaling, private Chromium APIs, account credentials or real network/clipboard use in probes.
- Reuse toolchain read-only; keep temporary SDK/emulator/probe artifacts in D:/orca-task-builds/android-80-native-browser.

## Implementation
- [x] Add AccountBubble using AccountFace/current global account, touchSlop, edge memory and safe bounds; wire lifecycle/theme/insets/sidebar/video.
- [x] Make existing quick menu choose above/below available space and constrain scrolling; add explicit immersion exit, sidebar and web tools access.
- [x] Persist immersion default false; hide native toolbar/progress layout without rebuilding/navigating WebView; back closes menu then exits immersion.
- [x] Replace WebPageZoom CSS implementation with observed native viewport scale, default migration and bounded button commands; respect gestures and actual engine limits. Record public API/provider boundary.
- [x] Build standalone candidate; use one headless Android emulator and targeted isolated fixture only. Save actual engine/version/viewport/native screenshots, identity/layout/focus/input/gesture observations, separate unverified limitations.
- [x] Save APK/hash/signature, full diff/source list and review report for coordinator; publication remains a separate reviewed phase.

## Review focus
Bottom-edge popup; keyboard/rotation safe bounds; busy generation/transfer guard; stale quota labels; navigation/gesture scale initialization and unsupported limits; same WebView and form across immersion/theme; no restored CSS preference multiplication.

## Ledger
2026-11-29: baseline and isolated branch verified. Existing v0.1.48 disables native gestures and injects CSS root zoom/observer. v0.1.47 left wide viewport/overview at defaults. Native API documentation permits gestures/zoomBy but clamps to page/engine limits; no desktop page-zoom method found in current public WebSettings or WebSettingsCompat references. Build SDK previously lacks platform-tools/emulator; attempting one task-local software emulator, without Windows virtualization changes.

2026-11-29: WHPX was actually installed/usable at execution time. Single task-local AOSP API30 x86_64 emulator, WebView83.0.4103.120, no phone or real credentials. Foreground native WebView and independent native reference both showed visualViewport scale 1 → 3.11628 via injected two-finger input; production sheet buttons 100 → 125 → 100, no root style changes. Wide page initial scale .32 is this page's 100%; restricted viewport rejects enlargement and actual readout remains100. Immersion retains WebView/document/form/focus and adds53 physical pixels. Main run05:25 targeted assertions,30 observations/environment,55 total records; normal/immersive/menu/IME/themes/rotation screenshots. Supplementary run06 confirms focused input survives real setting-button zoom and reset. Existing QuickSwitchCheck passed. No Robolectric or FakeWebView evidence used.

Limitations for review: this old provider has MULTI_PROFILE=false, so real cross-profile switching/parking could not be exercised; current-account shortcut and unchanged selection guards were checked. No authenticated Muse page, account routes, real generation or full media playback was accessed. Desktop layout/reflow zoom is not implemented. Check artifact report at D:/orca-task-builds/android-80-native-browser/report.md for exact boundaries and hashes. No version bump, commit, push or release in this phase.
