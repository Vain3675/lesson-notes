# Lesson Notes (Android)

Record a lesson, get a live transcript on the phone, and have Claude turn it into notes using your own API key.

## Get the APK

**Option A: GitHub builds it for you (nothing to install)**

1. Create a new repository on github.com and upload the contents of this folder (keep the `.github` folder).
2. Open the repository's **Actions** tab. The "Build APK" run starts on upload; you can also start it with **Run workflow**.
3. When it finishes, open the run and download **LessonNotes-apk** from Artifacts. Unzip it to get `app-debug.apk`.
4. Copy the APK to your phone and open it. Android will ask you to allow installing from that source.

**Option B: Android Studio**

Open this folder in Android Studio, let it sync, then choose Build > Build APK(s).
Or from a terminal with the Android SDK installed: `./gradlew assembleDebug`.
The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## First run

1. Open Settings in the app and paste your Claude API key (create one at console.anthropic.com).
2. Tap "Record a lesson", then the microphone. Allow microphone access.
3. Tap "Finish and make notes" at the end.

## How it works

- Speech is turned into text by the phone's own speech recognition service (Google's, on most phones). Audio is not saved, only the transcript.
- The transcript is sent to the Claude Messages API with your key, and the notes come back as Markdown.
- Lessons are stored in the app's private storage. The API key is encrypted with the Android Keystore.

## Limits

- Keep the app open and on screen while recording; recognition pauses if you leave the app. The screen is kept awake for you.
- Media volume is muted while recording so the recogniser's restart beep is not heard in class.
- Recognition quality depends on how close the phone is to the speaker. You can fix the transcript on the Transcript tab and tap Rewrite.
- Requires Android 8.0 or newer.
