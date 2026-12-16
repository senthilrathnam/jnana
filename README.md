# Jnana

**Practise interviews, oral exams and talks, and see how you came across.**
Jnana records a conversation on a Samsung Galaxy Watch or your phone, transcribes it on the phone, and
(with the watch) shows how your body reacted: heart rate, heart-rate variability, skin temperature and movement.
It then marks the moments where you got tense, spoke too fast, stumbled or used filler words, right on the transcript.
You can tap any line to hear how it sounded.

Everything stays on your phone. Transcription runs locally (whisper.cpp). The app uses the internet only once, to download the speech model; recordings and transcripts never leave your phone.
The one download, the speech model, goes through Android's download manager.

> Mood estimates come from body signals, which show arousal, not which emotion. Excitement and nerves look alike.
> This is a practice aid, not a medical device.

## Supported devices

### Phones

| Phone | Supported? |
|---|---|
| Android phone, any brand (Samsung, Pixel, OnePlus, Motorola, Xiaomi…), **Android 11 or later, 64-bit** | ✅ Yes |
| Older Android (10 or earlier) or 32-bit phones | ❌ No |
| iPhone | ❌ No (Jnana is Android only) |

The phone needs about 400 MB free: about 200 MB for the speech model, plus the recordings (about 9 MB per hour).

### Watches

| Watch | Supported? | What you get |
|---|---|---|
| **Samsung Galaxy Watch4 or newer** (Watch4, 5, 6, 7, Ultra, 8… on Wear OS), **Health Platform developer mode ON** | ✅ Full | Audio, heart rate **and HRV**, skin temperature (Watch5 and newer), movement |
| **Samsung Galaxy Watch4 or newer**, developer mode OFF | ✅ Partial | Audio, heart rate (no HRV), movement |
| **Other Wear OS 3+ watches** (Google Pixel Watch, TicWatch, Fossil, OnePlus Watch 2…) | ✅ Partial | Audio, heart rate (no HRV), movement. Not tested on these yet. |
| Galaxy Watch3 or older (Tizen), Galaxy Fit | ❌ No | These don't run Wear OS apps |
| Apple Watch, Garmin, Fitbit, Amazfit, Huawei, Withings | ❌ No | These don't run Wear OS apps |
| No watch | ✅ Phone only | Record with the phone mic or a Bluetooth headset; no health data |

- **HRV** (heart-rate variability) needs beat-to-beat timing, which only Samsung's sensor library provides,
  and only with developer mode on. Without HRV, the mood estimate relies on heart rate, speech and movement.
- The watch must be paired with the phone in the usual way (Galaxy Wearable app for Galaxy Watches, Pixel Watch
  app or Wear OS app for others). A Galaxy Watch works with non-Samsung Android phones.
- Health readings only come while the watch is worn snugly on the wrist.

## Install

Download both APKs from the [Releases](../../releases) page. Always install the phone and watch apps **from the
same release**: they're signed with the same key, and they only connect to each other when they match.

### Phone
1. Open `Jnana-<version>-phone.apk` on the phone. Allow installing apps from your browser or file manager when asked.
   (Samsung phones: if **Auto Blocker** is on, it blocks this; turn it off in Settings → Security and privacy →
   Auto Blocker, install, then turn it back on.)
2. Open Jnana and tap **Download on Wi-Fi** to fetch the speech model (190 MB, Whisper small.en from Hugging Face,
   checked against a fixed SHA-256). It only downloads once.
3. Tap **● Record** and allow the microphone (and notifications) when asked.

### Watch
Watches can't install a downloaded app file, so the watch app goes on from a computer (Windows, Mac or Linux)
over Wi-Fi, using Google's free [platform-tools](https://developer.android.com/tools/releases/platform-tools) (`adb`).
Put the watch and the computer on the same Wi-Fi network.

1. **Developer options:** on the watch, Settings → About watch → Software information → tap **Software version**
   5 times (Pixel Watch: Settings → System → About → tap **Build number** 7 times).
2. Settings → Developer options → turn on **ADB debugging** and **Wireless debugging**.
3. Wireless debugging → **Pair new device**. The watch shows an address and a pairing code. On the computer:
   ```
   adb pair <address-shown-for-pairing>        # type the pairing code when asked
   adb connect <address-shown-on-the-Wireless-debugging-screen>
   adb install Jnana-<version>-watch.apk
   ```
4. Open Jnana on the watch and allow the microphone and body sensors when asked.
5. Turn **Wireless debugging** off again afterwards (you can turn Developer options off too).

### Galaxy Watch: turning on full health readings (HRV and skin temperature)
Samsung only lets approved partner apps read the detailed sensors. For your own use you can switch on
**Health Platform developer mode**:

1. On the watch: Settings → Apps → **Health Platform** (on some versions: Settings → Apps → See all apps →
   Health Platform).
2. Tap the **Health Platform** title at the top about **10 times** until **[Dev mode]** appears next to it.
3. Restart Jnana on the watch.

Leave it on while you use Jnana; if you turn it off, Jnana falls back to basic heart rate (no HRV, no skin
temperature). If you don't see [Dev mode] appear, update Health Platform from the Galaxy Store and try again.

On other Wear OS watches there's nothing to switch on: heart rate comes from Wear OS itself.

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
   in `wear/libs/`. It isn't included here; its licence doesn't allow redistributing it. Without it the watch app still
   builds, with heart rate from Wear OS Health Services only (no HRV or skin temperature).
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
- Heart rate: Samsung Health Sensor SDK first (HR + beat intervals, skin temperature). If it isn't available
  (not a Galaxy Watch, developer mode off, or no data within 25 s), Wear OS Health Services takes over for heart
  rate only (`wear/.../sensors/HealthServicesHeartRate.kt`).
- ECG support exists in the code (`Features.ECG_ENABLED`) but is switched off in this release.

## Known limitations

- Whisper tends to tidy up "um"/"uh", so some fillers are missed.
- The watch app must be installed over ADB (it isn't on the Play Store).
- HRV and skin temperature need a Galaxy Watch with Health Platform developer mode (or Samsung partner approval).
- Heart rate on non-Samsung watches hasn't been tested on real hardware yet. Reports welcome.
- English only (small.en model).

## Licence and credits

Jnana is released under the [MIT License](LICENSE).

- [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT) does the speech-to-text, built into the phone app.
- The speech model is OpenAI's Whisper small.en (MIT), in the ggml format published by the whisper.cpp project on Hugging Face.
- Samsung Health Sensor SDK, under Samsung's own licence: not in this repository, download it yourself (see *Build from source*).
- AndroidX, Jetpack Compose, Room and Google Play services Wearable, under the Apache License 2.0.

Not affiliated with or endorsed by Samsung or Google. Galaxy Watch is a trademark of Samsung Electronics.
