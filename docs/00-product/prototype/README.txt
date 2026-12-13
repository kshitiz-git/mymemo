MyMemo - PROTOTYPE (Android app)
Mini Project BCS554, ABES Engineering College, 2026-27
Team: Kshitiz Saxena (2400320100628), Lakshya Varshney (2400320100644), Kshitij Kumar (2400320100627)
Guide: Dr. Shanu Sharma, Professor, Department of CSE

FILES IN THIS FOLDER
  MyMemo-personal-release.apk              the app (Android 8.0 or newer; tested on a OnePlus Nord CE4, 8 GB)
  models\gemma-3-1b-it-qat-Q4_0.gguf       answer model, Gemma 3 1B (720 MB)
  models\embeddinggemma-300M-qat-Q4_0.gguf search model, EmbeddingGemma 300M (278 MB)
  models\NOTICE                            licence notice that must travel with the Gemma model files

The personal build has no Internet permission. Documents, questions and answers stay on the phone.
The APK is signed with the development key, so Android asks to allow "install unknown apps" and
Play Protect may show a warning. That is expected for a project build.

INSTALL - ROUTE A: laptop with USB cable (the route used for all test runs)
  1. On the phone: Settings > About phone > tap "Build number" 7 times, then turn on USB debugging.
  2. Connect the phone and run:
       adb install -r MyMemo-personal-release.apk
  3. Copy the models into the app's folder (from the folder that holds this README):
       adb shell mkdir -p /sdcard/Android/data/app.m0.personal/files/models
       adb push models\gemma-3-1b-it-qat-Q4_0.gguf /sdcard/Android/data/app.m0.personal/files/models/
       adb push models\embeddinggemma-300M-qat-Q4_0.gguf /sdcard/Android/data/app.m0.personal/files/models/
       adb push models\NOTICE /sdcard/Android/data/app.m0.personal/files/models/
     (In the source repository, scripts\push-models.ps1 -Serial <device id> does the same.)
  4. Open MyMemo once. It moves the models into its private storage and deletes the copies.

INSTALL - ROUTE B: phone only, no cable
  1. Copy the APK and the two .gguf files to the phone (for example into Downloads).
  2. Tap the APK on the phone and allow the install.
  3. Open MyMemo > Settings > Local models > "Import .gguf model".
     - Pick gemma-3-1b-it-qat-Q4_0.gguf and mark it "Answer model".
     - Pick embeddinggemma-300M-qat-Q4_0.gguf and mark it "Embedding model".
     Select both as the active models on the same screen.
  Route B uses the app's import screen; the test runs used Route A.

USING IT
  1. Add documents: on first launch tap "Choose folders", or later open Settings > Manage folders >
     "Import documents or files" (PDF, photos, Word, Excel, PowerPoint, TXT, Markdown, CSV).
     Reading and indexing run in the background.
  2. Ask in the Chat tab. Questions may be typed in English, Hindi or Hinglish; answers are always
     in English. Each answer shows the file it came from.

DEMO
  Demo documents (an invented person, no real data): ..\6_Demo_Documents\MyMemo_Demo_Documents.zip
  Questions to ask, with the expected answers: ..\MyMemo_Presentation_Questions.pdf
  Example: "What is my PAN?" -> PAN: ABCPM1234K

Results on 45 test questions (phone, 25 Nov 2026): Gemma 3 1B 30/45, median 4.4 s per answer;
Qwen3 1.7B 36/45, median 8.6 s. Final build (MyMemo) on the phone, 27 Nov 2026: 33/45, median
4.3 s; the presentation script 20/20.
Details: the project report, Chapter 4.
