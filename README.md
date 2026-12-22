# SignView — meeting interpreter for Android TV

SignView shows a 3D interpreter in a corner of the TV. It signs what people in the
meeting say, in **International Sign**, with captions underneath. It understands
**English, French and Arabic** and listens through the **TV microphone** (or a
USB or Bluetooth microphone plugged into the TV).

> **Prototype.** The signs are placeholders. They must be recorded with Deaf
> International Sign signers before anyone relies on the app. Captions stay on
> as a backup.

## How it works

```
TV microphone → speech to text (EN / FR / AR) → words to International Sign → 3D character plays the signs
```

| Part | File |
|---|---|
| Microphone capture | `speech/MicCapture.kt` |
| Speech to text: Azure AI Speech (switches between EN, FR and AR on its own) or the TV's built-in recognizer | `speech/AzureSpeechEngine.kt`, `speech/AndroidSpeechEngine.kt` |
| Words to signs (EN/FR/AR vocabulary, Arabic prefixes, names spelled with fingerspelling, questions) | `core/GlossTranslator.kt`, `assets/lexicon/is_lexicon.json` |
| Sign queue (plays faster when behind, drops old sentences) | `core/SignSequencer.kt` |
| 3D character (Filament) | `avatar/AvatarRenderer.kt`, `assets/models/interpreter.glb` |
| Window on top of the meeting | `overlay/OverlayPanel.kt`, `InterpreterService.kt` |
| Set-up screen for the remote | `MainActivity.kt` |

The app runs as an **accessibility service** for two reasons:

- It can draw on top of any app: Teams on the TV, or a laptop connected over HDMI.
- Android gives an accessibility service whose window is on screen the real
  microphone audio, even while a video call is also using the microphone.
  Other apps get silence.

## Build

Needs JDK 17+ and the Android SDK (platform 35).

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Release build (smaller)

```bash
./gradlew assembleRelease
```

The release build is about half the size: it holds only the ARM libraries TVs
use, leaves out Azure's unused wake-word add-on, and removes unused code.
To sign it with your own key, add to `local.properties`:

```
signing.store=/path/to/signview-release.jks
signing.password=YOUR_PASSWORD
```

Without them it is signed with the debug key. Keep the key file safe: Android only
installs an update over an app signed with the same key.

A ready-made APK is in [`releases/SignView.apk`](releases/SignView.apk).

### Speech: Azure key (recommended)

Without a key, the app uses the TV's built-in recognizer. That recognizer
handles one language at a time, and may hear nothing while a call is active.
For live, automatic switching between English, French and Arabic, add an Azure
AI Speech key to `local.properties`. That file is never committed.

```
azure.speech.key=YOUR_KEY
azure.speech.region=westeurope
```

### Adding the Azure key on the TV

Settings → **Azure Speech key**. The TV shows a QR code and a 4-digit code: scan it with a phone
on the same Wi-Fi, paste Key 1 from the Azure portal and tap **Save**. The page is served by the TV itself
on the local network, only while the QR code is on screen, and a save needs the code. The key is kept
only on the TV. (You can also type it with the remote: **Type it on the TV**.)

### Two copies side by side

`releases/SignView-Beta.apk` is the same app under another name ("SignView Beta",
package `org.signview.tv.beta`). It installs next to SignView instead of replacing it, so a new
version can be tried while the old one stays. Each copy has its own settings and its own
switch in Accessibility; turn on only one interpreter at a time (they share the microphone).
Build it with `./gradlew assembleRelease -Pedition=beta`.

## Install on the TV

1. On the TV, turn on Developer options and USB or network debugging.
2. Install the app:

   ```bash
   adb connect TV_IP_ADDRESS
   ```

   ```bash
   adb install releases/SignView.apk
   ```

3. Optional, recommended: let SignView restart its interpreter by itself. When an app is fully
   closed (cleared from recent apps, or a TV "close all"), Android stops the interpreter and it only
   comes back when it is turned off and on in Accessibility. With this permission, given once, the app
   does that itself each time it is opened:

   ```bash
   adb shell pm grant org.signview.tv android.permission.WRITE_SECURE_SETTINGS
   ```

4. Open **SignView** from the TV home screen, then:
   - **Allow the microphone.**
   - **Turn on the interpreter**: Accessibility → SignView → On.
   - Choose the panel position and size. Pick the **Arabic speech** variety
     people speak (Lebanese, Jordanian, Egyptian…).
   - **Play a demo** to see it work without a meeting.

## The character

The app uses **your character model**, `art/Sign_Interpreter_Prototype.blend`
(exported as `art/Sign_Interpreter_Prototype.glb`). The app file
`assets/models/interpreter.glb` is that model with the sign clips added.

When you change the model in Blender:

1. Export it as glTF binary (`.glb`) with the armature. Keep the bone names:
   `upper_arm.L/R`, `forearm.L/R`, `hand.L/R`, `thumb/index/middle/ring/pinky.1-3.L/R`,
   `head`, `brow.L/R`. Mixamo names (`mixamorig:RightArm`, …) also work.
   The rest pose can be anything; the tool lines the signs up per bone.
2. Put the sign clips onto it (this replaces the model's own animations):

   ```bash
   python3 tools/retarget.py art/Sign_Interpreter_Prototype.glb app/src/main/assets/models/interpreter.glb
   ```

3. Adjust `assets/models/interpreter.json` if needed:
   - `top` / `height`: the part of the model the camera shows, as fractions of
     its height from the top (now `-0.03` / `0.95` for the upper body).
   - `browRaise`: how far the `brow.L` / `brow.R` bones move up for questions.
     Raised brows mark a question in sign languages.

### Vocabulary

About 130 concept signs (greetings, question words, people, time, actions, topics), numbers 0–10 (digits are
signed one by one) and the A–Z alphabet: 165 clips. `assets/lexicon/is_lexicon.json` links about 2,700 English,
470 French and 570 Arabic words and phrases (standard and Lebanese) to them. **All signs are hand-made
placeholders** and must be reviewed and re-recorded with Deaf International Sign signers.

**English: every word is handled.** Each word is either

1. **signed**: found in the lexicon directly or through its word form (*plans*, *planning*, *planned* → PLAN);
2. **dropped**: a function word that sign languages leave out (*the*, *of*, *is*, *very*, fillers like *um*);
3. **spelled out** letter by letter, when it has no sign yet. Settings → *Words without a sign* turns this
   off (the word then shows only in the captions).

Measured on the 3,000 most frequent English words: 42% signed, 48% dropped, 10% spelled out.

**Arabic (standard and Lebanese).** About 1,800 words and phrases. Word forms are matched:

- attached words: و، ف، ب، ل، ال، بال، هال (هالشهر), عال;
- endings: ـي ـك ـه ـها ـنا ـكم ـهم, and Lebanese ـلنا ـلكم (تبعتلنا);
- verb forms: يعمل، نعمل، بيشتغل، منشتغل، حنشتغل، سنعمل، اشتغلوا، يعملون;
- negation: ما فهمت، لم، لن، مش are signed NO.

A word that has no sign yet shows only in the captions: Arabic words are not fingerspelled.
On the 1,000 most frequent Arabic words (news text): 34% signed, 58% dropped, 9% captions only,
mostly names and places.

### Characters

Settings → **Character** switches between two characters that share the same skeleton and sign clips:

- **Interpreter** (`models/interpreter.glb`): the adult character.
- **Nour** (`models/nour.glb`): a friendly, cartoon-style young guide for children's sessions, with
  big eyes and brows, a plain teal hoodie and five-finger hands.

Nour is built in Blender from code, on the interpreter's skeleton, then given the sign clips:

```bash
blender -b -P tools/make_nour.py -- art/Sign_Interpreter_Prototype.glb /tmp/Nour.glb
```

```bash
python3 tools/retarget.py /tmp/Nour.glb app/src/main/assets/models/nour.glb
```

(`pip install bpy` gives Blender as a Python module: run `make_nour.py` with that Python instead of `blender -b -P`.)

### Clip contract

A character file must contain:

- one animation per sign, named by concept id (`HELLO`, `THANK-YOU`, `MEETING`, …)
- `FS_A` … `FS_Z` for fingerspelling
- a looping `IDLE` clip

`tools/make_interpreter.py` holds the poses for the current placeholder signs (and builds a simple test figure),
and `tools/retarget.py` moves them onto the character (Blender or Mixamo bone names). Real
signs recorded with motion capture replace these clips; the app code stays the
same.

## Fingerspelling to the camera

The other direction: a Deaf participant fingerspells to a camera and SignView types the
letters on the screen in large text, and can speak each word aloud for the hearing people in
the room. Open it from the settings screen: **Fingerspell to the camera**.

- **Camera:** the front camera of a tablet or phone, or a USB webcam on the TV. Android lets
  only one app use a camera at a time, so while this screen is open Teams cannot show your
  video (and the other way round).
- **Spelling:** one hand, palm toward the camera. Hold each letter still for half a second.
  To type a letter twice, keep holding it or move your hand away and back. Drop your hand out
  of view to end a word. J and Z are drawn in the air. Left hands work too.
- **Privacy:** everything runs on the device (Google MediaPipe hand tracking, about 8 MB model
  in `assets/fingerspell`). No pictures are stored or sent.
- **Letter guide:** shows each letter on the 3D character, zoomed in on its hand. Copy the
  shape; when the camera reads it, the next letter comes up. Useful for learning the alphabet
  and for testing the reader without knowing sign language.
- **Teach letters:** if your hand shapes differ from the built-in ones, **Teach letters** asks
  you to show each letter once (about a minute). Your shapes are kept on the device and win
  over the built-in ones. **Forget my letters** removes them.

The character's alphabet (the FS_ clips, also used to fingerspell words with no sign) is
posed from the same measurements: `tools/fingerspell_hands.json` holds the typical position
of the 21 hand points for each letter and how the palm is held, and `tools/retarget.py`
points each finger bone of the character the same way.

The built-in letter shapes are the one-handed manual alphabet used in International Sign
(the same as the American one). They are the per-letter medians of 30 hand measurements,
made by `tools/fingerspell_prototypes.py` from a public set of MediaPipe landmarks taken from
photos of one signer ("ASL Alphabet"). On held-out photos 93% of single frames are read
correctly, and holding a letter for half a second smooths most of the rest. Other people,
cameras and lighting will do worse until the letters are taught: this needs testing with Deaf
signers.

## Still to do before real use

- Record the International Sign vocabulary with Deaf signers (motion capture)
  and grow `is_lexicon.json` with them.
- Test the microphone on the actual TV during a Teams call. Microphone sharing
  differs between TV makers.
- Test with Deaf colleagues.
