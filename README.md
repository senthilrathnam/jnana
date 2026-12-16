# Jnana

**Practise interviews, oral exams and talks, and see how you came across.**
Jnana records a conversation on a Samsung Galaxy Watch or your phone, transcribes it on the phone, and
(with the watch) shows how your body reacted: heart rate, heart-rate variability, skin temperature and movement.
It then marks the moments where you got tense, spoke too fast, stumbled or used filler words, right on the transcript.
You can tap any line to hear how it sounded.

Everything stays on your phone. Transcription runs locally (whisper.cpp); the app has no internet permission.
The one download, the speech model, goes through Android's download manager.

> Mood estimates come from body signals, which show arousal, not which emotion. Excitement and nerves look alike.
> This is a practice aid, not a medical device.

## What you need

| | |
|---|---|
| Phone | Android 11+ (tested on Galaxy S26 Ultra, Android 17). 64-bit (arm64). About 400 MB free. |
| Watch (optional) | Samsung Galaxy Watch on Wear OS 4+ (tested on Galaxy Watch7, Wear OS 6). |
| Health readings | Samsung's Health Platform **developer mode** on the watch (see below). Without it the watch records audio only. |

Without a watch, Jnana records with the phone's mic or a Bluetooth headset (audio only).

## Install

Download both APKs from the [Releases](../../releases) page. They're signed with the same key, which the phone and
watch apps need in order to talk to each other.

### Phone
Open `Jnana-<version>-phone.apk` on the phone and allow installing from your browser or file manager when asked.
On first launch, tap **Download on Wi-Fi** to fetch the speech model (190 MB, Whisper small.en from Hugging Face,
checked against a fixed SHA-256).

### Watch
Wear OS has no file manager installer, so the watch app goes on over wireless ADB from a computer with
[platform-tools](https://developer.android.com/tools/releases/platform-tools):

1. On the watch: Settings → About watch → Software → tap **Software version** 5 times to unlock Developer options.
2. Developer options → turn on **ADB debugging** and **Wireless debugging** (watch and computer on the same Wi-Fi).
3. Wireless debugging → **Pair new device**, then on the computer:
   ```
   adb pair <address-shown-on-watch>      # enter the pairing code
   adb connect <address-shown-on-watch>
   adb install Jnana-<version>-watch.apk
   ```
4. Turn Wireless debugging off again afterwards.

### Health readings (watch)
Samsung only lets approved partner apps read the watch's health sensors. For personal use, turn on developer mode:
on the watch, Settings → Apps → **Health Platform**, tap the title about 10 times until **[Dev mode]** appears.
Without it, recordings still work but have no heart-rate or temperature data.

## Using it

- **Phone:** tap **● Record**. If a watch or Bluetooth headset is available it asks which to use. With the watch you
  choose the health readings (heart rate & HRV and movement are on by default; skin temperature is optional).
  Health readings are only recorded while the watch is worn snugly on the wrist.
- **Watch:** open Jnana, toggle HR / Temp / Move around the Start button, tap **Start**. There's also a Tile.
- Recording is never hidden: the watch shows the mic indicator and an ongoing notification; the phone shows
  Android's mic indicator and a notification with Stop.
- Each session shows **Mood** and **Health** (collapsed summaries) and the **conversation**, with problem lines marked
  (Tense, Fillers, Repetition, Fast, Slow). **Flagged only** jumps between them. Tap a line to play it, long-press to
  delete it; 🗑 deletes a whole recording.
- **Sensitive information:** lines that seem to contain card, account or ID numbers, passwords and one-time
  codes, email addresses, phone numbers or street addresses are marked in pink. A banner counts them, and
  you can show only those lines or hide them (••••), for example before showing your screen to someone. It's
  pattern matching on the phone, so it can miss things or flag harmless ones.

**Recording other people:** many places require everyone's consent to record a conversation. Tell people first.

## Build from source

Requirements: Android Studio (with NDK and CMake from the SDK Manager), JDK 17+ (Studio's bundled JBR works).

1. **whisper.cpp** (speech-to-text, MIT):
   ```
   git clone --depth 1 https://github.com/ggml-org/whisper.cpp third_party/whisper.cpp
   ```
2. **Samsung Health Sensor SDK:** download the `.aar` from
   [developer.samsung.com/health/sensor](https://developer.samsung.com/health/sensor) (accept Samsung's terms) and put it
   in `wear/libs/`. It isn't included here; its licence doesn't allow redistributing it. Without it the watch app builds
   and records audio only.
3. Build: `./gradlew assembleDebug` (Windows: `gradlew.bat`). Install the phone and watch APKs **from the same build
   machine**, since both must be signed with the same key.
4. Release builds: put a keystore and `signing/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`,
   `keyPassword`) in `signing/`, then `./gradlew assembleRelease`. Without it, release builds use the debug key.

Toolchain: AGP 9.5, Kotlin 2.4, Gradle 9.9, compileSdk 37.1, NDK 30, CMake 4.1.

## How it works

```
watch (wear/)                                       phone (mobile/)
mic 16 kHz ─► energy VAD ─► speech segments          ┌─ Opus ─► sessions/<id>/seg_N.opk ─► whisper.cpp ─► transcript
   ─► Opus 20 kbps ─┐                                │
Samsung Health SDK: HR + IBI, skin temp ┼─► spool file ═ Data Layer channel ═► ingest ─┤
accelerometer: movement level           │  (resumes after drops, phone acks)          └─ HR / IBI / temp / motion ─► Room DB
                     one clock: watch wall time               mood analysis ─► timeline UI, playback
```

- `shared/`: framed wire protocol, feature flags, the VAD → Opus pipeline used by both watch and phone recording.
- `wear/`: recorder service, spool + resumable link, Samsung sensor source, Tile, start/stop requests from the phone.
- `mobile/`: ingest, transcription (`transcribe/`), mood + per-line review (`mood/`), phone recording (`record/`), UI.
- The watch writes every frame to a spool file before sending. The phone acknowledges what it stored, so a dropped
  connection resumes where it left off, and unsent sessions go with the next recording.
- Mood: each 30 s window is compared with your calm level (the calmest still minute, or a baseline learned over
  sessions): heart-rate rise, HRV drop, falling skin temperature, speaking rate and filler words. High wrist movement
  is labelled "Moving" rather than stress.
- ECG support exists in the code (`Features.ECG_ENABLED`) but is switched off in this release.

## Known limitations

- Whisper tends to tidy up "um"/"uh", so some fillers are missed.
- The watch app must be installed over ADB.
- Health readings need Health Platform developer mode (or Samsung partner approval).
- English only (small.en model).

## Licence and credits

Jnana is released under the [MIT License](LICENSE).

- [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT) does the speech-to-text, built into the phone app.
- The speech model is OpenAI's Whisper small.en (MIT), in the ggml format published by the whisper.cpp project on Hugging Face.
- Samsung Health Sensor SDK, under Samsung's own licence: not in this repository, download it yourself (see *Build from source*).
- AndroidX, Jetpack Compose, Room and Google Play services Wearable, under the Apache License 2.0.

Not affiliated with or endorsed by Samsung or Google. Galaxy Watch is a trademark of Samsung Electronics.
