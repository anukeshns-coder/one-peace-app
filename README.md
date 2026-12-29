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

## Stage 3: habits and voice journal (`app/`)

The real app, "One Peace". It installs beside the recorder test.

- **Today**: tick habits, say when you got up, see today's top 3. Past days open the same
  screen from Catch up.
- **Night walk**: one recording for six short questions and then open talk. The recorder is
  the stage 1 one: it saves as it goes, repairs a cut-off file, and says plainly if a
  recording has gaps. Afterwards the app shows what it heard; nothing from a recording goes
  to Notion until "Save the day" is tapped.
- **Offline first**: every tap is saved on the phone straight away and sent to Notion when
  there is signal. Changes made on the phone are never overwritten by an older copy.
- **Habits**: add, rename, retire and reorder. The Worker changes the Habits list and the
  Log Pose tick box to match. It never removes a column, so old ticks stay.
- **Evening nudge**: one reminder at a set time, silent if the night journal is done.
- **Practice mode**: the app starts on practice copies of Log Pose and Habits. The switch
  to the real ones is in Settings.

The Worker (`worker/`) gained `/days`, `/day`, `/day/journal`, `/habits`, `/extract` and
`/check`. The phone never holds the Notion key; it talks only to the Worker.

The app's access key is never typed or stored in the code. `tools/app-key.sh` works it out
from the signing password in the repository's secrets. The build puts it in the app and
the Worker's deploy stores only its hash. To lock out a lost phone, raise the number in
`app-key-version.txt`, then run "Deploy the Worker" and "Build the app" again.

On a work branch the build also runs the app on a test phone inside GitHub and takes a
picture of each screen (`tools/screens.sh`). A signed app file is published only from
`main` or when "Build the app" is started by hand.

## Building

GitHub Actions builds the app (`.github/workflows/build.yml`) and puts the `.apk` on the
Releases page. Each build has a higher build number, so it installs over the last one.

The signing key is made once by `.github/workflows/make-signing-key.yml` and lives only in
the repository's secrets. No key or password is ever in the code.

## Fonts

Atkinson Hyperlegible and Bricolage Grotesque, both under the SIL Open Font License.
See `licences/`.
