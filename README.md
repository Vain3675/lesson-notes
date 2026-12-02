# Lesson Notes

An Android app that records lessons and turns them into study notes, plus the small server it talks to.

- `app/` is the Android app (plain Java, no third-party libraries).
- `server/` is the API, a Cloudflare Worker. It holds the provider keys, sends recordings to AssemblyAI for transcription, asks Claude for the notes, and enforces usage limits.
- `.github/workflows/build.yml` tests and deploys the server, then builds the APK with the server's address built in and publishes it on the Releases page.

## How a lesson flows

1. The app records audio in a foreground service, so it keeps going with the screen off.
2. On "Finish and make notes" the audio is uploaded to the server.
3. The server forwards it to the transcription service and the app polls until the transcript is ready.
4. The app asks the server for notes; the server calls Claude and returns Markdown.

Transcripts and notes are stored on the phone. The server stores only usage counters.

## One-time setup

Add these under the repository's Settings > Secrets and variables > Actions > New repository secret:

| Secret | Where it comes from |
|---|---|
| `CLOUDFLARE_API_TOKEN` | Cloudflare dashboard > My Profile > API Tokens > Create Token > "Edit Cloudflare Workers" template |
| `ANTHROPIC_API_KEY` | console.anthropic.com > API keys |
| `ASSEMBLYAI_API_KEY` | assemblyai.com dashboard |
| `CLOUDFLARE_ACCOUNT_ID` | Only needed if the token can reach more than one Cloudflare account |

Before the first deploy, open "Workers & Pages" once in the Cloudflare dashboard so your account gets its `workers.dev` address.

Then run the "Build APK" workflow from the Actions tab. Without the secrets the workflow still builds the app, but with no server address built in.

## Limits and costs

Set in `server/wrangler.toml`:

- `FREE_MINUTES_PER_MONTH`: recording minutes each install may transcribe per month (120).
- `DAILY_CAP_MINUTES`: total minutes across all users per day, as a safety stop on spending (600).
- `NOTES_PER_DAY`: notes requests per install per day (40).
- `NOTES_MODEL`: the Claude model that writes the notes (`claude-haiku-5-5`).

## Own-key mode

If someone enters their own Claude API key in the app's Settings, the app skips the server: it transcribes live with the phone's speech recogniser and calls Claude directly. This mode needs the app on screen while recording.

## Not built yet

- Paid subscriptions (Google Play Billing) and server-side checking of purchases. Until then every install gets the free monthly minutes.
- Sign-in. Usage is counted per install by a random ID, which a determined person could reset; the daily cap is the backstop.
- A reviewed privacy policy. `PRIVACY.md` is a draft.

## Development

`cd server && npm test` runs the server tests. `./gradlew assembleDebug` builds the APK.
