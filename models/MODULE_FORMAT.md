# 67_phone model module format

A portable module is a ZIP file with a root-level module.json, one model file, and optional supporting files (labels, configuration, preprocessing metadata, or paired weights).

## Manifest

    {
      "schema_version": 1,
      "name": "Example YOLO detector",
      "task": "object-detection",
      "format": "tflite",
      "model_file": "model.tflite",
      "model_sha256": "<sha256>",
      "android_adapter": "yolo_tflite",
      "description": "Validated float32 YOLO export",
      "assets": [],
      "files": []
    }

## Android adapters currently registered

| Adapter | Contract | Status |
|---|---|---|
| movenet_tflite | TFLite uint8 input [1,256,256,3], float32 output [1,6,56] | Available |
| yolo_tflite | TFLite float32 NHWC image input and one float32 rank-3 detection output; current engine applies YOLO box decode + NMS | Available |
| yolo_onnx | ONNX Runtime image input + supported YOLO rank-3 detection output; validated on load | Available |
| onnx_generic | Direct ONNX Runtime session; exposes every graph input/output and a typed tensor run API; task adapter required for app overlay | Available API; no generic task decoder |
| ort_generic | Direct ONNX Runtime ORT-format session; typed tensor run API; task adapter required for app overlay | Available API; no generic task decoder |
| executorch_generic / executorch_pte | ExecuTorch Android loads exported `.pte` programs; `forward(EValue...)` and single-input float32 helper are available; task adapter required for overlay | Available graph runtime; no generic task decoder |
| none | Any other validated/packageable format | Stored only; not selectable for live inference |

The app does not infer a task from the file extension. The manifest declares an adapter and the model is validated again when loaded. `OnnxModelRuntime` provides direct ONNX/ORT session creation, full tensor-contract inspection, caller-supplied multi-input tensors, named output selection, model metadata, XNNPACK when available, and CPU fallback. It intentionally does not guess preprocessing or output decoding for arbitrary graphs. `yolo_onnx` connects supported YOLO exports to the live detection overlay; `onnx_generic` and `ort_generic` expose graph execution for task-specific adapters.

## Formats the library can import/store

- .tflite: LiteRT/TensorFlow Lite flatbuffer. Runtime contract determines whether it is usable.
- .onnx: loaded directly by ONNX Runtime. Common YOLO image-detection exports connect to the live detector. Other graphs can be inspected and executed through the generic tensor API when the caller supplies correctly prepared tensors; app-specific tasks still require preprocessing/output adapters.
- .ort: ONNX Runtime optimized format, loaded directly by ONNX Runtime with the ORT model-format flag; same task-adapter requirement.
- .pt, .pth: Usually PyTorch checkpoint or TorchScript; raw checkpoints require the exact model architecture/configuration and are never unpickled by the Android app. If the file has the ExecuTorch `ET##` signature, it is treated as a PTE program regardless of the filename extension.
- .safetensors: safe tensor weights; still requires the model architecture/configuration.
- .task: MediaPipe task archive; requires MediaPipe Tasks and the corresponding task adapter.
- .pte: ExecuTorch program; loads through the bundled ExecuTorch Android 1.5.1 runtime. The app also recognizes an ExecuTorch program renamed to `.pt` or `.pth` by checking the official `ET` + two-digit signature at byte offset 4; this avoids trying to execute ordinary PyTorch pickle checkpoints. The export backend/operators must match the packaged runtime; model-specific preprocessing and output decoding are still required for live overlay tasks.
- .param + .bin: paired NCNN model files; import together in one ZIP bundle.
- .pb, TorchScript and other recognized files are retained for conversion/research, not activated automatically.

## Build a module bundle

Open GitHub Actions → Build 67_phone model module. Choose the source format, provide a direct HTTPS URL, and give the module a display name. The workflow downloads with a size limit, performs format-specific checks/conversion, records hashes and tensor metadata, then publishes a .67module.zip artifact.

The Ultralytics YOLO checkpoint route exports to TFLite and marks the bundle with yolo_tflite only after checking its input/output tensor contract. The RTMPose route exports to ONNX and deliberately marks it none until an Android RTMPose/SimCC adapter is implemented. Generic ONNX and ORT bundles can declare `onnx_generic` / `ort_generic` for graph inspection and direct tensor execution. MediaPipe, ExecuTorch, SafeTensors, PyTorch and NCNN bundles are preserved with metadata but are not falsely labelled as live-overlay compatible until their runtime and task adapters are integrated. ExecuTorch `.pte` graphs can be loaded and selected independently, but selecting a graph does not replace the MoveNet or YOLO detector.

## Safety and compatibility

- ZIP extraction rejects path traversal and limits total expanded content to 500 MiB.
- Every model and declared supporting asset can carry SHA-256 integrity metadata.
- PyTorch pickle checkpoints are not unpickled by the Android importer or the generic packager.
- A model's extension does not establish task, input color order, normalization, tensor layout, class map, or output decode. These must be known for a real adapter.
