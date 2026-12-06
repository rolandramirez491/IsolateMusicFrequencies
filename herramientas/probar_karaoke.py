"""
Prueba el modelo karaoke (UVR MDX-Net KARA 2) sobre la voz separada por Demucs:
voz principal = modelo(voz) * compensación ; segunda voz = voz - principal.
Uso: python probar_karaoke.py <cancion.flac> <modelo.onnx> <carpeta_salida> [n_fft ...]
"""
import os
import sys

import numpy as np
import onnxruntime as ort
import soundfile as sf
import torch
from demucs.apply import apply_model
from demucs.pretrained import get_model

HOP, DIM_F, DIM_T = 1024, 2048, 256


def mdx(x, sess, n_fft, compensa=1.0):
    """x [2, N] → salida principal del modelo [2, N] (inferencia MDX clásica de UVR)."""
    N = x.shape[1]
    chunk = HOP * (DIM_T - 1)
    trim = n_fft // 2
    gen = chunk - 2 * trim
    pad = gen - N % gen
    xp = np.concatenate([np.zeros((2, trim)), x, np.zeros((2, pad)), np.zeros((2, trim))], 1).astype(np.float32)
    ventana = torch.hann_window(n_fft)
    salidas = []
    for i in range(0, N + pad, gen):
        seg = torch.from_numpy(xp[:, i:i + chunk])
        z = torch.stft(seg, n_fft, HOP, window=ventana, center=True, return_complex=True)  # [2, bins, 256]
        z = torch.view_as_real(z).permute(0, 3, 1, 2).reshape(4, -1, DIM_T)[:, :DIM_F]
        o = sess.run(None, {"input": z[None].numpy()})[0][0]
        o = torch.from_numpy(o)
        o = torch.cat([o, torch.zeros(4, n_fft // 2 + 1 - DIM_F, DIM_T)], 1)
        o = torch.view_as_complex(o.reshape(2, 2, -1, DIM_T).permute(0, 2, 3, 1).contiguous())
        w = torch.istft(o, n_fft, HOP, window=ventana, center=True, length=chunk)
        salidas.append(w[:, trim:-trim].numpy())
    return np.concatenate(salidas, 1)[:, :N] * compensa


def main():
    cancion, ruta_modelo, salida = sys.argv[1:4]
    nffts = [int(v) for v in sys.argv[4:]] or [4096, 5120, 6144, 7680]
    os.makedirs(salida, exist_ok=True)
    voz_f = os.path.join(salida, "voz.wav")
    if not os.path.exists(voz_f):
        wav, sr = sf.read(cancion, dtype="float32", always_2d=True)
        w = torch.from_numpy(wav.T.copy())
        ref = w.mean(0)
        m = get_model("htdemucs_6s")
        with torch.no_grad():
            out = apply_model(m, ((w - ref.mean()) / ref.std())[None], shifts=0, overlap=0.25, device="cuda")[0]
        out = out * ref.std() + ref.mean()
        sf.write(voz_f, out[m.sources.index("vocals")].numpy().T, sr)
    voz, sr = sf.read(voz_f, dtype="float32", always_2d=True)
    voz = voz.T[:, : sr * 90]  # 90 s bastan para comparar
    sess = ort.InferenceSession(ruta_modelo, providers=["CPUExecutionProvider"])
    for n_fft in nffts:
        p = mdx(voz, sess, n_fft)
        resto = voz - p
        e = lambda a: 10 * np.log10((a ** 2).mean() + 1e-12)
        corr = (p * voz).sum() / np.sqrt((p ** 2).sum() * (voz ** 2).sum())
        print(f"n_fft {n_fft}: voz {e(voz):6.1f} dB | principal {e(p):6.1f} dB | resto {e(resto):6.1f} dB | correlación {corr:.3f}")
        sf.write(os.path.join(salida, f"principal_{n_fft}.wav"), p.T, sr)
        sf.write(os.path.join(salida, f"segunda_{n_fft}.wav"), resto.T, sr)


if __name__ == "__main__":
    main()
