# PHI_AI_V3 Android export

PHI_AI_V3.pt is a YOLO11s detection checkpoint with one class named Enemy, trained at 320px. Android's built-in MoveNet engine expects a different pose/keypoint tensor, so the .pt file cannot be selected as a runnable model.

## Export

1. Add the original checkpoint to this repository at `models/PHI_AI_V3.pt` (about 76 MB).
2. Push to `main` or run **Actions → Export PHI_AI_V3 for Android → Run workflow**.
3. Download the `PHI_AI_V3-android-tflite` artifact from the successful workflow.
4. In 67_phone, open **Module Center → Installed**, import `PHI_AI_V3.tflite`, then tap **USE YOLO TARGET**.
5. Restart screen detection. MoveNet continues to provide skeletons; YOLO detections drive MOVE using a point 22% down from the top of the Enemy box.

The app adapter intentionally accepts the FP32 NHWC TFLite export made by this workflow. Other YOLO exports (INT8, NCHW, different output layouts, or different classes) are not automatically compatible. The raw checkpoint is never loaded or unpickled by the Android app.

## Runtime notes

YOLO inference uses the TFLite XNNPACK CPU path. MoveNet skeleton inference is throttled to about 10 updates/second while YOLO is selected to reduce contention. Actual FPS and accuracy still need to be measured on the phone.

The checkpoint metadata identifies Ultralytics 8.4.48 and AGPL-3.0. Keep the license and attribution obligations in mind when distributing the exported model or an app bundle containing it.
