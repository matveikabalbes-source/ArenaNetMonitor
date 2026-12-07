# JARVIS for Android

Android assistant prototype for Samsung Galaxy S23 Ultra.

## Current build (0.2.0)
- Russian speech recognition and Russian TTS.
- Dark holographic home screen with a full-height projected butler, emitter pedestal, idle stance and speaking gestures.
- Foreground microphone notification and manual start/stop.

## Important limitations
- This build does **not** yet perform owner-only speaker verification. The current Android SpeechRecognizer recognizes words, not the identity of the speaker. Do not treat the wake phrase as voice authentication.
- The holographic butler is a 2D animated vector projection, not a 3D character model.
- This prototype still uses the device speech-recognition provider. It may use network services and Android can restrict background microphone operation.
- Pitch/rate adjustments do not create a custom studio voice.
- A proper offline speaker-verification stage requires a supported on-device model and enrollment flow. The sherpa-onnx project documents Android support for speaker verification and identification: https://github.com/k2-fsa/sherpa-onnx

## Build
Use the GitHub Actions workflow in this repository.
