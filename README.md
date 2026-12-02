# Lesson Notes

An Android note taker for students. It transcribes lessons on the phone and uses Claude, with your own API key, to turn them into notes, quizzes and flashcards.

**Download:** https://github.com/Vain3675/lesson-notes/releases/download/latest/LessonNotes.apk

## Features

**Recording**
- With a free Groq key, lessons are transcribed by Whisper large-v3: audio is recorded in the background, cut into ~30 second pieces at pauses, and each piece is sent to Groq. Pieces wait on the phone and retry if the connection drops.
- Without a Groq key, the phone's own speech recognition is used.
- Keeps recording with the screen off, in other apps, or while you use other parts of this app. A "Recording" notification has Pause and Mark important buttons; a red bar on every screen takes you back.
- Recording only stops when you press the red stop button.
- ★ Important button to flag the moment the teacher says something that matters.
- Teacher cues such as "this will be on the test" and "make sure you know" are detected and highlighted automatically.
- Catch me up: Claude summarises the last few minutes if you zoned out.
- Saved every few seconds, so a crash or flat battery doesn't lose the lesson.

**After the lesson**
- Notes stream in as Claude writes them: detailed notes, short summary, study guide or Cornell notes.
- A "⭐ Likely on the test" section and ==highlighted== key facts.
- Ask: chat with Claude about the lesson.
- Interactive multiple-choice quiz with scores and best score.
- Flip-card flashcards.
- Export as PDF through the print screen, or share as text.

**Across lessons**
- Subjects, each with its own instructions for Claude (e.g. "always include formulas").
- Search across every transcript and note.
- Combine notes: merge several lessons into one clean set of notes, or build an exam review with practice questions.
- Import transcripts from .txt, .md, .srt, .vtt or .docx files, or paste text.
- Estimated Claude cost per lesson and in total.

## Setup

Install the APK and open Settings:
- Claude API key from console.anthropic.com (pay as you go). Haiku 5.5 is the cheapest model; Sonnet 5.5 is the default.
- Groq API key from console.groq.com (free, no card) for accurate transcription. The free tier allows about 8 hours of audio a day.

## Building

GitHub Actions builds the APK on every push and publishes it at the link above. Locally: `./gradlew assembleDebug`.

## The server folder

`server/` holds a Cloudflare Worker from an earlier version that transcribed audio in the cloud with a shared key. The current app doesn't use it; it's kept in case that mode comes back.
