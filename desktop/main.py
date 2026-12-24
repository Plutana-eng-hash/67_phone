from __future__ import annotations
import ctypes,json,os,queue,shutil,threading,time,zipfile,sys
from pathlib import Path
import tkinter as tk
from tkinter import filedialog,messagebox,ttk
import mss,numpy as np
from PIL import Image
import onnxruntime as ort

ROOT=Path(sys.executable).resolve().parent if getattr(sys,"frozen",False) else Path(__file__).resolve().parent.parent
MODELS=ROOT/"models"/"installed"; MODULES=ROOT/"modules"
MODELS.mkdir(parents=True,exist_ok=True); MODULES.mkdir(parents=True,exist_ok=True)

def import_bundle(path):
    target=MODULES/path.stem; target.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(path) as z:
        for item in z.infolist():
            p=Path(item.filename)
            if p.is_absolute() or ".." in p.parts or item.file_size>500*1024*1024:
                raise ValueError("Unsafe or oversized module entry")
        z.extractall(target)
    manifest=json.loads((target/"module.json").read_text(encoding="utf-8"))
    rel=Path(manifest.get("model_file",manifest.get("model",{}).get("path","")))
    if rel.is_absolute() or ".." in rel.parts: raise ValueError("Invalid module model path")
    model=(target/rel).resolve()
    if target.resolve() not in model.parents or not model.is_file(): raise ValueError("Model missing from module package")
    import hashlib
    expected=manifest.get("model_sha256")
    if expected:
        digest=hashlib.sha256(model.read_bytes()).hexdigest()
        if digest.lower()!=str(expected).lower(): raise ValueError("Module model SHA-256 does not match its manifest")
    return model

class Detector:
    def __init__(self,path):
        available=ort.get_available_providers()
        providers=(["DmlExecutionProvider"] if "DmlExecutionProvider" in available else [])+(["CPUExecutionProvider"] if "CPUExecutionProvider" in available else [])
        if not providers: raise RuntimeError("No ONNX execution provider found")
        opts=ort.SessionOptions(); opts.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        opts.execution_mode=ort.ExecutionMode.ORT_SEQUENTIAL; opts.enable_mem_pattern=("DmlExecutionProvider" not in available); opts.intra_op_num_threads=max(1,min(4,os.cpu_count() or 2)); opts.inter_op_num_threads=1
        self.session=ort.InferenceSession(str(path),sess_options=opts,providers=providers)
        self.input=self.session.get_inputs()[0]; shape=self.input.shape
        if len(shape)!=4 or shape[1] not in (3,"3"): raise ValueError(f"Expected NCHW ONNX model, got {shape}")
        self.h=int(shape[2]) if isinstance(shape[2],int) else 320; self.w=int(shape[3]) if isinstance(shape[3],int) else 320
        self.output=self.session.get_outputs()[0].name; self.provider=self.session.get_providers()[0]
        sample=np.zeros((1,3,self.h,self.w),np.float32)
        for _ in range(2): self.session.run([self.output],{self.input.name:sample})
    def detect(self,frame):
        sh,sw=frame.shape[:2]; scale=min(self.w/sw,self.h/sh); rw=max(1,int(sw*scale)); rh=max(1,int(sh*scale))
        resized=np.asarray(Image.fromarray(frame).resize((rw,rh),Image.Resampling.BILINEAR))
        canvas=np.zeros((self.h,self.w,3),np.uint8); ox=(self.w-rw)//2; oy=(self.h-rh)//2; canvas[oy:oy+rh,ox:ox+rw]=resized
        tensor=np.ascontiguousarray(canvas.transpose(2,0,1)[None],dtype=np.float32)/255.0
        raw=self.session.run([self.output],{self.input.name:tensor})[0]; data=np.asarray(raw)
        if data.ndim!=3: raise ValueError(f"Expected rank-3 YOLO output, got {data.shape}")
        data=data[0]
        if data.shape[0]<=256 and data.shape[1]>data.shape[0]: data=data.T
        if data.shape[1]<5: raise ValueError(f"Unrecognized YOLO output {raw.shape}")
        scores2=data[:,4:]; scores=scores2.max(axis=1); classes=scores2.argmax(axis=1); ids=np.flatnonzero(scores>=.30)
        rows=data[ids]; order=np.argsort(scores[ids])[::-1]; kept=[]
        for oi in order:
            cx,cy,bw,bh=map(float,rows[oi,:4])
            if max(abs(cx),abs(cy),abs(bw),abs(bh))>2: cx/=self.w; bw/=self.w; cy/=self.h; bh/=self.h
            b=[max(0,min(1,(cx-bw/2)*self.w-ox)/rw),max(0,min(1,(cy-bh/2)*self.h-oy)/rh),max(0,min(1,(cx+bw/2)*self.w-ox)/rw),max(0,min(1,(cy+bh/2)*self.h-oy)/rh)]
            if b[2]-b[0]<.008 or b[3]-b[1]<.008: continue
            duplicate=False
            for old in kept:
                ix=max(0,min(b[2],old[0][2])-max(b[0],old[0][0])); iy=max(0,min(b[3],old[0][3])-max(b[1],old[0][1])); inter=ix*iy
                aa=(b[2]-b[0])*(b[3]-b[1]); ab=(old[0][2]-old[0][0])*(old[0][3]-old[0][1])
                if inter/max(1e-8,aa+ab-inter)>.45: duplicate=True; break
            if not duplicate: kept.append((b,float(scores[ids[oi]]),int(classes[ids[oi]])))
            if len(kept)>=12: break
        return kept

class App:
    def __init__(self,root):
        self.root=root; root.title("67_phone Desktop"); root.geometry("540x300"); root.configure(bg="#101014"); root.resizable(False,False)
        self.model=tk.StringVar(); self.status=tk.StringVar(value="Choose an ONNX detector model.")
        self.running=False; self.stop_event=threading.Event(); self.results=queue.Queue(maxsize=1); self.held=False; self.detector=None
        self.overlay=tk.Toplevel(root); self.overlay.overrideredirect(True); self.overlay.attributes("-topmost",True); self.overlay.attributes("-transparentcolor","#010203"); self.overlay.configure(bg="#010203")
        self.canvas=tk.Canvas(self.overlay,bg="#010203",highlightthickness=0); self.canvas.pack(fill="both",expand=True)
        self.overlay.geometry(f"{root.winfo_screenwidth()}x{root.winfo_screenheight()}+0+0"); self.overlay.withdraw()
        self.overlay.update_idletasks(); hwnd=self.overlay.winfo_id(); hwnd=ctypes.windll.user32.GetParent(hwnd) or hwnd; style=ctypes.windll.user32.GetWindowLongW(hwnd,-20)
        ctypes.windll.user32.SetWindowLongW(hwnd,-20,style|0x00080000|0x00000020|0x00000080)
        tk.Label(root,text="67_phone",bg="#101014",fg="white",font=("Segoe UI",20,"bold")).pack(anchor="w",padx=22,pady=(18,2))
        tk.Label(root,text="DESKTOP DETECTION",bg="#101014",fg="#b770ff",font=("Segoe UI",9,"bold")).pack(anchor="w",padx=24)
        row=tk.Frame(root,bg="#101014"); row.pack(fill="x",padx=22,pady=18)
        self.combo=ttk.Combobox(row,textvariable=self.model,state="readonly",width=43); self.combo.pack(side="left",fill="x",expand=True)
        tk.Button(row,text="IMPORT",command=self.import_model,bg="#29242f",fg="white",relief="flat",padx=12).pack(side="left",padx=(8,0))
        row2=tk.Frame(root,bg="#101014"); row2.pack(fill="x",padx=22)
        tk.Button(row2,text="START DETECTION",command=self.start,bg="#7136a8",fg="white",relief="flat",padx=18,pady=10).pack(side="left")
        tk.Button(row2,text="STOP",command=self.stop,bg="#29242f",fg="white",relief="flat",padx=18,pady=10).pack(side="left",padx=8)
        tk.Label(root,textvariable=self.status,bg="#101014",fg="#d5d0dc",wraplength=490,justify="left").pack(anchor="w",padx=24,pady=18)
        self.refresh()
        try:
            from pynput import mouse
            self.listener=mouse.Listener(on_click=self.mouse_click); self.listener.start()
        except Exception: self.listener=None
        root.after(30,self.poll); root.protocol("WM_DELETE_WINDOW",self.close)
    def refresh(self):
        files=[str(p) for p in sorted(MODELS.glob("*.onnx"))]
        for mf in MODULES.glob("*/module.json"):
            try:
                data=json.loads(mf.read_text(encoding="utf-8")); rel=Path(data.get("model_file",data.get("model",{}).get("path",""))); p=(mf.parent/rel).resolve()
                if mf.parent.resolve() in p.parents and p.is_file() and p.suffix.lower()==".onnx": files.append(str(p))
            except Exception: pass
        self.combo["values"]=files
        if files: self.model.set(files[0])
    def import_model(self):
        f=filedialog.askopenfilename(filetypes=[("ONNX model or 67 module","*.onnx *.67module.zip"),("All files","*.*")])
        if not f:return
        p=Path(f)
        try:
            if p.name.lower().endswith(".67module.zip"): model=import_bundle(p)
            else:
                model=MODELS/p.name
                if p.resolve()!=model.resolve(): shutil.copy2(p,model)
            self.refresh(); self.model.set(str(model)); self.status.set("Imported "+model.name)
        except Exception as e: messagebox.showerror("Import failed",str(e))
    def mouse_click(self,x,y,button,pressed):
        try:
            from pynput.mouse import Button
            if button==Button.right:self.held=bool(pressed)
        except Exception:pass
    def start(self):
        if self.running:return
        p=self.model.get()
        if not p or not Path(p).is_file(): messagebox.showwarning("Model required","Import a compatible ONNX model first."); return
        try:self.detector=Detector(p)
        except Exception as e:messagebox.showerror("Model error",str(e));return
        self.running=True;self.stop_event.clear();self.overlay.deiconify();self.status.set("Running with "+self.detector.provider+". RMB shows a guide; no input is injected.")
        threading.Thread(target=self.capture,daemon=True).start()
    def stop(self):
        self.running=False;self.stop_event.set();self.overlay.withdraw();self.status.set("Detection stopped.")
    def capture(self):
        prev=time.perf_counter();fps=0.0
        with mss.mss() as s:
            mon=s.monitors[1]
            while not self.stop_event.is_set():
                shot=np.asarray(s.grab(mon),dtype=np.uint8); frame=shot[:,:,:3][:,:,::-1]
                try: det=self.detector.detect(frame)
                except Exception as e:
                    try:
                        if self.results.full():self.results.get_nowait()
                        self.results.put_nowait(("error",str(e)))
                    except queue.Empty:pass
                    self.stop_event.set();break
                now=time.perf_counter(); inst=1/max(1e-6,now-prev);prev=now;fps=inst if fps<=0 else fps*.8+inst*.2
                item=("frame",det,mon["width"],mon["height"],self.held,fps)
                try:
                    if self.results.full():self.results.get_nowait()
                    self.results.put_nowait(item)
                except queue.Empty:pass
    def poll(self):
        try:
            item=self.results.get_nowait()
            if item[0]=="error":self.stop();messagebox.showerror("Detection stopped",item[1])
            elif self.running:
                _,detections,w,h,held,fps=item;self.canvas.delete("all");self.canvas.config(width=w,height=h)
                for b,score,_ in detections:
                    x1,y1,x2,y2=b;x1*=w;x2*=w;y1*=h;y2*=h
                    self.canvas.create_rectangle(x1,y1,x2,y2,outline="#b770ff",width=2)
                    self.canvas.create_text(x1+5,max(12,y1-8),anchor="sw",fill="white",text=f"TARGET {score:.2f}")
                    tx=(x1+x2)/2;ty=y1+(y2-y1)*.22;self.canvas.create_oval(tx-4,ty-4,tx+4,ty+4,outline="white",width=2)
                if held and detections:
                    b=detections[0][0];tx=(b[0]+b[2])*.5*w;ty=(b[1]+(b[3]-b[1])*.22)*h
                    self.canvas.create_line(w/2,h/2,tx,ty,fill="white",dash=(4,5))
                self.canvas.create_text(12,12,anchor="nw",fill="white",text=f"67_phone | {fps:.1f} FPS | {'RMB HELD' if held else 'READY'}")
        except queue.Empty:pass
        self.root.after(16,self.poll)
    def close(self):
        self.stop()
        if self.listener:self.listener.stop()
        self.root.destroy()

if __name__=="__main__":
    root=tk.Tk();App(root);root.mainloop()
