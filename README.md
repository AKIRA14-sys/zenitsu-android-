# Zenitsu — Android app for NEXTVO Admin

The owner's pocket version of Zenitsu: sign in with the existing NEXTVO admin account, ask
Zenitsu about the store, approve or reject what needs your authority, talk to Zenitsu on a
call, and receive calls/briefings on the phone.

It is **not** a second admin panel. There is no product editing, order dispatch, or
analytics here — the web admin remains the place for that. This app is a client of the
bearer-authenticated mobile API in the `nextvo-admin` repository (`/api/mobile/**`,
migrations `20261215100000_nextvo_zenitsu_mobile.sql` and
`20261219000000_nextvo_mobile_reliability.sql`). The contract is described in that
repository's `docs/ZENITSU_ANDROID_BACKEND.md` §9.

## What it does

| Screen | What it is |
| --- | --- |
| **Sign in** | Admin email + password → Supabase access/refresh tokens, stored encrypted in the Android Keystore. Customer accounts are refused (403) exactly as on the web. |
| **Home** | Greeting, the next scheduled briefing (computed by the server, never guessed), quick "Ask" / "Call" actions, the last conversation, recent notifications. Every value is read live; nothing is cached. |
| **Ask** | Chat with Zenitsu — the same engine, tools, permissions and memory as the web chat. Replies **stream** token by token into a live bubble; the Send button becomes Stop while a turn is in flight, and a failed send keeps its message so the button reads Retry (same logical send, never a duplicate). Conversation history comes from Postgres. |
| **Approvals** | The owner's approval queue, with free-text search over the action, summary and reason and one chip per status (pending / approved / rejected / expired). Approve is a confirmation dialog naming the action and any amount — never a single tap. A 409 ("already decided") refreshes the list and says so. |
| **Calls** | Call history with **server-side direction and status filters** — All / Incoming / Outgoing / Missed travel to `nextvo_call_history_mobile`, which filters *before* it pages, so a chip describes the whole history rather than the hundred rows in view. Plus a **Call Zenitsu** button and a **Test incoming call** button that rings this phone through the real dispatch path, so "incoming calls are on" can be verified before a product event happens. Each call opens its transcript (each turn labelled with where the words came from: phone speech, typed, or Zenitsu) and a summary generated on demand. |
| **Settings** | Incoming calls on/off, ring length, morning/evening briefing switches, **per-owner briefing hours (0–23, Lagos, saved to the server rather than assumed at 07:00/20:00)**, quiet hours (Lagos time), push registration, a connection check (database, AI provider, voice, push), the installed version with a **check for updates**, and sign out. |

### Calls are turn-based, not WebRTC

A call works exactly like the web call page: the phone's own speech recogniser turns the
owner's speech into text, the text goes to `POST /api/mobile/calls/turn`, and the reply
comes back as text plus (when Fish Audio is configured) audio. **There is no media server,
no WebRTC, and no server-side speech-to-text.** The app says this on the call screen.

A call can be **outgoing** (tap "Call Zenitsu") or **incoming** — Zenitsu rings when a
product is published or a briefing is ready. Incoming calls reach the phone two ways:

1. **FCM data push** (when the server has `FIREBASE_*` configured and this build has
   `google-services.json`): opens the call screen over the lock screen *where the OS
   allows it* — Android decides, not the app — or shows a heads-up notification to tap.
2. **Foreground poll** (`GET /api/mobile/calls/ring` every 5 seconds while the app is
   open; stops the moment the app is not visible): works with no Firebase project at all.

This is not a promise that the screen always appears full-screen; behavior varies by
Android version and OEM skin.

## Build

Requirements: JDK 17, Android SDK platform 34, Gradle 8.5 (wrapper included). The CI
workflow in `.github/workflows/android-build.yml` builds a debug APK and uploads the
artifact `zenitsu-debug-apk`.

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Point the app at a different backend at build time:
`./gradlew assembleDebug -PzenitsuApiBaseUrl=https://your-admin.example.com`.

### Optional: Firebase push

Without any of this the app builds and works; push is simply reported "not configured"
and incoming calls are found only while the app is open.

1. Create a Firebase project, add an Android app with package `com.nextvo.zenitsu`
   (SHA-1 optional for FCM), download `google-services.json`.
2. In CI, store its contents in the `FCM_GOOGLE_SERVICES_JSON` repository secret (the
   workflow writes it to `app/google-services.json` for the build only). Never commit it.
3. On the `nextvo-admin` deployment set `FIREBASE_SERVICE_ACCOUNT_JSON` (or
   `FIREBASE_PROJECT_ID` / `FIREBASE_CLIENT_EMAIL` / `FIREBASE_PRIVATE_KEY`) from Firebase
   → Project settings → Service accounts → Generate new private key. That is what enables
   the server to ring the phone.

## How it is built

- **Java 17**, no Kotlin, no dependency beyond: `appcompat`, `core`, `constraintlayout`,
  `recyclerview`, `swiperefreshlayout`, `drawerlayout`, `material`, `okhttp` 4.12,
  `firebase-messaging` (BOM 33.7.0). The screens are built in code (no XML layouts) — the
  app is text-first and this keeps styling in one place.
- **Tokens** (`data/TokenStore.java`): AES-256-GCM via the Android Keystore directly (not
  `androidx.security-crypto`, which is deprecated). If the keystore is unusable the store
  falls back to an in-memory map — never plain-text preferences — and asks for sign-in.
- **API** (`data/MobileApi.java`, `data/Repo.java`): one OkHttp client. Every protected
  call sends `Authorization: Bearer <access token>`. A 401 triggers **one** refresh and one
  retry — never a loop; a 403 (non-admin) or a rejected refresh ends the session once and
  returns to sign-in.
- **No service-role key and no Supabase URL in the APK.** The app only talks HTTPS to the
  admin backend. There is no direct database access, and no figured value is cached offline.
- **Call screen** (`ui/CallActivity.java`): an explicit state machine
  (connecting → ringing → listening → processing → speaking → ended) with mute and speaker
  as independent hardware properties, so the header always states the real phase instead of
  inferring it from two booleans. It auto-listens after connect and after every reply,
  enforces the 15-minute cap, and hangs up idempotently. Speech-to-text runs on the device
  (`SpeechRecognizer`), never in the background; TTS plays the reply's Fish audio if
  present, otherwise the device TTS engine.
- **TTS completion** (`util/Tts.java`): every playback is generation-tagged and every
  terminal event — natural end, engine error, error, never-ready, empty text, explicit
  stop — runs its callback exactly once. The old code tore the player down in its own
  completion listener without firing the callback, which left the screen saying "Zenitsu is
  speaking" with a dead mic for the rest of the call.
- **Incoming call polling** (`call/IncomingCallHost.java`): foreground-only, 5-second
  interval, starts when an activity becomes visible and stops when none is; a notification
  is raised once per call, never re-raised on every re-poll.
- **Navigation** (`ui/MainActivity.java`): a five-slot bottom bar switches destinations on
  its own, and a hamburger opens a drawer for the same five at a readable size plus the two
  account actions the bar has no room for — check for updates and sign out. Nothing is
  drawer-only, so no destination is hidden behind a gesture, and the drawer is closed by
  the back button before anything else.
- **Palette** (`res/values/colors.xml`): a blue-black night background, deep indigo
  surfaces and a single violet-blue accent (`#6C5CE7`). The accent carries the primary
  buttons, the active navigation pill and every owner-authored chat bubble, so it is
  chosen to hold white text at body size (4.8:1) rather than to look good as a hairline.
- **Updates** (`util/UpdateCheck.java`): reads the repository's public release list,
  skips tags that are not versions, and offers anything newer once per release — four
  seconds after the signed-in screen settles and never over a call. Every failure is
  silent, and "we could not check" is never reported as "you are current".

## Honest limits

- No WebRTC / full-duplex audio; calls are turn-based.
- No server-side speech-to-text, no audio storage.
- Full-screen incoming-call UI is the OS's decision and varies by device.
- Push requires Firebase configuration on both sides; the foreground poll is the fallback.
- The APK is a debug build; a release build needs a signing configuration not included here.
- A summary for a call is generated once (on demand) and uses the same daily AI budget as
  every other Zenitsu answer.

## Backend handoff

The matching `nextvo-admin` changes (the `/api/mobile/**` routes, the FCM sender, push
wiring in the existing dispatch/cron, and four migrations + rollbacks —
`20261215100000_nextvo_zenitsu_mobile.sql` for the mobile transport,
`20261219000000_nextvo_mobile_reliability.sql` for durable briefing state, server-side
reminders and per-owner briefing hours,
`20261220000000_nextvo_call_history_filters.sql` for direction/status filtering inside
the history function, and `20261221000000_nextvo_test_ring.sql` for the on-demand ring)
are in `backend/` in this repository:

- `backend/nextvo-admin-mobile-backend.patch` — a git patch that applies cleanly to
  upstream `nextvo-admin` (`git apply`).
- `backend/nextvo-admin-files/` — the same new/modified files as plain files for review.
- `backend/docs/ZENITSU_ANDROID_BACKEND.md` — the backend contract (§9 is the built API).
- `backend/docs/ZENITSU_MIGRATIONS.md` — the migration handoff entries (Stages 16, 19, 20, 21).

The backend was verified with `npm test` — **1295 passing**, including the PGlite SQL
suites for all four migrations and their rollbacks, the mobile routes/FCM/summary/schedule
tests, the streaming contract for `/api/mobile/chat`, the approval-queue search, the
in-database history filters and the test ring.
`./node_modules/.bin/tsc --noEmit`, `npm run lint` and `npm run format:check` are clean.
