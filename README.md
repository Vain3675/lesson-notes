# Lesson Notes

A free Android note taker for students. Record a lesson, get an accurate transcript, and turn it into notes, quizzes and flashcards with Claude using your own API key.

**Download (stable):** https://github.com/Vain3675/lesson-notes/releases/download/latest/LessonNotes.apk
**Test build (newest, may have bugs):** https://github.com/Vain3675/lesson-notes/releases/download/test/LessonNotes-test.apk

## What it costs

- **Transcription: free.** Whisper runs on your phone, or optionally on Groq's free tier. The phone's built-in recognition is free too.
- **Notes, quizzes, flashcards, Ask and Catch me up use your Claude API key, which Anthropic bills you for.** A typical one-hour lesson costs under a cent with Haiku 5.5 and a few cents with Sonnet 5.5. The app shows an estimate for every lesson and before each quiz or flashcard batch, and retaking a saved quiz or reviewing cards is free.

## Features

**Recording**
- Keeps recording with the screen off, in other apps, or on other screens of the app, with a "Recording" notification (Pause, ★ Important). Only the red stop button ends it.
- Three transcription engines: Whisper on the phone (free, offline, private), Whisper via Groq (free key, most accurate), or the phone's built-in recognition.
- Audio is saved to the phone as it's recorded and kept until it's transcribed. If the app crashes or Android closes it, the next launch recovers the transcript and any untranscribed audio and finishes the job. (The built-in recognition keeps no audio, so only its text can be recovered.)
- "Save now, transcribe the rest later" when you stop: the lesson is saved straight away and the remaining audio is transcribed in the background.
- Cuts audio at natural pauses, boosts quiet speakers, skips silence, and adds a timestamp to each paragraph.
- Notices when a call or another app takes the microphone, pauses itself if storage runs low, and shows how far behind the transcript is.
- Teacher emphasis ("this will be on the test", "make sure you know"…) is highlighted live; Catch me up summarises the last few minutes.

**Notes**
- Seven styles: detailed notes, short summary, study guide, Cornell notes, exam prep, lecture outline, key terms & formulas.
- Notes stick to what was said: unclear parts are flagged, anything Claude adds is labelled "Added", and a "Check these" section lists garbled parts with timestamps.
- "⭐ Likely test material" collects what the teacher emphasised, without pretending to know the real exam.

**Studying**
- Quizzes: multiple choice, true/false, fill in the blank and short answer; choose the number of questions, difficulty and topic; exam mode; retry the ones you missed; score history.
- Flashcards with spaced repetition (Again / Hard / Good / Easy), starring, reversing, editing, adding cards, decks for a whole subject, and export/import that works with Anki.
- Ask: chat about a lesson. PDF export and sharing.

**Organising**
- Subjects with their own instructions for Claude, favourites, pinned lessons, tags (search `#tag`), and search across everything.
- Combine notes from several lessons, or build an exam review.
- Import transcripts from .txt, .md, .srt, .vtt or .docx files.

## Setup

Open Settings in the app:
- **Claude API key** from console.anthropic.com (pay as you go). Haiku 5.5 is the cheapest model; Sonnet 5.5 is the default.
- **Transcription**: "Whisper on this phone" is the default. Download the model once (Base 60 MB or Small 190 MB; the app suggests one for your phone). Optionally add a free Groq key from console.groq.com instead.
- For the most reliable screen-off recording, tap "Make recording more reliable with the screen off" and set the app's battery use to Unrestricted.

## Building

GitHub Actions builds every push. `main` publishes the stable download; `dev` publishes the test build. Locally: `./gradlew assembleDebug` (needs the Android SDK, NDK 27 and CMake 3.22).

On-phone Whisper is whisper.cpp v1.9.6, compiled for 64-bit ARM phones with fp16 and dot-product support (most phones from 2019 on); the app checks the processor before using it.

## The server folder

`server/` holds a Cloudflare Worker from an earlier design that transcribed audio with a shared key. The current app doesn't use it.
