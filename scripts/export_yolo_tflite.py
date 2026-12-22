from pathlib import Path
import shutil
import numpy as np
import tensorflow as tf
from ultralytics import YOLO

SOURCE = Path("models/PHI_AI_V3.pt")
OUTPUT = Path("dist/PHI_AI_V3.tflite")

if not SOURCE.is_file():
    raise SystemExit("Missing models/PHI_AI_V3.pt. Upload your checkpoint to that exact repository path first.")

model = YOLO(str(SOURCE))
if model.task != "detect":
    raise SystemExit(f"Expected an object-detection checkpoint, got task={model.task!r}.")
names = model.names
if not isinstance(names, dict) or len(names) != 1 or str(names.get(0, names.get("0", ""))).lower() != "enemy":
    raise SystemExit(f"Expected exactly one class named Enemy; found {names!r}.")

# Keep the original 320px training resolution and FP32 NHWC export for the Android adapter.
exported = model.export(format="tflite", imgsz=320, int8=False, half=False, nms=False)
export_path = Path(str(exported))
candidates = [export_path] if export_path.is_file() else []
candidates += [p for p in Path("models").rglob("*.tflite") if p not in candidates]
candidates = [p for p in candidates if "int8" not in p.name.lower() and "float16" not in p.name.lower() and "fp16" not in p.name.lower()]
if not candidates:
    raise SystemExit("Ultralytics export completed but no FP32 .tflite file was found.")
candidate = max(candidates, key=lambda p: p.stat().st_mtime)
interpreter = tf.lite.Interpreter(model_path=str(candidate), num_threads=2)
interpreter.allocate_tensors()
input_detail = interpreter.get_input_details()[0]
output_detail = interpreter.get_output_details()[0]
if input_detail['dtype'] != np.float32:
    raise SystemExit(f"Expected float32 input, got {input_detail['dtype']}.")
if tuple(input_detail['shape']) != (1, 320, 320, 3):
    raise SystemExit(f"Expected NHWC input [1,320,320,3], got {input_detail['shape']}.")
shape = tuple(int(v) for v in output_detail['shape'])
if len(shape) != 3 or shape[0] != 1 or min(shape[1:]) < 5:
    raise SystemExit(f"Unsupported detection output shape: {shape}.")
if output_detail['dtype'] != np.float32:
    raise SystemExit(f"Expected float32 output, got {output_detail['dtype']}.")
OUTPUT.parent.mkdir(parents=True, exist_ok=True)
shutil.copy2(candidate, OUTPUT)
print(f"Exported and validated {OUTPUT} ({OUTPUT.stat().st_size} bytes)")
print(f"Input: {tuple(input_detail['shape'])} {input_detail['dtype']}; output: {shape} {output_detail['dtype']}")
