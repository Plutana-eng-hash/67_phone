# 67_phone

Native Android screen-based human pose estimation with a transparent, non-touchable skeleton overlay.

## Current fast Android engine

The APK bundles **MoveNet MultiPose Lightning (TFLite)**. It is a single-stage, multi-person model designed for real-time mobile use, predicts 17 body keypoints, and can detect up to six people in one frame. The live engine is local/offline after installation.

## Model picker

Tap **Choose AI model file** and select a model from Android's file picker. Imports are copied into the app's private storage; they are not uploaded.

Recognized extensions:
- `.tflite` — loaded dynamically when its tensor contract matches the MoveNet MultiPose 256x256 RGB input and [1, 6, 56] output.
- `.onnx` — imported and retained; needs an ONNX Runtime adapter plus model-specific input/output mapping before it can drive the skeleton.
- `.pte` — imported and retained; needs a matching ExecuTorch runtime/backend and pose-output adapter.
- `.pt` — accepted by the model picker, copied into private storage, listed in Installed, and removable. TorchScript `.pt` archives still need a compatible Android runtime plus a model-specific input/output adapter. Training checkpoints need their original architecture and export; a `.pt` extension alone does not identify the format.
- `.pth` — imported and retained as PyTorch checkpoints; raw state dictionaries cannot run on Android directly. They need the exact Python architecture and an export step.
- `.ort` — imported and retained; requires a compatible ONNX Runtime model package.

If a selected TFLite file is incompatible, the app falls back to its built-in MoveNet model instead of stopping detection. Use **Use built-in fast human model** to reset the selection.

## Researched .pth checkpoint

The build workflow downloads the official OpenMMLab **RTMPose-Tiny AIC-COCO** checkpoint into `models/checkpoints/rtmpose-tiny-aic-coco.pth`, verifies its SHA-256, and publishes it as the separate Actions artifact `67_phone-rtmpose-tiny-pth`.

This is a genuine pretrained human-pose `.pth` checkpoint. It is not the APK's live engine: RTMPose is a top-down pose estimator and requires a person detector to supply person crops, its matching MMPose architecture/config, and export/runtime work. Putting this raw checkpoint into the APK and pretending TensorFlow Lite can load it would not work. MoveNet MultiPose is kept as the default because it already performs multi-person detection and pose estimation in one mobile-oriented model.

## On-device module library

The app includes a searchable **Module library** under Detection model. Discover and Installed tabs separate available downloads from files stored on the phone. Catalog downloads are fetched over HTTPS, limited to 500 MB, and checked against the catalog SHA-256 before they are moved into private app storage. Installed files can be selected (for supported TFLite models) or deleted individually. Imported model files are also listed in Installed.

The current in-app built-in catalog contains all bundled entries (including PHI AI V3 Enemy Detector, MoveNet MultiPose Lightning, and RTMPose-Tiny AIC-COCO). Library cards show a distinct model illustration, exact model name, format/compatibility details, and a live download progress bar while a file is transferring. The Installed tab remains the place to manage completed local files.

The current built-in catalog contains:
- **PHI AI V3 · Enemy Detector (TFLite):** the exported 320×320 YOLO Enemy detector. It runs through the separate YOLO TFLite engine; it does not replace MoveNet's human skeleton pipeline.
- **MoveNet MultiPose Lightning (TFLite):** the built-in multi-person human pose model used for skeleton/keypoint detection.
- **RTMPose-Tiny AIC-COCO (.pth):** official checkpoint retained locally for conversion/research; it is not executable in the current TFLite engine and is clearly marked as such.

The catalog deliberately does not label arbitrary ONNX, ExecuTorch, or PyTorch files as runnable. A matching runtime and model-specific adapter are required.

### External model sources

The Module library opens external model providers directly in the phone's browser and carries the search term into the provider search where supported. Sources include Hugging Face, MossyModels, TensorFlow Hub, ONNX models, ExecuTorch, and OpenMMLab. MossyModels searches use a browser search restricted to its model pages. The original ONNX Model Zoo is archived, so ONNX discovery opens the current ONNX model collection on Hugging Face. Sign-in, download permissions, and provider verification stay on the official websites. No provider API keys, Cloudflare Worker, or server proxy are required by the app.

After downloading a model in the browser, import its file into the app. External files are stored locally and are not automatically marked compatible. The live detector activates only a validated TFLite model matching its MoveNet tensor contract.

## Why these formats are different

- **TFLite**: the current Android runtime; smallest integration and a mature mobile inference path.
- **ONNX**: portable graph format; ONNX Runtime Mobile can use CPU/XNNPACK or Android NNAPI, but accelerator speed and operator support depend on the phone/model.
- **ExecuTorch `.pte`**: native PyTorch deployment format with Android CPU, Vulkan and vendor-specific backends; it must be exported/lowered for the selected backend.
- **PyTorch `.pth`**: normally weights/state-dict, not a portable executable graph. It cannot be safely loaded without its exact architecture.

There is no universal loader that can correctly run every arbitrary model file. The app therefore identifies/imports formats and only activates a model when its runtime and output contract are supported. PyTorch `.pt` and `.pth` files are preserved in Installed, but are not falsely marked runnable.

## Use

1. Install the APK.
2. Allow Display over other apps.
3. Tap Start screen detection and approve Android's screen-capture prompt.
4. Toggle the skeleton overlay in the app or persistent notification.

Screen analysis stays on-device. Android shows its screen-capture indicator. The overlay is non-touchable so taps reach the app underneath. Android 12+ imposes touch pass-through limits on overlays; device/vendor behavior can still vary.

## Build, signing and updates

Open **Actions → Build and Release 67_phone**.

- A push to `main` runs compile/unit-test validation only; it does not publish a debug APK.
- A signed release APK is built only when the four persistent signing secrets below are configured.
- To publish a GitHub Release, run the workflow manually with **publish_release** enabled, or push a version tag such as `v1.0.180`. The release contains `67_phone-release.apk` and its SHA-256 file.
- The workflow checks the APK signature, package ID and ZIP alignment before publishing. CI version codes increase with the workflow run number.

### One-time signing setup

Android accepts an in-place update only when the package ID matches, the signing certificate matches (or has a valid key-rotation proof), and the incoming version code is not lower than the installed one. Keep the release keystore safe and reuse it for every future build.

Create these repository Actions secrets (Settings → Secrets and variables → Actions → New repository secret):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Entire contents of the provided `ANDROID_KEYSTORE_BASE64.txt` file |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password supplied with the signing key |
| `ANDROID_KEY_ALIAS` | `plutana67release` |
| `ANDROID_KEY_PASSWORD` | Same password as the keystore password |

Do not commit the keystore, its Base64 text, or passwords into the repository. Keep an offline backup of the keystore and passwords; losing them prevents future updates signed with that identity.

The generated release certificate SHA-256 fingerprint is `84:65:01:1C:F8:E2:CA:72:1E:42:41:F2:46:EF:88:44:00:A6:3A:84:EA:47:8A:C1:68:06:75:A5:A5:AE:F5:50` (alias `plutana67release`). The keystore was validated with that alias and is valid through May 2054. This fingerprint is public; the keystore and passwords are private.

**First release transition:** the previously generated debug APKs used an ephemeral GitHub runner debug key. They cannot be updated by a newly created release key. If that older debug build is installed, uninstall it once, install the first signed release APK, and then all later APKs built with the saved release key can update it without uninstalling. Export/restore app settings first if you need to keep them.

The workflow intentionally refuses to publish an unsigned release APK. If signing secrets are missing, it will not label a debug build as an update.
## References

- MoveNet: https://www.tensorflow.org/hub/tutorials/movenet
- RTMPose model collection/config: https://github.com/open-mmlab/mmpose/blob/main/configs/body_2d_keypoint/rtmpose/coco/rtmpose_coco.yml
- ONNX Runtime mobile: https://onnxruntime.ai/docs/tutorials/mobile/
- ExecuTorch Android: https://docs.pytorch.org/executorch/stable/getting-started.html


