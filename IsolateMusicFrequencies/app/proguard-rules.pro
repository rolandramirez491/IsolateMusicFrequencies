# ONNX Runtime usa JNI y reflexión.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Decodificador MQA nativo (JNI): no renombrar
-keep class com.isolatemusic.frequencies.audio.MqaNativo { *; }

