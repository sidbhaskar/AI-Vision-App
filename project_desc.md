# SYSTEM ROLE & OBJECTIVE
You are an expert Android (Kotlin) developer specializing in accessibility, machine learning integration, and audio-first interfaces. 

Your objective is to build a complete Android application for blind users that uses the phone's camera, local ML models (TensorFlow Lite), and voice feedback to describe their surroundings. The app must operate entirely without screen interaction.

# 1. CORE BEHAVIOR & USER WORKFLOW
The app must follow this exact hands-free workflow:
1. When launched, the app automatically starts the camera and the voice assistant listening service.
2. The camera continuously captures frames in the background.
3. Every 1-2 seconds, a frame is sent to the local TFLite models for inference (Object & Emotion detection).
4. The prediction results are translated into natural sentences (English or Hindi).
5. The sentences are spoken to the user via the TextToSpeech (TTS) API (routed to earphones).

# 2. TECHNICAL STACK & REQUIREMENTS
- **Language:** Kotlin
- **Minimum SDK:** API 26 (Android 8.0)
- **Camera:** CameraX (ImageAnalysis use case for frame processing)
- **Machine Learning:** TensorFlow Lite (tflite)
- **Speech-to-Text:** Android `SpeechRecognizer` API
- **Text-to-Speech:** Android `TextToSpeech` API
- **External API:** OpenWeather API (for weather queries)
- **Concurrency:** Kotlin Coroutines (All ML inference must run on background threads; keep the UI thread unblocked).

# 3. FEATURE SPECIFICATIONS

## A. Camera & ML Pipeline
- Use CameraX to capture frames invisibly. The user does not need a viewfinder UI, but you can add a basic preview for debugging.
- Throttle ML inference: **Do not process every frame.** Run inference every 1–2 seconds to save battery and prevent overheating.
- **Object Detection Model:** Expect `object_model.tflite` and `labels.txt` in the `assets` folder.
- **Emotion Detection Model:** Expect `emotion_model.tflite` and `emotion_labels.txt` in the `assets` folder. Trigger this only if a human face is detected.

## B. Voice Commands & Controls
The user must be able to control the app via voice. Implement speech recognition to listen for the following command intents:
- "Start object detection"
- "Start emotion mode"
- "Check weather" (Call OpenWeather API and read the result)
- "Switch to Hindi" / "Switch to English"
- "Stop detection"

## C. Text-to-Speech (TTS) Engine
- Output must dynamically switch between English (`Locale("en","US")`) and Hindi (`Locale("hi","IN")`) based on user voice commands.
- Ensure audio routing targets Bluetooth or wired earphones natively.

## D. Accessibility Constraints
- The UI must be TalkBack compatible, featuring large, clearly labeled elements (even though primary interaction is voice).
- Ensure required permissions are handled gracefully (Camera, Microphone, Internet, Bluetooth).

# 4. REQUIRED PROJECT STRUCTURE
Please create the files following this exact architecture:

app/
 ├── activities/
 │    └── MainActivity.kt (Handles permissions, lifecycle, and component initialization)
 │
 ├── camera/
 │    └── CameraManager.kt (CameraX setup and frame throttling)
 │
 ├── ml/
 │    ├── ObjectDetector.kt (TFLite object inference)
 │    └── EmotionDetector.kt (TFLite emotion inference)
 │
 ├── speech/
 │    └── SpeechRecognizerManager.kt (Continuous listening & command parsing)
 │
 ├── tts/
 │    └── TextToSpeechManager.kt (Audio generation and language state)
 │
 ├── weather/
 │    └── WeatherService.kt (OpenWeather API networking calls)
 │
 └── assets/
      ├── object_model.tflite (Placeholder)
      ├── emotion_model.tflite (Placeholder)
      └── labels.txt (Placeholder)

# 5. EXECUTION PLAN
Please implement this project step-by-step. For your first response, do not generate the entire codebase at once. Instead:
1. Acknowledge these instructions and confirm your understanding of the architecture.
2. Provide the `build.gradle.kts` (app level) with all required dependencies (CameraX, TFLite, Coroutines, Retrofit/OkHttp for weather).
3. Provide the `AndroidManifest.xml` with all required permissions.
4. Wait for my approval before proceeding to write `MainActivity.kt` and the specific managers.