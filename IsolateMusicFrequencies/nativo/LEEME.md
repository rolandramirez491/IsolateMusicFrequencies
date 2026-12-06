# libmqa_jni.so

Puente JNI (`mqa_jni.c`) sobre la librería MQA de https://github.com/audioburro/mqa (licencia MIT, ver
`../LICENCIA_mqa_audioburro.txt`), commit 4b00b65. Compilar (NDK 27, desde la carpeta del repositorio mqa con
`mqa_jni.c` copiado ahí):

    aarch64-linux-android26-clang -O2 -std=c99 -fPIC -shared -Iinclude -Wl,-z,max-page-size=16384 \
        -o libmqa_jni.so src/*.c integration/common/mqa_adapter.c mqa_jni.c -lm

y copiar a `app/src/main/jniLibs/arm64-v8a/`.
