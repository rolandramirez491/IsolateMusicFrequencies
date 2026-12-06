"""
Exporta HTDemucs (6 pistas: batería, bajo, otros, voz, guitarra, piano) a ONNX
para usarlo dentro de la app Android "Isolate Music Frequencies".

La STFT / iSTFT se sacan del grafo (ONNX no maneja bien números complejos):
la app las calcula en Kotlin. El grafo recibe:
    mix : [1, 2, L]            audio estéreo del trozo (L = 343980 muestras, 7,8 s a 44,1 kHz)
    mag : [1, 4, 2048, 336]    espectro del trozo (real/imag por canal, "complex as channels")
y devuelve:
    spec: [1, 6, 4, 2048, 336] espectro de cada pista (rama de frecuencia)
    wave: [1, 6, 2, L]         audio de cada pista (rama temporal)
La pista final = wave + iSTFT(spec).

Uso:  python exportar_demucs_onnx.py <carpeta_salida> [cancion_para_verificar]
"""
import math
import os
import sys

import numpy as np
import torch
from einops import rearrange

from demucs.pretrained import get_model


def cargar_modelo():
    bag = get_model("htdemucs_6s")
    model = bag.models[0]
    model.eval()
    return model


class Nucleo(torch.nn.Module):
    """HTDemucs.forward sin _spec/_magnitude/_mask/_ispec."""

    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, mix, mag):
        m = self.m
        x = mag
        B, C, Fq, T = x.shape
        mean = x.mean(dim=(1, 2, 3), keepdim=True)
        std = x.std(dim=(1, 2, 3), keepdim=True)
        x = (x - mean) / (1e-5 + std)

        xt = mix
        L = xt.shape[-1]
        meant = xt.mean(dim=(1, 2), keepdim=True)
        stdt = xt.std(dim=(1, 2), keepdim=True)
        xt = (xt - meant) / (1e-5 + stdt)

        saved, saved_t, lengths, lengths_t = [], [], [], []
        for idx, encode in enumerate(m.encoder):
            lengths.append(x.shape[-1])
            inject = None
            if idx < len(m.tencoder):
                lengths_t.append(xt.shape[-1])
                tenc = m.tencoder[idx]
                xt = tenc(xt)
                if not tenc.empty:
                    saved_t.append(xt)
                else:
                    inject = xt
            x = encode(x, inject)
            if idx == 0 and m.freq_emb is not None:
                frs = torch.arange(x.shape[-2], device=x.device)
                emb = m.freq_emb(frs).t()[None, :, :, None].expand_as(x)
                x = x + m.freq_emb_scale * emb
            saved.append(x)

        if m.crosstransformer:
            if m.bottom_channels:
                b, c, f, t = x.shape
                x = rearrange(x, "b c f t-> b c (f t)")
                x = m.channel_upsampler(x)
                x = rearrange(x, "b c (f t)-> b c f t", f=f)
                xt = m.channel_upsampler_t(xt)
            x, xt = m.crosstransformer(x, xt)
            if m.bottom_channels:
                x = rearrange(x, "b c f t-> b c (f t)")
                x = m.channel_downsampler(x)
                x = rearrange(x, "b c (f t)-> b c f t", f=f)
                xt = m.channel_downsampler_t(xt)

        for idx, decode in enumerate(m.decoder):
            skip = saved.pop(-1)
            x, pre = decode(x, skip, lengths.pop(-1))
            offset = m.depth - len(m.tdecoder)
            if idx >= offset:
                tdec = m.tdecoder[idx - offset]
                length_t = lengths_t.pop(-1)
                if tdec.empty:
                    pre = pre[:, :, 0]
                    xt, _ = tdec(pre, None, length_t)
                else:
                    skip = saved_t.pop(-1)
                    xt, _ = tdec(xt, skip, length_t)

        S = len(m.sources)
        x = x.view(B, S, -1, Fq, T)
        x = x * std[:, None] + mean[:, None]
        xt = xt.view(B, S, -1, L)
        xt = xt * stdt[:, None] + meant[:, None]
        return x, xt


# ---------------------------------------------------------------------------
# STFT / iSTFT "a mano" (igual que se hará en Kotlin) para verificar.
# ---------------------------------------------------------------------------
NFFT, HOP = 4096, 1024
VENTANA = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float64)


def reflejar(x, i):
    """índice con reflejo estilo torch (sin repetir el borde)."""
    L = x.shape[-1]
    i = np.where(i < 0, -i, i)
    i = np.where(i >= L, 2 * (L - 1) - i, i)
    return i


def stft_manual(seg):  # seg [2, L]
    L = seg.shape[-1]
    le = int(math.ceil(L / HOP))
    pad = HOP // 2 * 3
    out = np.zeros((2, 2, NFFT // 2, le), np.float32)  # canal, re/im, f, t
    for t in range(le):
        idx = reflejar(seg, np.arange(t * HOP - pad, t * HOP - pad + NFFT))
        fr = seg[:, idx] * VENTANA
        z = np.fft.rfft(fr, axis=-1)[:, :NFFT // 2] / math.sqrt(NFFT)
        out[:, 0, :, t] = z.real
        out[:, 1, :, t] = z.imag
    return out.reshape(4, NFFT // 2, le)


def istft_manual(spec, L):  # spec [4, 2048, T] -> [2, L]
    T = spec.shape[-1]
    pad = HOP // 2 * 3
    total = T * HOP + 3 * HOP
    y = np.zeros((2, total + NFFT), np.float64)
    for t in range(T):
        z = spec[0::2, :, t] + 1j * spec[1::2, :, t]
        z = np.concatenate([z, np.zeros((2, 1))], axis=-1)
        fr = np.fft.irfft(z, n=NFFT, axis=-1) * math.sqrt(NFFT) * VENTANA
        y[:, t * HOP: t * HOP + NFFT] += fr
    y /= 1.5  # suma de ventana^2 con hann periódica y salto N/4
    return y[:, pad: pad + L].astype(np.float32)


def verificar(model, ruta_onnx, cancion):
    import onnxruntime as ort
    import soundfile as sf

    wav, sr = sf.read(cancion, dtype="float32", always_2d=True)
    assert sr == 44100, sr
    wav = wav.T[:2]
    L = int(model.segment * model.samplerate)
    seg = wav[:, 44100 * 40: 44100 * 40 + L].copy()
    ref = seg.mean(0)
    seg = (seg - ref.mean()) / (ref.std() + 1e-8)

    with torch.no_grad():
        esperado = model(torch.from_numpy(seg)[None])[0].numpy()

    mag = stft_manual(seg)
    sess = ort.InferenceSession(ruta_onnx, providers=["CPUExecutionProvider"])
    spec, wave = sess.run(None, {"mix": seg[None], "mag": mag[None]})
    obtenido = np.stack([wave[0, s] + istft_manual(spec[0, s], L) for s in range(spec.shape[1])])

    for s, nombre in enumerate(model.sources):
        err = np.abs(obtenido[s] - esperado[s]).max()
        energia = np.abs(esperado[s]).max()
        print(f"  {nombre:8s} error max {err:.2e}  (pico {energia:.3f})")


def main():
    salida = sys.argv[1]
    os.makedirs(salida, exist_ok=True)
    model = cargar_modelo()
    L = int(model.segment * model.samplerate)
    le = int(math.ceil(L / model.hop_length))
    print("fuentes:", model.sources, "segmento:", float(model.segment), "L:", L, "frames:", le,
          "nfft:", model.nfft, "hop:", model.hop_length, "cac:", model.cac)
    assert model.nfft == NFFT and model.hop_length == HOP and model.cac

    torch.backends.mha.set_fastpath_enabled(False)  # la ruta rápida de atención no se exporta
    nucleo = Nucleo(model).eval()
    mix = torch.randn(1, 2, L)
    mag = torch.randn(1, 4, NFFT // 2, le)
    ruta = os.path.join(salida, "htdemucs_6s.onnx")
    with torch.no_grad():
        torch.onnx.export(nucleo, (mix, mag), ruta, opset_version=17,
                          input_names=["mix", "mag"], output_names=["spec", "wave"],
                          do_constant_folding=True, dynamo=False)
    print("exportado:", ruta, os.path.getsize(ruta) // (1 << 20), "MB")

    if len(sys.argv) > 2:
        verificar(model, ruta, sys.argv[2])


if __name__ == "__main__":
    main()
