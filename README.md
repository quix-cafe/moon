# Moon

An Android home-screen widget showing the moon as it looks right now, using real imagery: 59 frames
(one every 12 hours across a lunation) from `Lunar_libration_with_phase_Oct_2007.gif`, bundled as
`app/src/main/assets/phases/*.webp`. The widget shows the frame whose phase best matches today.

Regenerate the frames with `python3 tools/extract_frames.py Lunar_libration_with_phase_Oct_2007.gif`.

- Phase: Meeus, *Astronomical Algorithms* ch. 48 (good to well under a degree).
- Updates hourly, after the clock or timezone changes, when the widget is resized, and whenever you open the app.
- Tap the widget to open the app: big moon, phase name, % illuminated, age, and a calendar of the
  two weeks either side of today with a thumbnail per day; new- and full-moon days are outlined.
  Drag sideways anywhere to scrub through time: centre-to-edge is a week (left = later); the moon
  updates in place as you drag and snaps to the nearest day on release. Tap a calendar day to jump to it; tap the moon to return to today.

## Build

Open this folder in Android Studio and click Run. Or, with an Android SDK and Gradle 8.10+ installed:

    gradle wrapper && ./gradlew installDebug

Then long-press the home screen, open Widgets, and add **Moon phase**.
