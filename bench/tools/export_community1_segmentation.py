#!/usr/bin/env python3
"""Exports the segmentation model of pyannote community-1 to ONNX in the layout sherpa-onnx expects
(input x [N, 1, T], output y [N, T, 7], metadata like k2-fsa's segmentation-3.0 export), to test it in the
app's pipeline. Runs in the pyannote venv (see diarize_pyannote.py). Output: .cache/models/segmentation-community-1/model.onnx
"""
import os
import sys
from pathlib import Path

os.environ["PYANNOTE_METRICS_ENABLED"] = "false"
import onnx
import torch
from pyannote.audio import Model

REPO = "pyannote-community/speaker-diarization-community-1"
REVISION = "8a527374977391da736e0daaef26855d949d9685"
out = Path(__file__).resolve().parent.parent / ".cache" / "models" / "segmentation-community-1" / "model.onnx"

model = Model.from_pretrained(REPO, subfolder="segmentation", revision=REVISION)
model.eval()
x = torch.zeros(1, 1, 160000)
torch.onnx.export(model, x, str(out), input_names=["x"], output_names=["y"],
                  dynamic_axes={"x": {0: "N", 2: "T"}, "y": {0: "N", 1: "T"}}, opset_version=17, dynamo=False)
rf = model.receptive_field
meta = {
    "num_speakers": "3", "powerset_max_classes": "2", "num_classes": "7", "sample_rate": "16000",
    "window_size": "160000", "receptive_field_size": str(int(round(rf.duration * 16000))),
    "receptive_field_shift": str(int(round(rf.step * 16000))), "model_type": "pyannote-segmentation-3.0",
    "version": "1", "model_author": "pyannote", "url": f"https://huggingface.co/{REPO}",
    "license": "CC-BY-4.0",
}
m = onnx.load(str(out))
for k, v in meta.items():
    m.metadata_props.add(key=k, value=v)
onnx.save(m, str(out))
print(out, meta, file=sys.stderr)
