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
- `.pth` / `.pt` — imported and retained as PyTorch checkpoints; raw state dictionaries cannot run on Android directly. They need the exact Python architecture and an export step.
- `.ort` — imported and retained; requires a compatible ONNX Runtime model package.

If a selected TFLite file is incompatible, the app falls back to its built-in MoveNet model instead of stopping detection. Use **Use built-in fast human model** to reset the selection.

## Researched .pth checkpoint

The build workflow downloads the official OpenMMLab **RTMPose-Tiny AIC-COCO** checkpoint into `models/checkpoints/rtmpose-tiny-aic-coco.pth`, verifies its SHA-256, and publishes it as the separate Actions artifact `67_phone-rtmpose-tiny-pth`.

This is a genuine pretrained human-pose `.pth` checkpoint. It is not the APK's live engine: RTMPose is a top-down pose estimator and requires a person detector to supply person crops, its matching MMPose architecture/config, and export/runtime work. Putting this raw checkpoint into the APK and pretending TensorFlow Lite can load it would not work. MoveNet MultiPose is kept as the default because it already performs multi-person detection and pose estimation in one mobile-oriented model.

## On-device module library

The app includes a searchable **Module library** under Detection model. Discover and Installed tabs separate available downloads from files stored on the phone. Catalog downloads are fetched over HTTPS, limited to 500 MB, and checked against the catalog SHA-256 before they are moved into private app storage. Installed files can be selected (for supported TFLite models) or deleted individually. Imported model files are also listed in Installed.

The initial catalog contains:
- **MoveNet MultiPose Lightning (TFLite):** supported model family for the current Android inference engine; model tensor compatibility is checked again when detection starts.
- **RTMPose-Tiny AIC-COCO (.pth):** official checkpoint retained locally for conversion/research; it is not executable in the current TFLite engine and is clearly marked as such.

The catalog deliberately does not label arbitrary ONNX, ExecuTorch, or PyTorch files as runnable. A matching runtime and model-specific adapter are required.

### External model sources

The Module library now has a source dropdown with Hugging Face, MossyModels, TensorFlow Hub, ONNX Model Zoo, ExecuTorch, OpenMMLab, and the built-in catalog. Hugging Face is integrated in-app for live public-repository search, repository file inspection, and direct file downloads. It displays download/like counts and pipeline tags, lists supported model-file formats, enforces a 500 MB limit, and verifies the Hub's LFS SHA-256 when supplied. Gated repositories are identified and sent to the official site for approval rather than collecting or storing access tokens. MossyModels is a community YOLO/ONNX library. Its developer API requires an API key for catalog access and a Cloudflare Turnstile token for every model download; the app links to the official site rather than bypassing that protection. Files obtained from external sites must be imported and are not automatically marked compatible. The current live detector still activates only a validated TFLite model matching its MoveNet tensor contract.

## Why these formats are different

- **TFLite**: the current Android runtime; smallest integration and a mature mobile inference path.
- **ONNX**: portable graph format; ONNX Runtime Mobile can use CPU/XNNPACK or Android NNAPI, but accelerator speed and operator support depend on the phone/model.
- **ExecuTorch `.pte`**: native PyTorch deployment format with Android CPU, Vulkan and vendor-specific backends; it must be exported/lowered for the selected backend.
- **PyTorch `.pth`**: normally weights/state-dict, not a portable executable graph. It cannot be safely loaded without its exact architecture.

There is no universal loader that can correctly run every arbitrary model file. The app therefore identifies/imports formats and only activates a model when its runtime and output contract are supported.

## Use

1. Install the APK.
2. Allow Display over other apps.
3. Tap Start screen detection and approve Android's screen-capture prompt.
4. Toggle the skeleton overlay in the app or persistent notification.

Screen analysis stays on-device. Android shows its screen-capture indicator. The overlay is non-touchable so taps reach the app underneath. Android 12+ imposes touch pass-through limits on overlays; device/vendor behavior can still vary.

## Build

Open Actions → **Build 67_phone APK** → Run workflow. Download:
- `67_phone-debug-apk` for the installable debug APK.
- `67_phone-rtmpose-tiny-pth` for the researched checkpoint.

Some protected/DRM or secure app surfaces may appear black by Android design. First implementation targets Android API 26+. A release APK needs a signing key configured as repository secrets.

## References

- MoveNet: https://www.tensorflow.org/hub/tutorials/movenet
- RTMPose model collection/config: https://github.com/open-mmlab/mmpose/blob/main/configs/body_2d_keypoint/rtmpose/coco/rtmpose_coco.yml
- ONNX Runtime mobile: https://onnxruntime.ai/docs/tutorials/mobile/
- ExecuTorch Android: https://docs.pytorch.org/executorch/stable/getting-started.html


## Private provider API credentials (Cloudflare Worker)

The repository now includes `model-proxy/`, a Cloudflare Worker that keeps provider API keys out of the APK. The deployment workflow reads the existing GitHub Actions secrets `YUHHHH_HUGG` and `MOSSY_MODELS_API` and installs them as encrypted Worker secrets.

To deploy the proxy, add these additional repository Actions secrets:
- `CLOUDFLARE_API_TOKEN` — Cloudflare API token permitted to deploy Workers and manage Worker secrets.
- `CLOUDFLARE_ACCOUNT_ID` — Cloudflare account ID.

Then run **Actions → Deploy private model API proxy → Run workflow**. The Worker source and endpoint contract are documented in [model-proxy/README.md](model-proxy/README.md).

**Important:** The proxy is a separate backend deployment. It is not automatically reachable just because the APK workflow runs, and the Android app still needs to be pointed at the resulting Worker URL before authenticated provider search/download is active. The provider keys are never embedded in the APK. MossyModels model downloads continue to require a real Turnstile response token (`cf_token`); no bypass is implemented.


## Live model providers

The Android Module Library now routes Hugging Face model search, repository inspection, and model-file downloads through the Cloudflare Worker. The Hugging Face read token stays in the Worker secret store; it is never compiled into the APK. Repositories marked gated can be downloaded only when the account behind the server token has already been granted access and accepted the repository terms.

MossyModels search uses the server-side `MOSSY_MODELS_API` key through the Worker. Model cards open the official MossyModels page for downloads so the site's required Cloudflare Turnstile challenge is completed normally; the app does not bypass or fabricate challenge tokens. MossyModels files are stored-only unless a supported Android runtime is added.

The APK build resolves the Worker URL from Cloudflare using `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`. The deploy token needs Account → Workers Scripts → Edit for the target account. The Worker uses a Cloudflare rate-limit binding (60 weighted requests per minute per client IP; downloads consume more units). This is an abuse-reduction measure, not a substitute for per-user authentication, and Cloudflare documents that this limit is approximate and local to each edge location.

Required GitHub Actions repository secrets:
- `CLOUDFLARE_API_TOKEN`
- `CLOUDFLARE_ACCOUNT_ID`
- `YUHHHH_HUGG` (Hugging Face read token)
- `MOSSY_MODELS_API`

After adding or correcting these secrets, run **Deploy private model API proxy**, then run **Build 67_phone APK**. The debug APK is first-install-only; a signed update APK requires the existing persistent Android signing secrets.
