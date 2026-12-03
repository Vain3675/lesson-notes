# Lesson Notes: project memory

Everything decided and built so far, so work can continue in a new chat without re-explaining. Paste or attach this file at the start of a new conversation.

## What it is

An Android note-taker app for students, inspired by "Summary AI Note Taker". It records lessons, transcribes them, and uses Claude (with the student's own API key) to write notes, quizzes and flashcards. It's a personal/fun project for the owner and friends, not a commercial launch (the owner said the app "won't go too far").

- Repository: https://github.com/Vain3675/lesson-notes (public, owner Vain3675)
- Stable download (from `main`): https://github.com/Vain3675/lesson-notes/releases/download/latest/LessonNotes.apk
- Test download (from `dev`): https://github.com/Vain3675/lesson-notes/releases/download/test/LessonNotes-test.apk
- Current stable version: 2.1. Version on dev: 3.0 (on-phone Whisper plus the 3.0 overhaul), not yet tested on a phone.

## Owner's rules (always follow)

- **Commits:** commit locally regularly. Push only for a breaking change or a finished, important feature. Never push in the middle of a debug session or while a feature still needs testing.
- **Branches:** work in progress goes on `dev`. GitHub builds `dev` and publishes it only as the separate "test" pre-release; `main` and the stable link change only once a feature works.
- **No AI attribution anywhere.** No "Co-Authored-By", no "Claude-Session" lines, no "Generated with Claude" text. Commits are authored as `Vain3675 <165389161+Vain3675@users.noreply.github.com>` (set in the repo's git config). History was rewritten once to remove earlier attribution; the original "Initial commit" was kept untouched.
- **Repo description ("bio"):** can't be changed through the coding session's GitHub access; the owner sets it in the About box. Suggested text: "Free Android note taker for students: record lessons, get accurate transcripts, and turn them into notes, quizzes and flashcards."
- Owner is learning app development (no college, learning with AI). Explain reasoning when useful; keep answers practical.
- Money is tight: keep costs minimal; prefer free options.

## How it's built and shipped

- Plain Java Android app, no third-party Java libraries. minSdk 26, targetSdk 34, AGP 8.9.1, Gradle wrapper 8.14.3.
- The coding sandbox has no Android SDK (Google download sites are blocked), so **GitHub Actions is the compiler**. Locally, Java is type-checked with `javac` against `android.jar` (from the Sable/android-platforms repo) using a generated stub `R` class. XML is checked for well-formedness and resource references.
- Workflow `.github/workflows/build.yml`: builds `assembleDebug` on pushes to `main` and `dev`. `main` publishes release tag `latest` (`LessonNotes.apk`); `dev` publishes pre-release tag `test` (`LessonNotes-test.apk`).
- The session's network proxy blocks downloading Actions artifacts and release files, so APKs can't be inspected locally; check build logs and artifact sizes through the GitHub API instead.
- Native code: `app/src/main/cpp/` builds whisper.cpp v1.9.6 (FetchContent from github.com/ggml-org/whisper.cpp) plus a JNI bridge `whisper_jni.c` into `liblessonnotes_whisper.so`. It is arm64-v8a only, compiled `-march=armv8.2-a+fp16+dotprod`, and forced to a Release build even inside debug APKs (Whisper is unusably slow unoptimised). Before loading the library, the app checks `/proc/cpuinfo` for `asimddp` and `fphp` so older phones don't crash. NDK 27.0.12077973 and CMake 3.22.1 are auto-installed on the runner.

## Features (stable 2.1 plus dev 2.2)

**Recording** (`LiveTranscribeService`, a foreground service of type microphone):
- Keeps recording with the screen off, in other apps, or on other screens of the app. A "Recording" notification has Pause and ★ Important buttons. Only the red stop button (with a confirmation) ends it. A red bar on every screen returns to the recording.
- Three transcription engines (Settings → Transcription):
  1. **Whisper on the phone** (dev, default): whisper.cpp with the base (60 MB) or small (190 MB) q5_1 model, downloaded once from huggingface.co/ggerganov/whisper.cpp. English-only `.en` models are used when the language is set to English. Free, offline and private; uses more battery.
  2. **Whisper via Groq**: free Groq key (console.groq.com, no card). Model whisper-large-v3. Free tier: 20 requests/min, 2,000/day, 7,200 audio-seconds/hour, 28,800/day (about 8 h). About 15 MB of data per hour.
  3. **Phone's built-in recognition**: `SpeechRecognizer` restarted in a loop. Least accurate; media volume is muted to hide its beep; some phones block it in the background.
- The Whisper engines cut audio into ~25–40 s pieces at pauses, skip near-silent pieces, boost quiet audio (up to 6x), feed the last ~400 characters as a prompt for continuity, and filter common Whisper hallucinations ("thank you for watching", etc.). Groq pieces are AAC-encoded, wait on disk and retry offline; when stopping offline the user can "Save without the missing parts".
- Teacher cues ("on the test", "make sure you know", "this is important"…) are detected and highlighted live; the ★ button inserts `[★ marked important]` into the transcript.
- "Catch me up" summarises the last ~900 words with Claude.
- The draft transcript is saved every 5 s and recovered as a lesson after a crash.

**After a lesson** (Claude Messages API, `ClaudeClient`, with streaming):
- Notes stream in. Styles: detailed, short summary, study guide, Cornell. Notes start with "⭐ Likely on the test"; key facts are wrapped in `==highlight==`.
- Ask (chat about the lesson, with prompt caching on the transcript), interactive quiz (forced tool call, 10 questions, best score saved), flip flashcards (forced tool call), PDF export via the print screen, share, rewrite, rename, change subject.
- Estimated cost per lesson and in total, from list prices (Haiku 5.5 $0.10/$0.50 per million tokens up to 100k prompt; Sonnet 5.5 $2/$10; Opus 5.5 $4/$20).

**Organisation:** subjects with per-subject instructions for Claude (long-press a subject chip), search, Combine notes (merged notes or exam review with practice questions), import transcripts (.txt .md .srt .vtt .docx or pasted text).

**Design (2.1):** light theme, indigo accent (#4F46E5), red record colour (#E5484D), vector icons, cards with note previews, bottom bar with a big record button, live level meter, segmented Notes/Transcript tabs.

## Code map (`app/src/main/java/com/lessonnotes/app/`)

- `MainActivity`: lesson list, search, subject chips, import, combine
- `RecordActivity`: recording screen; model download prompt; catch me up
- `LiveTranscribeService`: recording engines, chunking, uploads, finishing, notification
- `WhisperLocal`: on-phone Whisper (JNI), CPU check, model download
- `GroqClient`, `AudioCodec` (AAC/WAV/PCM), `LevelView` (meter)
- `LessonActivity`, `AskActivity`, `QuizActivity`, `FlashcardsActivity`, `SettingsActivity`
- `ClaudeClient` (streaming, tool use, cost), `Prompts` (every prompt), `NotesJob` (background notes)
- `Store` (one JSON file per lesson), `Draft` (crash recovery), `Prefs` (settings; API keys encrypted with the Android Keystore)
- `Markdown`, `Highlights`, `Importer`, `PdfExport`, `RecBar`, `Ui`, `Bg`
- `server/`: an unused Cloudflare Worker from an earlier "shared key" design (AssemblyAI + Claude with usage limits; 7 passing tests). Kept in case a paid version is ever wanted.

## Decisions and why

- **Own API key per user** rather than a shared server key: it's for friends, and avoids paying for others' usage.
- **Transcription**: the phone recogniser was too inaccurate, so Groq Whisper was added; then on-phone Whisper so there are no keys or limits at all. Running large-v3 on a phone isn't practical (1–3 GB, slow); a self-hosted GPU server costs money monthly.
- **Model advice**: Haiku 5.5 is good enough for notes from a clean transcript (under 1 cent per hour-long lesson); Sonnet 5.5 (about 6 cents) helps with messy transcripts and technical subjects; Opus 5.5 (about 11 cents) is the most expensive.
- **Budget advice given**: put $5 on the Anthropic console, auto-reload off, set a spend limit. Don't use savings.
- **Business context discussed**: Summary AI charges $8.99/week or $79.99/year with a 3-day trial. RevenueCat 2026 data: about 17% of new subscription apps reach $1k/month within two years, and the average app makes about $72/month after a year. Treat it as learning plus a cheap lottery ticket. If commercialised later: shared-key server, Google Play Billing (15% fee), privacy policy (`PRIVACY.md` is a draft), and sign-in.

## Version 3.0 (on dev)

Built from the owner's "Lesson Notes 3.0" spec (phases 1–7; the spec was cut off partway through phase 7, after "Pinned lessons", so later phases are unknown). The hard rule from that spec: **$0 additional cost**, no new external services, keep BYOK, keep Java, Claude, local Whisper, optional Groq, GitHub Actions and the Android Keystore, and never call Claude usage free.

What 3.0 added:
- **Recording:** audio is written continuously to `files/session/` (`live.pcm` plus numbered pieces with `.json` metadata) and deleted only after its text is saved. `Draft.recover` turns a crashed session into a lesson and moves untranscribed audio to `files/pending/<lessonId>/`; `PendingJob` transcribes it later and then writes notes. "Save now, transcribe the rest later" uses the same path. Also: AudioRecordingCallback detects a silenced microphone (calls; Android 10+), pauses below 40 MB free storage, warns below 150 MB at start, restores media volume after a crash, and Settings has a battery-optimisation shortcut.
- **Transcription:** adaptive noise floor; cuts after 400 ms of quiet once a piece is 20 s long, or at the quietest moment of the last 20 s once it reaches 40 s; `[m:ss]` timestamped paragraphs; the Whisper prompt is the subject name plus the last ~350 characters; hallucination filter; model recommendation (Small if 6 GB+ RAM and 8+ cores, else Base); threads = fast cores, 2–4; low-memory guard; catch-up time-left estimate. Shared code is in `Transcriber`, `Chunks` and `Device`.
- **Notes:** rules prompt (transcript is the source, `[unclear]`, "> 💡 Added:" for anything not from class, "⚠ Check these" section, no repetition, emphasis without exam claims); new styles exam prep, lecture outline, key terms & formulas; per-style max tokens.
- **Quizzes:** types mc/tf/blank/short (fuzzy matching for blanks, self-grading for short answers so there's no extra API cost), count, difficulty, topic, exam mode, retry missed, score history (`quizHistory`), cost estimate. Saved as `{settings, questions}`; old 2.x quizzes still load.
- **Flashcards:** `Srs` (simplified SM-2); star, reverse, edit, add, delete; subject decks (long-press a subject chip, or "All"); Anki-style tab-separated export/import through the system file picker; "Write more cards" keeps progress.
- **Organisation:** pinned lessons sort first, favourites chip, tags (`#tag` search). Subjects remain the folders.
- **Costs:** quizzes and flashcards now send the notes rather than the transcript when notes exist.

Not done in 3.0, deliberately:
- **Speaker diarization.** Reliable offline speaker separation needs a separate speaker-embedding model plus clustering; that's a big CPU, memory and download cost for uncertain accuracy on one phone microphone in a classroom. 3.0 does pause-based segmentation with timestamps first, as the spec allowed. Possible next step: an optional small embedding model via whisper.cpp's sherpa/tinydiarize-style approaches, with manual "Speaker 1/2" labels.
- Folders separate from subjects (subjects already act as folders).

## Status and next steps

1. **Test 3.0 on a phone** (test download link above): pick "Whisper on this phone", download the model, record a few minutes with the screen off; try pause/resume, a phone call during recording, stopping with "Save now, transcribe the rest later", a quiz of each type, and flashcard reviews.
2. If it works: merge `dev` into `main` and push (publishes stable 3.0).
3. If it's slow: consider the "base" model default (already), fewer threads, or a two-variant build (generic plus fp16/dotprod) for older phones.
4. Possible later work: speaker labels, audio playback synced to the transcript, translation, home-screen widget, Play Store release.
