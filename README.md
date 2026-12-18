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

### Speech: Azure key (recommended)

Without a key, the app uses the TV's built-in recognizer. That recognizer
handles one language at a time, and may hear nothing while a call is active.
For live, automatic switching between English, French and Arabic, add an Azure
AI Speech key to `local.properties`. That file is never committed.

```
azure.speech.key=YOUR_KEY
azure.speech.region=westeurope
```

## Install on the TV

1. On the TV, turn on Developer options and USB or network debugging.
2. Install the app:

   ```bash
   adb connect TV_IP_ADDRESS
   ```

   ```bash
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

3. Open **SignView** from the TV home screen, then:
   - **Allow the microphone.**
   - **Turn on the interpreter**: Accessibility → SignView → On.
   - Choose the panel position and size. Pick the **Arabic speech** variety
     people speak (Lebanese, Jordanian, Egyptian…).
   - **Play a demo** to see it work without a meeting.

## The character

The character is meant to be **the one in `docs/character-reference.png`**. The
app needs it as a rigged 3D model. The file in `assets/models/` now is only a
temporary test figure.

To bring in the real character:

1. **Make a 3D model of the reference image.** Use an image-to-3D tool or a
   3D artist. Ask for the character standing in a T-pose or A-pose, with
   separate fingers.
2. **Rig it with finger bones.** Mixamo's auto-rigger and Reallusion AccuRIG
   are both free and include fingers. Export it with the standard Mixamo bone
   names (`mixamorig:RightArm`, `mixamorig:RightHandIndex1`, …).
3. **Convert it to `.glb`** (for example in Blender), then put the sign clips
   onto it:

   ```bash
   python3 tools/retarget.py character.glb app/src/main/assets/models/interpreter.glb
   ```

4. Set the camera framing in `assets/models/interpreter.json`. For a
   full-body model use about `{"top": 0.02, "height": 0.6}`.

For questions, the face matters in sign languages. If the model has eyebrow
nodes named `BrowL` and `BrowR`, the app raises them on questions.

### Clip contract

A character file must contain:

- one animation per sign, named by concept id (`HELLO`, `THANK-YOU`, `MEETING`, …)
- `FS_A` … `FS_Z` for fingerspelling
- a looping `IDLE` clip

`tools/make_interpreter.py` holds the poses for the current placeholder signs,
and `tools/retarget.py` moves them onto any Mixamo-skeleton character. Real
signs recorded with motion capture replace these clips; the app code stays the
same.

## Still to do before real use

- Record the International Sign vocabulary with Deaf signers (motion capture)
  and grow `is_lexicon.json` with them.
- Test the microphone on the actual TV during a Teams call. Microphone sharing
  differs between TV makers.
- Test with Deaf colleagues.
