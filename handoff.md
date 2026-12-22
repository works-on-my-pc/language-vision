# Handoff: small vision models for a glasses-to-phone language-learning app

Prepared: 2026-12-13  
User timezone: America/Santo_Domingo  
Status: research handoff; no application implemented and no models benchmarked by us.

## 1. Read this first

The user wants a camera-based language-learning experience, initially discussed in the context of Meta glasses. The app should find objects, select or point at them one by one, and pronounce their names in a foreign language. The user separately requested models that understand actions or states, for example a car moving versus stationary or a bird flying.

The user explicitly specified target hardware: Samsung Galaxy S23 and higher, plus high-end iPhones and Google phones. Treat the base Galaxy S23 as the proposed performance baseline. Specific iPhone/Pixel generations and whether Galaxy FE variants are included have not been specified.

The latest request was to identify a recently seen post about a small model. A follow-up asked for this handoff file with all research for another agent. The exact remembered post has NOT been identified. An asynchronous question asked which platform, wording, screenshot, or link the user remembers; no answer had arrived when this file was prepared.

The recent-post search found material that should be considered before freezing the earlier model recommendation:

- VisionPsy2, announced December 3, 2026: especially plausible if the post emphasized a tiny model running offline on a phone.
- EfficientStream, paper posted December 10, 2026: especially plausible if it emphasized continuous video, smart glasses, low battery use, or a 0.8B model.
- Kyutai MIRAGE, announced December 8, 2026: streaming models that decide when to respond.
- Liquid AI LFM3-VL-2B: October 27 release and November 2 iPhone camera/voice demonstrations.

These are candidates, not a claim that any one is the user's post. The earlier recommendation of YOLOE plus SmolVLM2 was provisional and predates this more focused recent-release search.

## 2. User intent and scope

### Confirmed

- Detect and locate multiple objects from a camera feed.
- Select objects individually.
- Speak object names in a foreign language.
- Separately recognize what objects are doing.
- Target Galaxy S23-class and newer flagship phones, iPhone, and Pixel.
- Research small models and identify the recently seen post.
- Deliver a portable Markdown handoff.

### Working assumptions, not confirmed requirements

- Inference should run on the phone receiving frames from the glasses.
- Offline operation is desirable, but the user has not explicitly prohibited all cloud processing.
- A consumer application is being explored; commercial licensing constraints are not yet specified.
- A short delay for a spoken action description may be acceptable. No maximum latency, battery budget, or session duration was set.
- The target foreign languages and desired noun/action vocabulary remain unspecified.

### Earlier context that still needs separate verification

The conversation began with questions about Meta AR glasses, Bluetooth audio/video transport, access from a custom app, and whether an existing app already provides this experience. This research focused on models and mobile inference. Do not claim that glasses SDK access, transport, background streaming, display overlays, or an existing app meeting all requirements have been validated by this handoff.

Determine the exact glasses product before promising an in-lens pointer or world-anchored label. A detector's image rectangle does not by itself provide a calibrated AR overlay. Check current official Meta SDK documentation for supported devices, camera permissions, stream formats, session limits, audio routing, and transport.

No app was built, no hardware was connected, no weights were downloaded or executed, and no external messages were sent.

## 3. Recently seen post: strongest candidates

### 3.1 VisionPsy2 — December 3, 2026

Sizes: 490M and 850M parameters. The official announcement demonstrates offline phone image understanding, including kitchen items, bookshelves, and a Spanish question about a street sign. A prominent promotional hook is outperforming selected substantially larger models.

The authors report single-image phone measurements, including a roughly 128-token answer in under four seconds and about 1.2 GB peak memory for the 850M model on a Galaxy S26+. These are author-reported results, not our tests. The evidence establishes image/multi-image question answering; native continuous temporal-action recognition was not established. [P1] [P2]

Recognition links:

- [Official announcement][P1]
- [Technical release article][P2]
- [Model collection](https://huggingface.co/collections/qvac/visionpsy2)
- Possible original QVAC X post: https://x.com/qvac/status/2128489893164925229

The X URL was found through a secondary index and was not directly readable. Use the official announcements for factual support.

### 3.2 EfficientStream — December 10, 2026

The paper describes streaming video models including a 0.8B variant and explicitly discusses phone/smart-glasses assistants. Its distinctive reported result is one hour of live video on an iPhone 17 Pro using 8% battery, with 0.12 seconds to first token. That figure is not a complete-answer time or a guarantee for Galaxy S23. [P3]

The repository contains code. Its model table lists 0.8B, 2B, and 4B versions, but a usable checkpoint download was not verified. The paper still says code/models will be released. Do not present it as a verified ready-to-install phone package. The implementation describes state decisions after one-second chunks; it is not claiming a fresh full semantic answer on every camera frame. [P4]

Recognition links:

- [Author's Hugging Face paper post and comment][P5]
- [Paper][P3]
- [Repository][P4]

### 3.3 Kyutai MIRAGE — December 8, 2026

A family of seven streaming video models from 0.8B to 9B. The system samples one frame per second and decides whether to reply or remain silent. The public example includes waiting for a requested bus and later recalling a previously seen sign. These are unusually close to event-aware camera assistants. [P6] [P7]

The repository provides inference/training code and links weights. The public recorded live demonstration uses a 9B demo model, so do not attribute its apparent performance to the smallest checkpoint. No controlled Galaxy S23 or Pixel latency for the 0.8B variant was verified. The repository code is MIT; inspect individual weight licenses separately. [P7]

Recognition links:

- [Announcement][P6]
- [Code and model links][P7]
- [Live demo](https://mirage.kyutai.org)

The announcement page was indexed but its direct reader returned a redirect/blank page; the repository was readable. Do not confuse this project with the unrelated mirage-project compiler repository.

### 3.4 LFM3-VL-2B — October 27 release; November 2 phone posts

Liquid AI's model card specifies about 1.92B total parameters and actual video input. The release is larger than the sub-1B candidates. [P8] [P9]

A particularly recognizable iPhone demonstration shows the Local LLM app looking at a desk, then around a room, and giving spoken descriptions in airplane mode. Liquid's own page preserves the posts and dates. The author explicitly states that waiting was sped up five times while speech remained normal speed; the edited video cannot establish real response latency. [P10]

- [Desk demo on X](https://x.com/TonyZ278264/status/2117458218347589780)
- [Room demo on X](https://x.com/TonyZ278264/status/2117458389546463497)
- [Liquid's page preserving the posts][P10]
- [Model card][P9]

Direct X retrieval was blocked; Liquid's page supplies the primary published context.

### 3.5 Older releases that may have been reposted

| Candidate | Original date | Recognition clue | Relevant distinction |
| --- | --- | --- | --- |
| LFM2.5-VL-450M | April 8, 2026 | 450M, bounding boxes, browser camera demo, smart-glasses use cases | Supports image grounding; do not infer joint temporal understanding merely from repeated camera input. [P11] |
| Apple FastVLM / 0.5B webcam demo | Apple article July 23, 2025; demo thread August 29, 2025 | Apple, WebGPU/browser, live captions, an 85x speed claim | The inspected demo processes individual camera frames. Do not treat that loop as proof of multi-frame action reasoning. [P12] |
| SmolVLM / PocketPal | May 16, 2025 | 500M, offline phone, PocketPal, webcam description | Original post is dated and links the webcam implementation. [P13] |
| SmolVLM2 | February 20, 2025 | 256M/500M/2.2B, local iPhone video, VLC, video highlights | Actual video-input family; the local iPhone demonstration uses 500M. [V3] |

Additional useful links:

- LFM2.5 browser demo: https://huggingface.co/spaces/LiquidAI/LFM2.5-VL-450M-WebGPU
- FastVLM original thread, linked from Apple's article: https://x.com/xenovacom/status/1961454543503344036
- FastVLM browser demo: https://huggingface.co/spaces/apple/fastvlm-webgpu
- SmolVLM webcam repository: https://github.com/ngxson/smolvlm-realtime-webcam

An anonymous FastVLM2 submission appeared in search, but Apple affiliation and released weights were not established. Do not present FastVLM2/FastVLM3 as confirmed Apple releases.

## 4. Distinguish the tasks before selecting models

1. Object detection: find multiple objects and return rectangles, labels, and scores.
2. Tracking: associate the same physical object across frames.
3. Motion estimation: determine motion relative to the scene, accounting for camera movement.
4. Action classification: choose a learned label from a temporal clip or stream.
5. Video-language understanding: describe a sequence in text, potentially with a flexible vocabulary.
6. Translation and speech: produce an appropriate foreign-language phrase and pronounce it.

An image classifier or image-text embedding model is not a complete multi-object detector. A video classifier does not necessarily attach actions to individual tracked objects. A camera-captioning demo can repeatedly caption still frames without understanding motion.

The app can map stable object/action IDs to curated translated phrases. It does not need the detector itself to support every spoken language.

## 5. Small object-detector shortlist

Published sizes are model artifacts or parameters as labeled, not complete application RAM. Timings use different hardware, delegates, resolutions, and precision, so they are not a direct ranking.

| Model | Size | Input | Published evidence | Intended role |
| --- | --- | --- | --- | --- |
| NanoDet-Plus-m | 1.17M parameters; 1.2 MB INT8 / 2.3 MB FP16 | 320 or 416 square | Kirin 980 CPU/ncnn: 11.97 ms at 320; 19.77 ms at 416 | Very small baseline; Apache-2.0 code. [D1] |
| EfficientDet-Lite0 INT8 | 4,602,795 bytes, about 4.60 MB | 320 square | Pixel 6 MediaPipe CPU: 29.31 ms | Straightforward Android/iOS prototype. [D2] [D3] |
| EfficientDet-Lite2 INT8 | 7,515,971 bytes, about 7.52 MB | 448 square | Pixel 6 MediaPipe CPU: 70.91 ms | Accuracy experiment if the extra cost is justified. [D2] [D4] |
| SSD MobileNetV2 FP16 | 5,918,749 bytes, about 5.92 MB | 256 square | Pixel 6: 37.35 ms CPU / 28.16 ms GPU | Alternative compact mobile detector. [D2] [D5] |
| YOLO11n | About 2.6M parameters | 640 square in cited test | Published Galaxy S23 QNN NPU FP16: 5.545 ms | Concrete Snapdragon optimization baseline. [D6] |
| YOLO26n | 2.4M parameters; Core ML package 5.1 MB FP16 or 2.7 MB compressed 8-bit weights | 640 square | iPhone 17 Pro: about 4.7 ms with CPU+Neural Engine allowed | Current YOLO baseline. [D7] [D8] |
| YOLOE-26n | Compact open-vocabulary model; exact current checkpoint file size not verified | Usually evaluated at 640 | No directly verified S23/Pixel benchmark for this exact variant | Broader everyday-object vocabulary. [D9] |

The first six standard pretrained detector options use the 80-class COCO vocabulary. More output languages do not expand visual class coverage. For SSD, label-slot counts including gaps/background must not be described as 90 or 91 distinct objects.

### YOLOE details relevant to the app

YOLOE supports text-specified categories and a separate prompt-free model with 4,585 names. Precompute the desired noun embeddings before mobile export; exported classes are then fixed until another export. This avoids shipping the text encoder solely to prepare vocabulary on the phone. Visual prompts produce generic labels unless the app supplies a mapping. [D9]

The published 3.9M parameter figure for YOLOE-26n describes the paper's detection configuration. Released segmentation checkpoints have additional components. Do not advertise a calculated 7.8 MB FP16 estimate as the actual downloadable checkpoint size.

The original YOLOE paper reports 73.3 inferences/second for YOLOE-11-S and 64.3 for YOLOE-v8-S on iPhone 12/Core ML. These are model measurements, not sustained glasses-to-speech rates or a benchmark for the newer nano checkpoint. [D10]

## 6. Action classifiers and video-language models

### 6.1 Tiny action classifiers

| Model | Published artifact / parameters | Published mobile timing | Important restriction |
| --- | --- | --- | --- |
| MoViNet-A0 Stream INT8 | 3.1 MB | Pixel 4 CPU, one thread: 5 ms/update | Supplied model recognizes Kinetics-600 human actions. |
| MoViNet-A1 Stream INT8 | 4.5 MB | Same device: 8 ms/update | Same vocabulary limitation. |
| MoViNet-A2 Stream INT8 | 5.1 MB | Same device: 15 ms/update | Same vocabulary limitation. |
| X3D-XS | About 3.79M parameters; standard and optimized checkpoints | Mobile examples exist; phone attribution conflicts in official pages | Kinetics-400; a clip classifier, not per-object action localization. |

MoViNet retains temporal state. A 5 ms computational update is not enough observation time to establish an action. For bird flying/perched or car states, fine-tune with appropriate labeled clips rather than passing crops into the original human-action head and expecting new labels. [A1]

X3D's model-zoo and accelerator pages disagree on whether the same legacy mobile results used Samsung S8 or S9. No precise phone comparison was used in the recommendation. MobileNetV2+TSM is another research option, but it was not selected because a clean current phone deployment/benchmark was not established. [A2]

### 6.2 General video models investigated before the newest releases

| Model | Full-precision artifact | Role and limitation |
| --- | --- | --- |
| SmolVLM2-500M-Video-Instruct | About 2.03 GB FP32; roughly 1 GB at 16-bit precision by calculation | Actual video input; local iPhone demonstration. Preferred initial general-action experiment before the recent-release search. [Published files](https://huggingface.co/HuggingFaceTB/SmolVLM2-500M-Video-Instruct/tree/main), [V1], [V3]. |
| SmolVLM2-256M-Video-Instruct | 256M parameter class; quantized download below | Smaller experimental release; not assumed equivalent in quality to 500M. [V3] |
| Qwen3.5-0.8B | About 1.75 GB mixed BF16/FP32 published weights | Explicit video interface; no verified end-to-end S23/Pixel action latency in this research. [Published weight file](https://huggingface.co/Qwen/Qwen3.5-0.8B/blob/main/model.safetensors-00001-of-00001.safetensors), [V2]. |

These can be asked to describe a short sequence, but native video support alone does not prove accurate car/bird action recognition. The app still needs localization/identity, and its actual camera footage is the relevant test set.

### 6.3 Verified smaller llama.cpp downloads

Include both the decoder and the matching vision/projector file.

| Model | Decoder | Vision/projector | Combined weights |
| --- | --- | --- | --- |
| SmolVLM2-256M | Q4_K_M, 131 MB | Q8_0, 104 MB | 235 MB |
| SmolVLM2-500M | Q8_0, 437 MB | Q8_0, 109 MB | 546 MB |
| Qwen3.5-0.8B | Q4_0, 563 MB | Q8_0, 116 MB | 679 MB |

These file sizes were read from ggml-org repositories, not estimated from parameter counts. They exclude runtime state, decoded frames, tensors, app code, and OS memory. GGUF files are for the llama.cpp route; MLX uses its own conversion. Quantized vision quality needs measurement. [V4] [V5] [V6]

## 7. Phone compatibility and acceleration

### 7.1 Detector deployment matrix

| Device/chip class | Proposed path | Verified boundary |
| --- | --- | --- |
| Galaxy S23, Snapdragon 8 Gen 2 | Qualcomm QNN or LiteRT CompiledModel with Qualcomm backend | Snapdragon 8 Gen 2/SM8550 is explicitly supported; an S23 model benchmark exists. [R1] [D6] |
| Later Snapdragon Galaxy flagships | Same family of backend, validated per chip | Do not assume one compiled NPU binary fits every generation. |
| Exynos 2400 Galaxy variants | CPU/GPU baseline | Current LiteRT Samsung NPU supported-SoC list does not include 2400. [R2] |
| Exynos 2500/2600 | LiteRT Exynos AI LiteCore where integration is supported | Listed by provider documentation; additional runtime integration is needed. [R2] |
| Pixel with Tensor G3/G4 | CPU/GPU baseline | Not listed in the current vendor-specific Tensor SDK support table; broader generic pages are inconsistent. [R3] |
| Pixel with Tensor G5/G6 | LiteRT CompiledModel + Tensor SDK | Explicit support; Tensor SDK beta uses ahead-of-time compilation, not JIT. [R3] [R4] [R5] |
| Recent iPhone Pro | Core ML export | CPU/GPU/Neural Engine placement is chosen by Core ML within allowed compute units. [R6] |

The current Tensor release notes map Pixel 10/11 to G5/G6. This is a documentation snapshot dated December 13, 2026, not a permanent device support promise. Some Galaxy models have regional Snapdragon/Exynos differences; route by actual chipset.

MediaPipe Tasks CPU/GPU delegate selection is distinct from LiteRT's vendor-specific NPU integration. An INT8 .tflite model does not automatically execute on an NPU.

### 7.2 Video-language runtime choice

- Android: llama.cpp/libmtmd is a concrete native integration candidate. Android build documentation exists, and ordered video-frame/timestamp support was merged in June 2026. A mobile app can supply decoded frames rather than rely on the desktop FFmpeg helper. Start with correct CPU behavior, then measure the chosen GPU backend. [R7] [R8]
- iPhone: MLX Swift/MLXVLM has SmolVLM2 video-sequence processing. MLX uses CPU/GPU; it is not automatic Apple Neural Engine acceleration. [R9] [R10]
- Do not assume that a LiteRT-LM conversion preserves every temporal-video capability of the original model. Exact conversions found during research were oriented toward single-image conversations; verify frame-sequence handling before selecting that route.
- Qualcomm text token-generation benchmarks do not establish video encoding or complete action-description latency.
- A model fitting in storage does not establish acceptable working RAM, sustained heat, or battery consumption.

### 7.3 Benchmark interpretation

The S23 reference is a pinned Qualcomm YOLO11-N FP16/QNN result at 640x640. The iPhone result is YOLO26n at 640 with compressed 8-bit weights and FP16 compute, requesting CPU plus Neural Engine. Do not compare them as a controlled phone race.

The iPhone source reports short repeated single-image measurements after warmup, not a long live-camera session. Its compressed weights do not imply INT8 activations. Core ML can place different layers on different allowed processors.

For the eventual app, measure camera-frame age, decoding/preprocessing, detection, association, temporal observation, video encoding, text generation, translation, and speech separately.

## 8. Proposed application design

This is a design recommendation, not an implemented system or a benchmark.

1. Obtain timestamped frames from the supported glasses camera API.
2. Keep a bounded in-memory frame buffer; persistent video storage is not required by the product idea.
3. Detect objects at an initial target of about 10 updates per second; tune after measurement.
4. Track objects and estimate background/camera motion.
5. Select one object for the lesson and retain its identity.
6. Use the appropriate action path:
   - Motion relative to the scene for moving/stationary.
   - A trained small temporal classifier for a bounded action vocabulary.
   - A video-language model or streaming model for broader descriptions.
7. Stabilize the output across time and allow an unknown/unclear state.
8. Translate a structured object/action result into a curated or generated phrase.
9. Speak once, with controls for next object, repetition, and pronunciation speed.

Example internal result:

    {
      "track_id": 17,
      "object": "bird",
      "action": "flying",
      "action_status": "supported",
      "target_language": "es",
      "spoken_text": "El pájaro está volando."
    }

Do not use a language model's self-reported confidence as if it were a calibrated probability. Calibrate decisions on representative footage.

### Why tracking matters

A stationary object changes image position when the wearer turns their head. Conversely, the wearer can follow a moving object so it stays centered. A simple rectangle-center displacement threshold is insufficient. Norfair provides a useful Python reference for background-motion estimation and tracking; it is not a ready-made Android SDK. [T1]

A stationary car may be stopped at a traffic light rather than parked. A flying bird may glide without flapping. A tightly cropped moving object may lose background information needed to interpret its motion. Preserve enough scene context and distinguish observation from inference.

## 9. Licensing and selection notes

These are source license identifiers, not a complete legal assessment.

- NanoDet code and the cited EfficientDet artifacts: Apache-2.0. [D1] [D3]
- SmolVLM2 and Qwen3.5 model cards / cited quantized packages: Apache-2.0. [V1] [V2] [V4] [V5] [V6]
- Ultralytics YOLO implementations/models: AGPL-3.0 with an Enterprise licensing option. Do not describe them as unrestricted permissive components. [L1]
- MoViNet and PyTorchVideo code licenses should be distinguished from any particular downloaded checkpoint terms.
- VisionPsy2 announcement identifies Apache-2.0. [P1]
- LFM3-VL-2B card identifies the LFM license. [P9]
- MIRAGE repository is MIT for code; weight terms require checkpoint-specific review. [P7]
- FastVLM was retained as a post-identification clue rather than selected for deployment; inspect its separate model license before product use.

## 10. Decisions already communicated, and what changes now

Before the newest-post search, the suggested prototype was:

- YOLOE-26n for a broad noun vocabulary.
- Tracking with camera-motion compensation.
- SmolVLM2-500M on selected short sequences.
- MoViNet-A0 fine-tuning if the action vocabulary becomes bounded.
- Galaxy S23 as the performance budget.
- Core ML for iOS detectors; LiteRT/QNN plus fallback for Android.

Keep this as a baseline, not a final purchase or implementation decision. The newly found candidates deserve a focused comparison:

- VisionPsy2 and LFM2.5-VL-450M for compact image understanding/grounding.
- EfficientStream and MIRAGE for continuous event-aware video, after checking actual deployment artifacts and licenses.
- LFM3-VL-2B for native video if a larger model fits.
- SmolVLM2 as an established small video baseline.

No evidence collected here establishes one model as best for every target device or the user's particular objects/actions.

## 11. Recommended next work for another agent

1. Show the recent-post candidates and ask for a recognizable clue if the user does not identify one. Do not restart an unrestricted model survey.
2. Confirm the exact glasses product and current camera SDK access. Separate phone processing from glasses display capabilities.
3. Ask only the missing product questions that affect selection: languages, noun/action list, continuous versus user-triggered descriptions, acceptable response delay, and offline requirements.
4. Verify downloadable checkpoints and mobile runtime compatibility for the selected recent model. EfficientStream availability is especially unresolved.
5. Build a small evaluation set from representative phone/glasses footage, including moving camera, stationary camera, occlusion, small distant birds, parked/stopped/moving cars, and unclear examples.
6. Compare detection-only, tracking/motion, and semantic-action components independently.
7. Benchmark on a base S23, an Exynos variant if supported, a Pixel target, and a high-end iPhone.
8. Record complete-answer latency, action accuracy, object-ID stability, peak RAM, and sustained battery/heat behavior. Keep published single-image and text-token rates separate.
9. Choose a runtime and model only after that focused evaluation; retain a CPU/GPU fallback where NPU coverage is incomplete.

A reasonable first experiment is 10 detector updates/second plus a handful of timestamped frames for the selected object. That is an adjustable starting configuration, not a performance promise. Rapid actions may require denser sampling.

## 12. Open questions and cautions to preserve

- Which post did the user actually see?
- Which exact glasses model and phone variants are intended?
- Does pointing mean a phone-screen rectangle, spoken positional cue, an in-lens label, or world-anchored AR?
- Is arbitrary noun discovery essential, or is a curated vocabulary sufficient?
- Must actions be arbitrary, or can the product support a defined list?
- Are there commercial distribution constraints?
- What are the desired languages, speech quality, latency, and session length?
- Do not claim that a standard human-action checkpoint recognizes arbitrary animal/object states.
- Do not equate video frame-sampling rate with inference speed.
- Do not equate first-token latency with complete-answer latency.
- Do not omit vision/projector files from a VLM deployment size.
- Do not treat repeated single-image captions as verified temporal understanding.
- Do not extrapolate a 9B hosted demo to a 0.8B phone checkpoint.
- Do not use desktop GPU measurements or industrial proxy-chip results as phone measurements.
- Recheck version-sensitive runtime and checkpoint support before implementation.

## 13. Primary source index

### Recent-post identification

[P1]: https://qvac.tether.io/blog/on-device-vision-ai-visionpsy2
[P2]: https://huggingface.co/blog/qvac/visionpsy2-blog
[P3]: https://arxiv.org/abs/2612.17232
[P4]: https://github.com/ahmedheakl/EfficientStream
[P5]: https://huggingface.co/papers/2612.17232
[P6]: https://kyutai.org/mirage/
[P7]: https://github.com/kyutai-labs/mirage
[P8]: https://www.liquid.ai/blog/lfm3
[P9]: https://huggingface.co/LiquidAI/LFM3-VL-2B
[P10]: https://www.liquid.ai/shoutouts
[P11]: https://www.liquid.ai/blog/lfm2-5-vl-450m
[P12]: https://machinelearning.apple.com/research/fast-vision-language-models
[P13]: https://huggingface.co/posts/loubnabnl/367240842210951

- [P1 — QVAC VisionPsy2 announcement][P1]
- [P2 — VisionPsy2 technical release][P2]
- [P3 — EfficientStream paper][P3]
- [P4 — EfficientStream repository][P4]
- [P5 — EfficientStream author post][P5]
- [P6 — MIRAGE announcement][P6]
- [P7 — MIRAGE code and model links][P7]
- [P8 — LFM3 launch][P8]
- [P9 — LFM3 vision model][P9]
- [P10 — Liquid's preserved community demonstrations][P10]
- [P11 — LFM2.5-VL-450M launch][P11]
- [P12 — Apple FastVLM article][P12]
- [P13 — SmolVLM PocketPal post][P13]

### Detectors, actions, and weights

[D1]: https://github.com/RangiLyu/nanodet
[D2]: https://developers.google.com/edge/mediapipe/solutions/vision/object_detector
[D3]: https://huggingface.co/litert-community/MediaPipe-ObjectDetector-EfficientDet-Lite0
[D4]: https://huggingface.co/litert-community/MediaPipe-ObjectDetector-EfficientDet-Lite2
[D5]: https://huggingface.co/litert-community/MediaPipe-ObjectDetector-SSD-MobileNet-V2
[D6]: https://huggingface.co/qualcomm/YOLOv11-Detection/blob/af104380457eda0e213c91dcddc04d9011c41bb4/README.md
[D7]: https://docs.ultralytics.com/models/yolo26/
[D8]: https://docs.ultralytics.com/integrations/coreml/
[D9]: https://docs.ultralytics.com/models/yoloe/
[D10]: https://arxiv.org/html/2503.07465v2
[A1]: https://github.com/tensorflow/tensorflow/blob/master/tensorflow/lite/g3doc/examples/video_classification/overview.md
[A2]: https://pytorchvideo.readthedocs.io/en/latest/model_zoo.html
[V1]: https://huggingface.co/HuggingFaceTB/SmolVLM2-500M-Video-Instruct
[V2]: https://huggingface.co/Qwen/Qwen3.5-0.8B
[V3]: https://huggingface.co/blog/smolvlm2
[V4]: https://huggingface.co/ggml-org/SmolVLM2-256M-Video-Instruct-GGUF/tree/main
[V5]: https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF/tree/main
[V6]: https://huggingface.co/ggml-org/Qwen3.5-0.8B-GGUF/tree/main

- [D1 — NanoDet][D1]
- [D2 — MediaPipe detector and benchmarks][D2]
- [D3 — EfficientDet-Lite0 artifacts][D3]
- [D4 — EfficientDet-Lite2 artifacts][D4]
- [D5 — SSD MobileNetV2 artifacts][D5]
- [D6 — Pinned Qualcomm S23 benchmark][D6]
- [D7 — YOLO26][D7]
- [D8 — Core ML export and iPhone measurements][D8]
- [D9 — YOLOE prompting/export][D9]
- [D10 — YOLOE paper and iPhone 12 measurements][D10]
- [A1 — MoViNet mobile models][A1]
- [A2 — X3D model zoo][A2]
- [V1 — SmolVLM2-500M][V1]
- [V2 — Qwen3.5-0.8B][V2]
- [V3 — SmolVLM2 release and iPhone demonstration][V3]
- [V4 — SmolVLM2-256M GGUF][V4]
- [V5 — SmolVLM2-500M GGUF][V5]
- [V6 — Qwen3.5-0.8B GGUF][V6]

### Runtime, tracking, and license references

[R1]: https://developers.google.com/edge/litert/next/qualcomm
[R2]: https://developers.google.com/edge/litert/next/samsung
[R3]: https://developers.google.com/edge/litert/next/tensor-sdk
[R4]: https://developers.google.com/edge/tensor-sdk/release-notes
[R5]: https://developers.google.com/edge/litert/next/npu
[R6]: https://developer.apple.com/documentation/coreml
[R7]: https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md
[R8]: https://github.com/ggml-org/llama.cpp/pull/24269
[R9]: https://github.com/ml-explore/mlx-swift-lm/blob/main/Libraries/MLXVLM/Models/SmolVLM2.swift
[R10]: https://github.com/ml-explore/mlx/blob/main/README.md
[T1]: https://tryolabs.github.io/norfair/dev/reference/camera_motion/
[L1]: https://www.ultralytics.com/license

- [R1 — Qualcomm LiteRT NPU][R1]
- [R2 — Samsung Exynos LiteRT NPU][R2]
- [R3 — Tensor SDK supported chips][R3]
- [R4 — Tensor SDK release notes][R4]
- [R5 — Unified NPU integration][R5]
- [R6 — Apple Core ML][R6]
- [R7 — llama.cpp Android][R7]
- [R8 — llama.cpp video input implementation][R8]
- [R9 — SmolVLM2 Swift video processor][R9]
- [R10 — MLX compute support][R10]
- [T1 — Norfair camera-motion estimation][T1]
- [L1 — Ultralytics licensing][L1]

All numerical results above are published/source-reported unless explicitly labeled as a calculation or proposed configuration. No local inference measurements were made.
