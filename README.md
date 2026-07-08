# Stone Vision Counter

An Android app that counts small stones/gems in a photo — point the camera
straight down at stones poured out on a table and get an instant count,
instead of counting by hand. Built for a precious-gems sorting workflow
(batches of up to ~200 small rough stones), but works for anything small,
countable, and roughly circular on a plain surface (coins, beads, seeds...).

Everything runs on-device: no server, no account, no network access, no
ongoing cost. The counting algorithm is classical computer vision (OpenCV),
not a trained ML model, so it needs no training data and works the same on
day one.

## How it works

1. Point the phone's camera straight down at the stones on a plain, matte,
   contrasting surface (a sheet of paper or a dark mat both work — light
   stones on a dark mat or dark stones on a light mat are both fine, the app
   detects which).
2. A live rough count is shown while you aim.
3. Tap the shutter to capture a full-resolution photo. The app analyzes it and
   marks every stone it found, with the final count in large type.
4. Missed a stone, or see a false marker? Tap the photo to add or remove a
   marker before saving. A sensitivity slider re-runs the detector if the
   count looks systematically off.
5. Save the count (with an optional batch label) to a local history you can
   revisit later.

## Getting the app onto a phone

This repo's CI builds a debug APK on every push. To install it:

1. Go to the repo's **Actions** tab on GitHub, open the latest successful
   **Build APK** run, and download the `stone-vision-counter-debug` artifact
   (it's a zip containing `app-debug.apk`).
2. Transfer the APK to the phone (email, cloud drive, USB) and open it. The
   phone will ask to allow installing from this source the first time —
   allow it, then install.
3. Grant camera access when the app asks.

Alternatively, open this repo in Android Studio and run the `app` module on a
connected device or emulator.

## Tips for best accuracy

- Use a plain, matte, single-color surface. Glossy/reflective surfaces and
  patterned backgrounds (wood grain, fabric) hurt accuracy.
- Spread the stones out somewhat — the app handles touching/overlapping
  stones well, but a single dense mountain of stones is harder than a
  loosely poured layer.
- Even, diffuse lighting beats a single hard light (which casts strong
  shadows and blown-out highlights). The torch button helps in dim rooms.
- If the count looks off, nudge the sensitivity slider on the result screen:
  higher finds more/smaller stones and splits clumps more eagerly; lower is
  more conservative. Tap-to-correct handles the rest.

## Repository layout

- `app/` — the Android app (Kotlin, Jetpack Compose, CameraX, OpenCV).
  - `vision/StoneCounter.kt` — the counting algorithm.
  - `camera/CameraScreen.kt` — live preview, capture.
  - `ui/ResultScreen.kt`, `ui/HistoryScreen.kt` — review/correct, and history.
  - `data/CountHistory.kt` — local JSON + thumbnail history store.
- `prototype/` — a Python/OpenCV prototype of the same algorithm
  (`count_stones.py`), used to develop and tune it quickly against sample
  photos and synthetic test images before porting to Kotlin. Keep the two in
  sync when tuning further — `StoneCounter.kt`'s doc comment tracks which
  branches of the prototype are actually active.
- `samples/` — real reference photos used as regression tests (see
  `samples/README.md` to add more).

## Developing further

**Algorithm changes**: iterate in `prototype/` first — it's Python, so the
feedback loop is seconds, not an APK rebuild.

```
cd prototype
pip install -r requirements.txt
pytest -q                              # accuracy tests, synthetic + real photos
python count_stones.py ../samples/*.png   # writes *.counted.png with markers
```

Once a change is validated there, port the equivalent change to
`app/src/main/kotlin/.../vision/StoneCounter.kt` (same pipeline, same OpenCV
calls, Kotlin syntax).

**Verifying the Kotlin port**: `StoneCounterTest.kt` runs the *actual* Kotlin
`StoneCounter` class on the JVM (not an emulator) against the real sample
photos, using a desktop OpenCV build (`org.openpnp:opencv`) with the same
`org.opencv.*` API as the Android build. This means algorithm regressions are
caught by `./gradlew testDebugUnitTest` without needing a device:

```
./gradlew testDebugUnitTest
```

**Building the APK locally**:

```
./gradlew assembleDebug
```

Requires JDK 17+ and the Android SDK (`local.properties` with `sdk.dir=...`,
or `ANDROID_HOME` set).
