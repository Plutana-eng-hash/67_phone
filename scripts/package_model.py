#!/usr/bin/env python3
"""Create a portable, integrity-checked 67_phone module ZIP."""
from __future__ import annotations
import argparse, hashlib, json, re, shutil, zipfile
from pathlib import Path

def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()

def inspect_model(model: Path, fmt: str) -> dict:
    info = {"format": fmt, "bytes": model.stat().st_size, "sha256": sha256(model)}
    if fmt == "onnx":
        import onnx
        graph = onnx.load(str(model), load_external_data=False)
        onnx.checker.check_model(graph)
        info["inputs"] = [{"name": x.name, "shape": [d.dim_value or d.dim_param for d in x.type.tensor_type.shape.dim]} for x in graph.graph.input]
        info["outputs"] = [{"name": x.name, "shape": [d.dim_value or d.dim_param for d in x.type.tensor_type.shape.dim]} for x in graph.graph.output]
    elif fmt == "tflite":
        try:
            import tensorflow as tf
            interpreter = tf.lite.Interpreter(model_path=str(model), num_threads=2)
            interpreter.allocate_tensors()
            info["inputs"] = [{"shape": x["shape"].tolist(), "dtype": str(x["dtype"])} for x in interpreter.get_input_details()]
            info["outputs"] = [{"shape": x["shape"].tolist(), "dtype": str(x["dtype"])} for x in interpreter.get_output_details()]
        except Exception as exc:
            raise SystemExit(f"TFLite validation failed: {exc}")
    elif fmt == "safetensors":
        from safetensors import safe_open
        with safe_open(str(model), framework="pt", device="cpu") as f:
            keys = list(f.keys())
            info["tensor_count"] = len(keys)
            info["tensor_names_sample"] = keys[:20]
            info["metadata"] = f.metadata() or {}
    elif fmt == "task":
        if not zipfile.is_zipfile(model):
            raise SystemExit("MediaPipe .task is not a valid ZIP task bundle.")
        with zipfile.ZipFile(model) as z:
            bad = z.testzip()
            if bad:
                raise SystemExit(f"Corrupt task bundle entry: {bad}")
            info["archive_entries"] = len(z.infolist())
    elif fmt == "pte":
        if model.stat().st_size < 16:
            raise SystemExit("ExecuTorch .pte file is too small to be valid.")
        info["validation"] = "non-empty program file; operator/backend compatibility is device-specific"
    elif fmt in {"pt", "pth"}:
        info["validation"] = "checkpoint packaged without unpickling; conversion requires a known architecture/config"
    return info

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--model", required=True, type=Path)
    p.add_argument("--output", required=True, type=Path)
    p.add_argument("--name", required=True)
    p.add_argument("--task", default="object-detection")
    p.add_argument("--format", required=True)
    p.add_argument("--adapter", default="none", choices=["none", "movenet_tflite", "yolo_tflite"])
    p.add_argument("--description", default="")
    p.add_argument("--assets", nargs="*", default=[])
    a = p.parse_args()
    if not a.model.is_file() or a.model.stat().st_size == 0:
        raise SystemExit("Model file is missing or empty.")
    fmt = a.format.lower().lstrip(".")
    if fmt not in {"tflite","onnx","pt","pth","safetensors","pte","task","pb","param","bin"}:
        raise SystemExit(f"Unsupported packaged format: {fmt}")
    if a.adapter.endswith("_tflite") and fmt != "tflite":
        raise SystemExit("A TFLite Android adapter requires a .tflite model.")
    if a.adapter in {"yolo_tflite", "movenet_tflite"}:
        info = inspect_model(a.model, fmt)
        if len(info.get("inputs", [])) != 1 or len(info.get("outputs", [])) != 1:
            raise SystemExit("The selected Android adapter requires exactly one input and one output tensor.")
        inp, out = info["inputs"][0], info["outputs"][0]
        in_shape, out_shape = inp.get("shape", []), out.get("shape", [])
        in_type, out_type = inp.get("dtype"), out.get("dtype")
        if a.adapter == "yolo_tflite":
            if in_type not in {"<class 'numpy.float32'>", "float32"} or len(in_shape) != 4 or in_shape[0] != 1 or in_shape[-1] != 3:
                raise SystemExit(f"YOLO adapter requires float32 NHWC [1,H,W,3] input; got {in_shape} {in_type}")
            if not (160 <= int(in_shape[1]) <= 640 and 160 <= int(in_shape[2]) <= 640):
                raise SystemExit(f"YOLO input dimensions are outside the Android adapter range: {in_shape}")
            if out_type not in {"<class 'numpy.float32'>", "float32"} or len(out_shape) != 3 or out_shape[0] != 1:
                raise SystemExit(f"YOLO adapter requires float32 rank-3 [1,F,N] or [1,N,F] output; got {out_shape} {out_type}")
            feature_dim = min(int(out_shape[1]), int(out_shape[2]))
            candidate_dim = max(int(out_shape[1]), int(out_shape[2]))
            if feature_dim < 5 or candidate_dim < 100:
                raise SystemExit(f"YOLO output does not resemble a supported detection head: {out_shape}")
        else:
            if in_type not in {"<class 'numpy.uint8'>", "uint8"} or in_shape != [1, 256, 256, 3]:
                raise SystemExit(f"MoveNet adapter requires uint8 [1,256,256,3] input; got {in_shape} {in_type}")
            if out_type not in {"<class 'numpy.float32'>", "float32"} or out_shape != [1, 6, 56]:
                raise SystemExit(f"MoveNet MultiPose adapter requires float32 [1,6,56] output; got {out_shape} {out_type}")
    else:
        info = inspect_model(a.model, fmt) if fmt in {"onnx","tflite","safetensors","task","pte","pt","pth"} else {"format":fmt}
    a.output.mkdir(parents=True, exist_ok=True)
    slug = re.sub(r"[^a-z0-9._-]+", "-", a.name.lower()).strip("-")[:64] or "model-module"
    bundle_root = a.output / slug
    if bundle_root.exists():
        shutil.rmtree(bundle_root)
    bundle_root.mkdir(parents=True)
    model_name = a.model.name
    shutil.copy2(a.model, bundle_root / model_name)
    assets = []
    for item in a.assets:
        src = Path(item)
        if not src.is_file():
            raise SystemExit(f"Bundle asset not found: {src}")
        shutil.copy2(src, bundle_root / src.name)
        assets.append({"path":src.name,"bytes":src.stat().st_size,"sha256":sha256(src)})
    manifest = {
        "schema_version": 1,
        "name": a.name,
        "task": a.task,
        "format": fmt,
        "model_file": model_name,
        "model_sha256": info.get("sha256", sha256(bundle_root / model_name)),
        "android_adapter": a.adapter,
        "description": a.description,
        "model_info": info,
        "assets": assets,
        "files": [{"path":model_name,"bytes":(bundle_root/model_name).stat().st_size,"sha256":sha256(bundle_root/model_name)}, *assets]
    }
    (bundle_root / "module.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    (bundle_root / "README.txt").write_text(
        "67_phone module bundle\n\n"
        f"Name: {a.name}\nTask: {a.task}\nFormat: {fmt}\nAndroid adapter: {a.adapter}\n\n"
        "A 'none' adapter means this package is stored with its supporting files but is not yet runnable in the installed app.\n"
        "Review model licensing and provenance before use.\n", encoding="utf-8")
    archive = a.output / f"{slug}.67module.zip"
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for f in sorted(bundle_root.rglob("*")):
            if f.is_file():
                z.write(f, f.relative_to(bundle_root).as_posix())
    print(json.dumps({"bundle":str(archive),"manifest":manifest}, indent=2))
if __name__ == "__main__":
    main()
