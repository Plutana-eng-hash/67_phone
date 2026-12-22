# 67_phone

Native Android screen-based human pose estimation with a transparent, non-touchable skeleton overlay.

## Features
- Android MediaProjection screen capture (explicit user approval required).
- MoveNet MultiPose Lightning, designed to estimate poses for multiple people (up to six).
- 17 body keypoints and skeleton drawing.
- On-device TensorFlow Lite inference; no frames are uploaded.
- Overlay uses FLAG_NOT_TOUCHABLE and FLAG_NOT_FOCUSABLE; its window alpha is 0.8 to comply with Android 12+ touch pass-through limits for one application-overlay window.
- GitHub Actions builds a debug APK and publishes it as an artifact.

## Build
Run Actions, select Build 67_phone APK, and choose Run workflow. Download the 67_phone-debug-apk artifact.

## Use
1. Install the APK.
2. Allow Display over other apps.
3. Tap Start screen detection and approve Android's screen-capture prompt.
4. Use Toggle skeleton overlay in 67_phone to hide/show it, or stop from the persistent notification.

The overlay itself is intentionally not clickable: this lets taps reach the app underneath. Android 12+ limits touch pass-through from application overlays; the single overlay is kept at alpha 0.8 or lower. Device/vendor behavior can still vary.

## Model choice and .pth files
The bundled runtime model is MoveNet MultiPose Lightning in TensorFlow Lite format. A raw PyTorch .pth checkpoint is not a runtime model that Android's TensorFlow Lite interpreter can load. To use a particular .pth, it must be exported with its matching model architecture and preprocessing/postprocessing into a mobile runtime format (for example ExecuTorch .pte or TFLite/ONNX with a compatible Android runtime). A random state-dict .pth cannot be converted correctly without knowing its architecture. The default build remains self-contained with MoveNet; custom-checkpoint conversion is a separate step once the exact checkpoint/model family is selected.

## Notes
- MediaProjection capture is user-initiated and indicated by Android.
- Some protected/DRM or secure app surfaces may appear black by Android design.
- First implementation targets Android API 26+ and uses a debug-signed APK from Actions. A release APK requires a signing key configured as repository secrets.
