# AW StoryForge integration

BlueVoice 0.1.5-test already implements the Android TextToSpeechService contract.
Package: `ru.luna.bluetts`, service `ru.luna.bluetts.BlueService`, action
`android.intent.action.TTS_SERVICE`. A client can request this engine with
`TextToSpeech(context, listener, "ru.luna.bluetts")`. Check the package exists,
then verify the selected engine and `onInit` success before speaking. No
silent substitution with a different engine. On API 30+ add a manifest
`<queries><intent><action android:name="android.intent.action.TTS_SERVICE"
/></intent></queries>`.

Use Russian (ru-RU), verify availability and installed voices, call speak in
chunks below TextToSpeech.getMaxSpeechInputLength(), use unique utterance IDs
and wait for completion. Call stop/shutdown on navigation or user cancel.
Model download and voice configuration remain in BlueVoice. No new runtime or
model copy is required. Native performance remains unchanged in 0.1.6-test.

For diagnostics open BlueVoice → Диагностика, after a failed test in the
client. Version 0.1.6 source adds enum-only early rejections (model, language,
voice, invalid length, callback start/buffer). Do not conclude that a specific
cause happened on-device until these logs or client callback codes confirm.
