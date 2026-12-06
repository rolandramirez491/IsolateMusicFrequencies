"""Genera datos de referencia (torch/torchaudio) para las pruebas JVM de la app."""
import sys
import numpy as np
import torch
import torchaudio

out = sys.argv[1]
rng = np.random.default_rng(7)
# 1) fbank Kaldi (como WeSpeaker)
x = (rng.standard_normal(24000) * 0.1).astype(np.float32)
x += 0.3 * np.sin(2 * np.pi * 220 * np.arange(24000) / 16000).astype(np.float32)
f = torchaudio.compliance.kaldi.fbank(torch.from_numpy(x)[None] * 32768, num_mel_bins=80, frame_length=25,
                                      frame_shift=10, dither=0.0, sample_frequency=16000, window_type="hamming",
                                      use_energy=False)
f = f - f.mean(0, keepdim=True)
x.tofile(out + "/fbank_x.f32"); f.numpy().astype(np.float32).tofile(out + "/fbank_y.f32")
print("fbank", f.shape)
# 2) STFT MDX (n_fft 5120, salto 1024, 256 cuadros, primeros 2048 bins)
CH = 1024 * 255
t = np.arange(CH) / 44100
seg = np.stack([np.sin(2 * np.pi * 440 * t) + 0.5 * np.sin(2 * np.pi * 3000 * t + 1),
                np.sin(2 * np.pi * 97 * t) * 0.7 + 0.2 * rng.standard_normal(CH) * 0]).astype(np.float32)
z = torch.stft(torch.from_numpy(seg), 5120, 1024, window=torch.hann_window(5120), center=True, return_complex=True)
z = torch.view_as_real(z).permute(0, 3, 1, 2).reshape(4, -1, 256)[:, :2048]
seg.tofile(out + "/mdx_x.f32"); z.numpy().astype(np.float32).tofile(out + "/mdx_spec.f32")
print("mdx", z.shape)
