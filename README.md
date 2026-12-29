# One Peace app

A phone app for daily tracking and journalling. It is built in stages.

## Stage 1: walk recorder test (`recordertest/`)

A tiny Android app that only records. It answers one question before anything else is built:
can the phone record a 30 minute spoken journal in a pocket, with the screen off, with no
signal, and without losing audio if the app is force-closed?

How it works:

- Recording runs in an Android foreground service of type `microphone`. Android only lets
  this start while the app is on screen, so: tap Start, then pocket the phone.
- Audio is 16 kHz mono WAV, written to the file ten times a second. The file's header and a
  small facts file beside it are saved every two seconds.
- If the app is force-closed, the next launch repairs the file and marks it as recovered.
- Each recording shows a verdict. The app compares the audio it saved with how long the
  recorder ran. "Whole" means nothing is missing. "Gaps" means audio was dropped. "Silent
  parts" means Android blocked the microphone.
- Nothing leaves the phone. The app has no internet permission.

## Stage 2: voice test (`worker/` and `tools/voicetest/`)

`worker/` is the app's small Cloudflare Worker. For now it has one job: `POST /transcribe`
takes an audio file and returns the words, using Workers AI (whisper-large-v3-turbo). It
stores nothing and logs nothing. Calls need an access key; only the key's hash is in the
code (`worker/wrangler.toml`).

`.github/workflows/deploy-worker.yml` puts the Worker online. It reads the Cloudflare keys
from the repository's secrets, so nobody has to open Cloudflare's settings.

`tools/voicetest/voicetest.py` compares the Worker with the laptop Transcription App's
model (faster-whisper medium.en) on a private recording, and times both. The recording and
the words stay in a work folder outside this repository. Only numbers are printed.

## Building

GitHub Actions builds the app (`.github/workflows/build.yml`) and puts the `.apk` on the
Releases page. Each build has a higher build number, so it installs over the last one.

The signing key is made once by `.github/workflows/make-signing-key.yml` and lives only in
the repository's secrets. No key or password is ever in the code.

## Fonts

Atkinson Hyperlegible and Bricolage Grotesque, both under the SIL Open Font License.
See `licences/`.
