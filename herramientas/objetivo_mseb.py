"""
Calcula el espectro promedio (LTAS) en tercios de octava de canciones bien masterizadas.
Sirve de objetivo para la IA del MSEB: la app compara cada canción contra este promedio.
Uso: python objetivo_mseb.py <carpeta_o_archivos...>
Imprime los arreglos listos para pegar en Kotlin (media y desviación por banda).
"""
import glob
import os
import sys

import numpy as np
import soundfile as sf

CENTROS = [20 * 2 ** (i / 3) for i in range(31)]  # 20 Hz … ~20 kHz


def ltas(ruta):
    x, sr = sf.read(ruta, dtype="float32", always_2d=True)
    if sr != 44100:
        return None
    m = x.mean(1)
    n = 4096
    marcos = len(m) // n
    if marcos < 50:
        return None
    v = np.hanning(n)
    p = np.zeros(n // 2 + 1)
    usados = 0
    for i in range(marcos):
        f = m[i * n:(i + 1) * n]
        if np.sqrt((f ** 2).mean()) < 1e-3:  # silencios fuera
            continue
        p += np.abs(np.fft.rfft(f * v)) ** 2
        usados += 1
    p /= max(usados, 1)
    frec = np.arange(n // 2 + 1) * sr / n
    bandas = []
    for c in CENTROS:
        a, b = c / 2 ** (1 / 6), c * 2 ** (1 / 6)
        sel = (frec >= a) & (frec < b)
        if not sel.any():
            sel = np.abs(frec - c) == np.abs(frec - c).min()
        bandas.append(10 * np.log10(p[sel].mean() * (b - a) + 1e-20))
    bandas = np.array(bandas)
    ref = bandas[(np.array(CENTROS) >= 200) & (np.array(CENTROS) <= 5000)].mean()
    return bandas - ref


def main():
    rutas = []
    for a in sys.argv[1:]:
        rutas += sorted(glob.glob(os.path.join(a, "*.flac"))) if os.path.isdir(a) else [a]
    curvas = []
    for r in rutas:
        c = ltas(r)
        if c is not None:
            curvas.append(c)
            print(f"{os.path.basename(r)[:50]:50s} graves(40Hz) {c[6]:6.1f}  agudos(10k) {c[27]:6.1f}")
    C = np.stack(curvas)
    media, desv = C.mean(0), C.std(0)
    print(f"\n{len(curvas)} canciones")
    print("val OBJETIVO = floatArrayOf(" + ", ".join(f"{v:.1f}f" for v in media) + ")")
    print("val DESVIACION = floatArrayOf(" + ", ".join(f"{v:.1f}f" for v in desv) + ")")


if __name__ == "__main__":
    main()
