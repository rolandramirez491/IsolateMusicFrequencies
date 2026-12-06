"""
Prototipo de "segunda voz": voz Demucs → karaoke (principal / fondo) → huella de voz por tramos
(WeSpeaker ResNet34) → 2 grupos (cantante 1 / cantante 2).
Uso: python probar_dos_voces.py <cancion.flac> <carpeta_trabajo> [archivo.lrc]
"""
import os
import re
import sys

import numpy as np
import onnxruntime as ort
import soundfile as sf
import torch
import torchaudio
from demucs.apply import apply_model
from demucs.pretrained import get_model

sys.path.insert(0, os.path.dirname(__file__))
from probar_karaoke import mdx  # noqa: E402

MOD = "C:/isolate_build/modelos/"
VENT, SALTO = 1.5, 0.75  # s


def voz_demucs(cancion, carpeta):
    f = os.path.join(carpeta, "voz.wav")
    if not os.path.exists(f):
        wav, sr = sf.read(cancion, dtype="float32", always_2d=True)
        w = torch.from_numpy(wav.T.copy())
        ref = w.mean(0)
        m = get_model("htdemucs_6s")
        with torch.no_grad():
            out = apply_model(m, ((w - ref.mean()) / ref.std())[None], shifts=0, overlap=0.25, device="cuda")[0]
        out = out * ref.std() + ref.mean()
        sf.write(f, out[m.sources.index("vocals")].numpy().T, sr)
    v, sr = sf.read(f, dtype="float32", always_2d=True)
    return v.T, sr


def fbank(x16):
    w = torch.from_numpy(x16)[None] * 32768
    f = torchaudio.compliance.kaldi.fbank(w, num_mel_bins=80, frame_length=25, frame_shift=10, dither=0.0,
                                          sample_frequency=16000, window_type="hamming", use_energy=False)
    return (f - f.mean(0, keepdim=True)).numpy()


def huellas(mono16, sess):
    """Una huella por ventana activa: (inicio_s, huella normalizada)."""
    n, s = int(VENT * 16000), int(SALTO * 16000)
    rms = np.sqrt(np.convolve(mono16 ** 2, np.ones(1600) / 1600, mode="same"))
    umbral = max(10 ** (-50 / 20), np.percentile(rms, 95) * 10 ** (-30 / 20))
    res = []
    for i in range(0, len(mono16) - n, s):
        if (rms[i:i + n] > umbral).mean() < 0.5:
            continue
        e = sess.run(None, {"feats": fbank(mono16[i:i + n])[None]})[0][0]
        res.append((i / 16000, e / np.linalg.norm(e)))
    return res


def dos_grupos(E, iters=30):
    """k-means esférico con k=2; arranca con los dos puntos más distintos."""
    sim = E @ E.T
    a, b = np.unravel_index(np.argmin(sim), sim.shape)
    C = np.stack([E[a], E[b]])
    for _ in range(iters):
        lab = np.argmax(E @ C.T, 1)
        for k in range(2):
            if (lab == k).any():
                c = E[lab == k].mean(0)
                C[k] = c / np.linalg.norm(c)
    return lab, C


def main():
    cancion, carpeta = sys.argv[1], sys.argv[2]
    os.makedirs(carpeta, exist_ok=True)
    voz, sr = voz_demucs(cancion, carpeta)
    kara = ort.InferenceSession(MOD + "UVR_MDXNET_KARA_2.onnx", providers=["CPUExecutionProvider"])
    fondo = mdx(voz, kara, 5120, 1.065)
    principal = voz - fondo
    e = lambda a: 10 * np.log10((a ** 2).mean() + 1e-12)
    print(f"voz {e(voz):.1f} dB | principal {e(principal):.1f} dB | fondo {e(fondo):.1f} dB")
    sf.write(os.path.join(carpeta, "principal.wav"), principal.T, sr)
    sf.write(os.path.join(carpeta, "fondo.wav"), fondo.T, sr)

    p16 = torchaudio.functional.resample(torch.from_numpy(principal.mean(0)), sr, 16000).numpy()
    spk = ort.InferenceSession(MOD + "wespeaker_resnet34.onnx", providers=["CPUExecutionProvider"])
    H = huellas(p16, spk)
    t = np.array([h[0] for h in H]); E = np.stack([h[1] for h in H])
    lab, C = dos_grupos(E)
    print(f"ventanas activas {len(H)} | similitud entre grupos {float(C[0] @ C[1]):.3f} | "
          f"tamaños {np.bincount(lab, minlength=2)} | cohesión {[float((E[lab == k] @ C[k]).mean()) for k in range(2)]}")
    # Línea de tiempo comprimida
    linea = ""
    for k in range(len(t)):
        linea += "AB"[lab[k]]
    print("grupos por ventana (0,75 s):")
    for i in range(0, len(linea), 80):
        print(f"  {t[i]:6.1f}s {linea[i:i + 80]}")
    if len(sys.argv) > 3:
        print("letra (.lrc) con el grupo más votado en cada línea:")
        lineas = []
        for l in open(sys.argv[3], encoding="utf-8"):
            m = re.match(r"\[(\d+):(\d+\.\d+)\](.*)", l.strip())
            if m:
                lineas.append((int(m[1]) * 60 + float(m[2]), m[3]))
        for j, (t0, txt) in enumerate(lineas):
            t1 = lineas[j + 1][0] if j + 1 < len(lineas) else t0 + 4
            sel = lab[(t >= t0 - 0.3) & (t + VENT <= t1 + 0.3)]
            if txt and len(sel):
                print(f"  {t0:6.1f}s {'AB'[int(np.bincount(sel, minlength=2).argmax())]} ({len(sel):2d}) {txt}")


if __name__ == "__main__":
    main()
