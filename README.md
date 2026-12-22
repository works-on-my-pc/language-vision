# Language Vision

An Android prototype for camera-based language learning. It highlights objects
in the live video and speaks their names in Spanish, French, or English using
Android text-to-speech.

## Run on a phone

Build with JDK 17, Android SDK Platform 36, and Build Tools 35.0.0. The APK
requires a 64-bit ARM device with Android 13 or higher.

```sh
./gradlew :app:assembleDebug
adb -s DEVICE install -r app/build/outputs/apk/debug/app-debug.apk
adb -s DEVICE shell am start -n com.bluegrain.languagevision/.MainActivity
```

Tap **Start** to turn on the video and hear the objects named one at a time.
Four corner marks follow the object being named. Once speech finishes, the app
continues with the next visible object. It remembers which objects it named
while the app stays open, including when you stop and restart the camera.
It matches returning objects by detection label and visual appearance. A new
viewpoint or similar-looking objects can make that match uncertain.

The recap keeps the last word available as you move the camera or stop filming.
It sits beside the camera in short windows. Scroll to read a longer description
when available.
Tap **Repeat** to hear the word again at your chosen speech speed, or
**Repeat slowly** to hear it at a slower pace.

**Stop** turns off the video and speech. **Configure** puts the spoken language,
speech speed, and online descriptions first. Open **Show advanced settings**
for the detector, compute backend, detection score, action captions, and
adapter setup. Changing the spoken language lets the app teach the same
objects in that language. When you turn off Online descriptions, Configure
returns to your preferred detector. If its settings prevent it from running,
Configure explains why it uses YOLO26n until the preferred detector is ready.
It uses Auto compute for the fallback if GPU was selected.

Image motion reports movement relative to the camera. An HTTP action model can
provide semantic captions such as *the bird is flying*. The developer checks
in `VisionChecks` use fixed photos and clips to compare the bundled models
and test the action and narration pipelines.

If Android cannot play speech, the camera keeps showing names and descriptions.
Use **Set up voice**, labeled **Voice** on narrow screens, to open Android
text-to-speech settings, the voice-data installer, or Accessibility settings.
If no setup screen opens, find **Text-to-speech output** in Android settings.
The app checks the selected voice again when you return.

## Latency and compute

- CameraX provides a dedicated camera preview. Frame analysis and MediaPipe
  Tasks Vision inference run on separate threads. CameraX keeps the latest frame
  and uses native output rotation. The detector only takes a new frame when the
  previous inference is done. A separate OpenCV optical-flow pass on the camera
  thread follows the spoken object between detections. It aligns delayed boxes
  to the current preview, filters small box changes, and hides the marker when
  the track is lost.
- New installs use **YOLO26n** locally. In Auto, live YOLO tries the GPU
  first and falls back to the CPU. Existing detector selections stay saved.
- **YOLO26n + Online Vision** starts local detection and the first eligible
  upload from the same camera frame. YOLO continues scanning while the
  adapter works. Online Vision sends one JPEG with a longest edge of at
  most 640 pixels and starts requests at least three seconds apart within
  an active camera scene. Stopping, rebinding the camera or applying Configure
  starts a fresh scene and resets that interval. A scene admits one request
  at a time, and each admission expires after eight seconds. A system network
  call can outlast a best-effort abort. If both upload workers are occupied,
  Online Vision pauses new snapshots until a worker returns. On-device
  detection continues.
  The phone discards results older than four seconds and results from previous
  camera sessions. A bounded OpenCV frame history
  aligns delayed boxes to the current preview. Matching objects keep the
  YOLO name and can display an online caption. A Gemini-only object joins
  narration after the phone confirms its position.
- **YOLO26n + OWLv2** sends each scan frame to both models at once. The first detections are ready to name as soon as the tracker
  verifies them. Results from the second model add distinct objects to the
  same narration queue. The next scan begins when both passes finish.
  In Auto mode, YOLO tries the GPU first and falls back to the CPU. OWLv2
  runs on the CPU at its 35% cutoff while the preview and tracker continue.
- For standalone EfficientDet and SSD, **Auto** does a warm-up and measures the median of five requests for each
  available backend, on the same image. It keeps the faster CPU or GPU delegate
  for that model for the active app process, freeing the slower delegate. Auto
  falls back to CPU if the GPU delegate fails and remembers the failure for
  that app install and Android build. Explicit CPU/GPU modes allow separate
  measurement and let you retry GPU.
- The measured local detector time includes image preparation inside the task,
  inference, and result conversion. Initial model load and Auto calibration
  are separate from the per-frame timer. Action and HTTP calls have their own
  timers. The app does not claim these timings as camera-to-audio latency.
- Ultralytics [YOLO26n][yolo] runs at 640 × 640 with LiteRT
  dynamic-range INT8 weights. At a 29% cutoff it matched 641 objects with
  123 false detections on a 185-image COCO validation sample. Warmed GPU
  processing took 124 ms median on the Xiaomi MT6789.
- Google's [EfficientDet-Lite0 INT8][lite] and [SSD MobileNet V2 FP16][ssd]
  are available in **Configure**.
- **OWLv2 640** uses a bundled vocabulary of 26 object categories and a
  35% default cutoff. It uses ONNX Runtime with six CPU threads in both Auto
  and CPU modes. The quantized encoder skips patches made entirely of padding,
  and computes attention scores with INT8 query and key tensors. Softmax,
  the attention value product, and the detection heads use FP32. The preview
  continues while it scans, and the app checks a detection's tracked position
  before speaking its name. The export script in `tools/export_owlv2.py` uses
  the [OWLv2 ensemble checkpoint][owl].

The YOLO26n asset was built with Ultralytics 8.4.236 from the official
[YOLO26n checkpoint][yolo-weights]. See the [upstream model terms][yolo-license].

```sh
yolo export model=yolo26n.pt format=litert imgsz=640 quantize=w8a32 nms=None
```

## Run Online Vision over USB

On the adapter host, set `GEMINI_API_KEY` in the environment and start the
[Gemini 3.1 Flash-Lite][gemini] plugin. Connect the Xiaomi by USB and forward
the adapter port with ADB.

```sh
python3 tools/serve_adapter.py tools/gemini_detect.py
adb -s DEVICE reverse tcp:8767 tcp:8767
```

In **Configure**, turn on **Online descriptions**. When the detection, action
and Online Vision endpoint fields are blank, Online Vision defaults to
`http://127.0.0.1:8767/detect` for the USB connection.
If you have a saved standalone detection or action endpoint or use a different
address, open **Show advanced settings** and enter the **Online Vision
endpoint**. Review the destination, turn on **Send snapshots for Gemini
descriptions**, and apply the settings. The included Gemini adapter sends
snapshots to Google Gemini. Custom adapters control how snapshots are processed
and where they are sent. Changing the Online Vision endpoint clears Gemini
consent. Turning off consent stops snapshots that have not been committed for
upload. The app attempts to cancel an upload that already started. An available
worker can contact a newly approved endpoint while the old connection closes.
The separate HTTP adapter switch controls standalone object and action adapters.
If the adapter fails or responds after its frame expires, the camera reports that
online descriptions are unavailable and keeps naming objects on the device.
Results from previous camera sessions do not affect the current scene or
connection status.

For the warm Xiaomi comparison, keep the language, scene and Auto backend
fixed and prime the detector and speech engine before collecting trials.
Start each trial with an object the current lesson has yet to name. The
`LessonSpeech` log measures the first analyzed camera frame to Android's
speech-start callback. The `OnlineVision` log measures snapshot to usable
on-device results. Compare the first-audio medians for **YOLO26n** and
**YOLO26n + Online Vision** against the 100 ms target. Compare the online
result median against the 2 second target.

## Add another model

A custom on-device detector can implement `Vision.Detector`. A custom action
model can implement `Vision.ActionModel`. The factories in
`app/src/main/java/com/bluegrain/languagevision/Vision.java` choose these
implementations. TFLite models with MediaPipe Object Detector metadata can
reuse the existing adapter by adding the model asset and its chooser entry.

For an external model, implement either or both HTTP stages. No app rebuild
is required. In **Configure**, turn off **Online descriptions** when setting up
a standalone HTTP object detector. Open **Show advanced settings**, choose
**HTTP adapter** for the stages you want to use, and enter the **Detection
endpoint** or **Action endpoint**. The Online Vision endpoint is saved separately.
A saved standalone detection or action address requires an explicit Online
Vision endpoint before the app can upload snapshots. Local naming continues.
If an upgrade finds an old detection address saved with a local detector,
**Previous detection endpoint** in Advanced shows it for copying into the
appropriate endpoint field.
Enable **Send live frames to HTTP adapters**. Keep local object detection
selected if the external model only understands
actions. Live action requests run independently from the detector and use a
short, timestamped frame window for the selected object.

Both routes accept `POST` with JSON using schema version 1.

```json
{
  "schema_version": 1,
  "task": "detect",
  "model": "my-model-id",
  "language": "es",
  "threshold": 0.35,
  "frames": [
    {"time_ms": 0, "width": 480, "height": 640, "jpeg": "<base64 JPEG>"}
  ]
}
```

The detector returns a list of English labels, normalized boxes in
`[left, top, right, bottom]` order, and scores between zero and one.
Translations are optional and can override the built-in vocabulary. Online
Vision consumes up to six detections and can also display an optional
`caption` in the selected language.

```json
{
  "detections": [
    {
      "label": "bird", "score": 0.92, "box": [0.12, 0.18, 0.44, 0.63],
      "translations": {"es": "el pájaro", "fr": "l’oiseau"},
      "caption": "Plumas azules"
    }
  ]
}
```

The action stage receives `task: "action"`, up to eight timestamped frames in
order, and `target` with the selected detection in the last frame's coordinates.
It returns `{"action": null}` when unsure or the action and optional translation.

```json
{"action": {"label": "flying", "translations": {"es": "Está volando"}}}
```

For local development, create a Python module with `detect(request)` returning
a list and/or `action(request)` returning an action object or `None`. The
server is loopback-only by default. ADB reverse lets the phone reach it.

```sh
python3 tools/serve_adapter.py my_plugin.py
adb -s DEVICE reverse tcp:8767 tcp:8767
```

Use `http://127.0.0.1:8767/detect` and/or `http://127.0.0.1:8767/action` as
appropriate. Use a trusted endpoint for camera frames. Keep any model-provider
credentials on the adapter host.

`tools/ollama_action.py` is an optional plugin for a local Ollama model that
accepts multiple images. Run the server with that file instead of
`my_plugin.py`, set only the action URL, and provide your installed vision
model's exact ID. The example samples three frames to keep the prompt short.

## Repeat the device smoke benchmark

Run `./gradlew :app:assembleDebugAndroidTest` and install `app-debug-androidTest.apk` from
`app/build/outputs/apk/androidTest/debug/`. Copy the [dog][dog] and [street
scene][bus] sample photos with the names `dog.jpg` and `bus.jpg`. Example for
Bash or Zsh, from the directory containing the downloaded fixtures:

```sh
adb -s DEVICE shell run-as com.bluegrain.languagevision mkdir -p files/fixtures
for file in dog.jpg bus.jpg; do
  adb -s DEVICE shell -T "run-as com.bluegrain.languagevision sh -c 'cat > files/fixtures/$file'" < "$file"
done
adb -s DEVICE shell am instrument -w \
  com.bluegrain.languagevision.test/com.bluegrain.languagevision.VisionChecks
```

Run `-e onlineOnly true` on the instrumentation command to exercise the
delayed loopback adapter and replayed camera motion without photo fixtures
or a Gemini key. Run `-e replayOnly true` to check the recap, replay, and
simulated voice recovery with fixture detections and a recording speech engine.
The fixture calls the app's settings-return handler directly. It runs without
photo fixtures or a device voice. Repeat the check with Android font scale set
to 1.5 to verify the compact layout with larger text.

The smoke set includes known objects, a black frame, a still image, a stationary
sequence, and a synthetically shifted scene. The last checks image motion, not
world-relative motion. An optional instrumentation parameter
`-e adapter http://127.0.0.1:8767` checks an adapter that returns the expected
fixture results. Production accuracy needs representative footage with working
distances, lighting, camera motion, and action labels.

[lite]: https://huggingface.co/litert-community/MediaPipe-ObjectDetector-EfficientDet-Lite0
[ssd]: https://huggingface.co/litert-community/MediaPipe-ObjectDetector-SSD-MobileNet-V2
[owl]: https://huggingface.co/google/owlv2-base-patch16-ensemble
[yolo]: https://docs.ultralytics.com/models/yolo26/
[yolo-weights]: https://github.com/ultralytics/assets/releases/download/v8.4.0/yolo26n.pt
[yolo-license]: https://www.ultralytics.com/license
[dog]: https://storage.googleapis.com/download.tensorflow.org/example_images/YellowLabradorLooking_new.jpg
[bus]: https://raw.githubusercontent.com/ultralytics/assets/main/im/bus.jpg

[gemini]: https://aistudio.google.com/docs/models/gemini-3.1-flash-lite
