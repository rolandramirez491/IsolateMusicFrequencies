"""
Compara las pistas que separó el celular con las de Demucs original (PyTorch) sobre el mismo audio.
Uso: python comparar_con_demucs.py <carpeta_de_la_cancion_bajada_del_celular>
"""
import json
import math
import sys

import numpy as np
import torch
from demucs.apply import apply_model
from demucs.pretrained import get_model

d = sys.argv[1]
meta = json.load(open(d + "/meta.json", encoding="utf-8"))
esc = meta["escala"]


def leer(nombre):
    x = np.fromfile(f"{d}/{nombre}.pcm", dtype="<i2").reshape(-1, 2).T.astype(np.float32)
    return x / 32767.0 / esc


orig = leer("original")
print("titulo:", meta["titulo"], "| cuadros:", orig.shape[1], "| escala:", esc)
wav = torch.from_numpy(orig)
ref = wav.mean(0)
media, desv = ref.mean(), ref.std() + 1e-8
modelo = get_model("htdemucs_6s")
dev = "cuda" if torch.cuda.is_available() else "cpu"
with torch.no_grad():
    out = apply_model(modelo, ((wav - media) / desv)[None], shifts=0, split=True, overlap=0.25,
                      device=dev, progress=False)[0] * desv + media
out = out.cpu().numpy()

nombres = {"drums": "bateria", "bass": "bajo", "other": "otros", "vocals": "voz", "guitar": "guitarra", "piano": "piano"}
for i, fuente in enumerate(modelo.sources):
    cel = leer(nombres[fuente])
    pc = out[i]
    err = cel - pc
    snr = 10 * math.log10((pc ** 2).sum() / max((err ** 2).sum(), 1e-20))
    print(f"  {nombres[fuente]:9s} nivel {10 * math.log10((pc ** 2).mean() + 1e-20):6.1f} dB | "
          f"diferencia celular vs PC: SNR {snr:5.1f} dB, error máx {np.abs(err).max():.4f}")
suma = sum(leer(n) for n in nombres.values())
e = suma - orig
print(f"  suma de pistas vs original: SNR {10 * math.log10((orig ** 2).sum() / (e ** 2).sum()):.1f} dB")
