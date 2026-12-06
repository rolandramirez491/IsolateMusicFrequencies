# Isolate Music Frequencies

App Android que **desarma cualquier canción**: separa cada instrumento y cada rango de frecuencias para que
puedas apagarlos, escucharlos solos o subirlos y bajarlos. Todo ocurre **dentro del teléfono, sin internet**.

## ⬇️ Descargar

**[IsolateMusicFrequencies.apk](https://github.com/rolandramirez491/IsolateMusicFrequencies/releases/latest/download/IsolateMusicFrequencies.apk)** (≈128 MB)

Copia el APK al celular, ábrelo y permite "instalar apps de origen desconocido".
Requiere Android 8.0 o superior y un procesador de 64 bits (arm64, casi todos los celulares actuales).

## Qué hace

- **Instrumentos (6 pistas):** voz, batería, bajo, guitarra, piano/teclados y otros instrumentos.
  Cada uno con interruptor, botón **S** (escuchar solo esa pista), volumen y medidor de nivel.
- **Frecuencias (7 bandas):** sub-graves (20–60 Hz), graves (60–250 Hz), medios-graves (250–500 Hz),
  medios (500 Hz–2 kHz), medios-agudos (2–4 kHz), presencia (4–6 kHz) y brillo (6–20 kHz).
  Cada una se puede apagar, aislar o ecualizar de −24 a +12 dB, con analizador de espectro en vivo.
- **Atajos:** Karaoke (sin voz), Solo voz, Sin batería, Sin bajo ni sub-graves, Solo batería, bajo, guitarra, piano o sub-graves.
- **Comparar con la original** (A/B) en cualquier momento.
- **Guardar en WAV** lo que estás escuchando o las 6 pistas por separado (en `Música/IsolateMusicFrequencies`).
- Abre mp3, flac, m4a, ogg, wav, opus… desde el selector de archivos, la música del teléfono, "Abrir con" o "Compartir".
- Sigue separando con la pantalla apagada y muestra el avance en la notificación.

Una canción de 3:30 tarda unos 5 minutos en separarse en un celular de gama media (8 núcleos).

## Cómo funciona

- **Separación:** [Hybrid Transformer Demucs](https://github.com/facebookresearch/demucs) de Meta, modelo `htdemucs_6s`,
  convertido a ONNX y ejecutado con [ONNX Runtime](https://onnxruntime.ai/) en el celular.
  La STFT/iSTFT se calcula en Kotlin y la canción se procesa en trozos de 7,8 s con 25 % de solape, igual que `demucs.apply_model`.
- **Bandas:** cruces Linkwitz-Riley de 4.º orden en árbol con compensación de fase, así con todo encendido la suma queda plana.
- **Reproducción:** mezcla en tiempo real con AudioTrack (float), cambios con rampa (sin clics) y limitador suave.

## Compilar

1. Generar el modelo (no está en el repositorio por su tamaño) o bajarlo de la
   [Release](https://github.com/rolandramirez491/IsolateMusicFrequencies/releases/latest):
   ```
   pip install demucs onnx onnxruntime soundfile
   python herramientas/exportar_demucs_onnx.py herramientas/modelo
   ```
   y copiar `htdemucs_6s.onnx` a `IsolateMusicFrequencies/app/src/main/assets/`.
2. Abrir `IsolateMusicFrequencies/` en Android Studio y compilar (`gradlew assembleDebug`).
   Para `assembleRelease` hace falta una llave propia en `IsolateMusicFrequencies/firma/firma.properties`
   (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

## Créditos

- Demucs © Meta Platforms, Inc., licencia MIT.
- ONNX Runtime © Microsoft, licencia MIT.
