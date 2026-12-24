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
| none | Any other validated/packageable format | Stored only; not selectable for live inference |

The app does not infer an adapter from the file extension. The manifest must explicitly declare one, and the model is validated again when the detector loads.

## Formats the library can import/store

- .tflite: LiteRT/TensorFlow Lite flatbuffer. Runtime contract determines whether it is usable.
- .onnx: ONNX graph; validated in the Python packaging workflow. An Android runtime and task-specific adapter are still required.
- .pt, .pth: PyTorch checkpoint; requires the exact model architecture/configuration to export safely.
- .safetensors: safe tensor weights; still requires the model architecture/configuration.
- .task: MediaPipe task archive; requires MediaPipe Tasks and the corresponding task adapter.
- .pte: ExecuTorch program; requires compatible runtime operators/backend and an input/output adapter.
- .param + .bin: paired NCNN model files; import together in one ZIP bundle.
- .pb, TorchScript and other recognized files are retained for conversion/research, not activated automatically.

## Build a module bundle

Open GitHub Actions → Build 67_phone model module. Choose the source format, provide a direct HTTPS URL, and give the module a display name. The workflow downloads with a size limit, performs format-specific checks/conversion, records hashes and tensor metadata, then publishes a .67module.zip artifact.

The Ultralytics YOLO checkpoint route exports to TFLite and marks the bundle with yolo_tflite only after checking its input/output tensor contract. The RTMPose route exports to ONNX and deliberately marks it none until an Android RTMPose/SimCC adapter is implemented. Generic ONNX, MediaPipe, ExecuTorch, SafeTensors, PyTorch and NCNN bundles are preserved with metadata but are not falsely labelled runnable.

## Safety and compatibility

- ZIP extraction rejects path traversal and limits total expanded content to 500 MiB.
- Every model and declared supporting asset can carry SHA-256 integrity metadata.
- PyTorch pickle checkpoints are not unpickled by the Android importer or the generic packager.
- A model's extension does not establish task, input color order, normalization, tensor layout, class map, or output decode. These must be known for a real adapter.
