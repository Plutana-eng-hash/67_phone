# 67_phone

Android real-time screen detection with a transparent skeleton overlay.

## Features

- On-device human pose detection with MoveNet MultiPose.
- Separate YOLO TFLite detection engine.
- Import and manage local model files.
- Browse and download models from supported providers.
- Live detection overlay and diagnostic output.
- CPU/GPU acceleration with fallback where supported.

## Install and use

1. Download the latest APK from [GitHub Releases](https://github.com/Plutana-eng-hash/67_phone/releases).
2. Install the APK.
3. Allow **Display over other apps**.
4. Tap **Start screen detection** and approve Android's screen-capture prompt.
5. Enable the overlay.

Screen analysis runs locally on the device. Android displays its screen-capture indicator.

## Model support

| Format | Current support |
| --- | --- |
| `.tflite` | Runs when compatible with a supported model engine and tensor layout. |
| `.onnx` | Can be imported and stored; needs a compatible ONNX Runtime integration and model adapter to run. |
| `.pte` | Loads and can be selected through the bundled ExecuTorch Android graph runtime; `.pt` / `.pth` files with the official PTE signature are recognized too. Live overlay use still needs a model-specific task adapter. |
| `.pt`, `.pth` | Can be imported safely. PTE files renamed `.pt` / `.pth` are detected by signature; supported Ultralytics YOLO `.pt` and RTMPose-Tiny `.pth` checkpoints have conversion workflows. Other raw checkpoints need their original architecture and export recipe. |
| `.ort` | Can be imported and stored; needs a compatible ONNX Runtime package. |

Importing a file does not automatically mean it can run. `.pte` programs are validated by ExecuTorch when selected; generic graph selection does not add an overlay task adapter. Raw `.pt` / `.pth` checkpoints are never unpickled or executed inside Android; only files carrying the ExecuTorch PTE signature are loaded as programs. Unsupported or incompatible models remain in the library but are not activated.

**Default human-pose model:** MoveNet MultiPose Lightning (TFLite).

**YOLO models:** Run through the separate YOLO engine and do not replace the human-pose pipeline.

## Model library

Open **Detection model → Module library** to browse available models or manage installed files.

External providers open in your browser. Download a model from its provider, then import it into the app. Provider sign-in and download permissions remain on the provider's website. Use **CONVERT** on a `.pt` / `.pth` file to open the existing GitHub Actions conversion workflow for the supported checkpoint families.

## Build

1. Open the repository's **Actions** tab.
2. Select **Build and Release 67_phone**.
3. Run the workflow or push a change to `main`.

A signed release APK is published when the repository's Android signing secrets are configured. See [GitHub Actions secrets](https://docs.github.com/en/actions/security-for-github-actions/security-guides/using-secrets-in-github-actions).

To install updates over an existing release, keep the same release keystore and signing credentials. Older APKs signed with a different debug key may need to be uninstalled before installing the first signed release.

## Privacy and permissions

- Screen capture is used for live detection.
- The overlay permission displays detection results over other apps.
- Imported models are stored locally in app storage.
- Screen analysis is performed on-device.

## Links

- [Releases](https://github.com/Plutana-eng-hash/67_phone/releases)
- [Build workflow](https://github.com/Plutana-eng-hash/67_phone/actions/workflows)
- [MoveNet documentation](https://www.tensorflow.org/hub/tutorials/movenet)
- [ONNX Runtime Mobile](https://onnxruntime.ai/docs/tutorials/mobile/)
- [ExecuTorch Android](https://docs.pytorch.org/executorch/stable/getting-started.html)
