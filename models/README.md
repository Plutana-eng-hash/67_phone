# Model checkpoint staging

The Actions workflow downloads the official RTMPose-Tiny AIC-COCO PyTorch checkpoint to this directory at build time:

- File: `checkpoints/rtmpose-tiny-aic-coco.pth`
- Upstream: OpenMMLab MMPose RTMPose Tiny
- SHA-256: `e84eb5b9ee9432259bdd19d6a01156604ba27139ca6373ddb4ee7aa290d528e9`
- Upstream model URL: https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/rtmpose-tiny_simcc-aic-coco_pt-aic-coco_420e-256x192-cfc8f33d_20230126.pth

It is archived as a separate GitHub Actions artifact, not embedded as a non-runnable checkpoint in the APK. This top-down pose network needs a person detector and its MMPose config/architecture before export. The app's ready-to-run multi-person engine remains MoveNet MultiPose Lightning TFLite.
