/*
 * Puente JNI (Isolate Music Frequencies) para la librería MQA de audioburro (MIT):
 * - el adaptador (decodificador del primer desdoble + render ×4 con el filtro del flujo);
 * - el renderizador MQA solo (para MQA-CD cuyo máster es de 44,1/48 kHz: no hay nada plegado y el
 *   reproductor MQA solo sobremuestrea con el filtro que eligió el estudio).
 * Muestras: palabras de 32 bits con la muestra de 24 bits arriba (adaptador); 24 bits (render).
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "mqa/render.h"
#include "../integration/common/mqa_adapter.h"

#define F(n) Java_com_isolatemusic_frequencies_audio_MqaNativo_##n

JNIEXPORT jlong JNICALL F(adaptadorCrear)(JNIEnv *e, jclass c, jint rate, jint render)
{
	struct mqa_adapter *a = calloc(1, sizeof *a);
	(void)e; (void)c;
	if (!a) return 0;
	if (mqa_adapter_init(a, (unsigned)rate, 0) < 0) { free(a); return 0; }
	mqa_adapter_set_passthrough(a, MQA_ADAPTER_HOLD);
	if (render > 1) mqa_adapter_set_render(a, (unsigned)render, 0);
	return (jlong)(intptr_t)a;
}

JNIEXPORT jint JNICALL F(adaptadorEmpujar)(JNIEnv *e, jclass c, jlong h, jintArray buf, jint n)
{
	struct mqa_adapter *a = (struct mqa_adapter *)(intptr_t)h;
	jint *p = (*e)->GetIntArrayElements(e, buf, NULL);
	int r = mqa_adapter_push(a, (const int32_t *)p, (size_t)n);
	(void)c;
	(*e)->ReleaseIntArrayElements(e, buf, p, JNI_ABORT);
	return r;
}

JNIEXPORT jint JNICALL F(adaptadorSacar)(JNIEnv *e, jclass c, jlong h, jintArray buf, jint cap)
{
	struct mqa_adapter *a = (struct mqa_adapter *)(intptr_t)h;
	jint *p = (*e)->GetIntArrayElements(e, buf, NULL);
	size_t n = mqa_adapter_pull(a, (int32_t *)p, (size_t)cap);
	(void)c;
	(*e)->ReleaseIntArrayElements(e, buf, p, 0);
	return (jint)n;
}

JNIEXPORT void JNICALL F(adaptadorDrenar)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	mqa_adapter_drain((struct mqa_adapter *)(intptr_t)h);
}

/* 0 = mirando, 1 = decodificando (hay contenido plegado), 2 = normal (sin nada que desdoblar) */
JNIEXPORT jint JNICALL F(adaptadorEstado)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	return (jint)mqa_adapter_state((const struct mqa_adapter *)(intptr_t)h);
}

JNIEXPORT jint JNICALL F(adaptadorTasa)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	return (jint)mqa_adapter_output_rate((const struct mqa_adapter *)(intptr_t)h);
}

JNIEXPORT void JNICALL F(adaptadorLiberar)(JNIEnv *e, jclass c, jlong h)
{
	struct mqa_adapter *a = (struct mqa_adapter *)(intptr_t)h;
	(void)e; (void)c;
	if (!a) return;
	mqa_adapter_clear(a);
	free(a);
}

/* ---- decodificador de flujo directo (sin adaptador): los cuadros que no trae plegados salen 1:1 ---- */

#include "mqa/stream_decoder.h"

JNIEXPORT jlong JNICALL F(decCrear)(JNIEnv *e, jclass c, jint rate)
{
	struct mqa_stream_decoder *sd = calloc(1, sizeof *sd);
	(void)e; (void)c;
	if (!sd) return 0;
	mqa_stream_decoder_init(sd, (unsigned)rate);
	return (jlong)(intptr_t)sd;
}

/* Da hasta n cuadros (palabras de 32 bits con 24 arriba); devuelve cuántos tomó. */
JNIEXPORT jint JNICALL F(decAlimentar)(JNIEnv *e, jclass c, jlong h, jintArray buf, jint desde, jint n)
{
	struct mqa_stream_decoder *sd = (struct mqa_stream_decoder *)(intptr_t)h;
	jint *p = (*e)->GetIntArrayElements(e, buf, NULL);
	size_t t = mqa_stream_decoder_feed(sd, (const int32_t *)p + 2 * desde, (size_t)n);
	(void)c;
	(*e)->ReleaseIntArrayElements(e, buf, p, JNI_ABORT);
	return (jint)t;
}

JNIEXPORT jint JNICALL F(decCorrer)(JNIEnv *e, jclass c, jlong h, jintArray buf, jint cap)
{
	struct mqa_stream_decoder *sd = (struct mqa_stream_decoder *)(intptr_t)h;
	jint *p = (*e)->GetIntArrayElements(e, buf, NULL);
	size_t n = mqa_stream_decoder_run(sd, (int32_t *)p, (size_t)cap);
	(void)c;
	(*e)->ReleaseIntArrayElements(e, buf, p, 0);
	return (jint)n;
}

JNIEXPORT void JNICALL F(decTerminar)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	mqa_stream_decoder_finish((struct mqa_stream_decoder *)(intptr_t)h);
}

/* cuadros que el decodificador pasó sin desdoblar */
JNIEXPORT jlong JNICALL F(decPasados)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	return (jlong)((struct mqa_stream_decoder *)(intptr_t)h)->dec.passed;
}

JNIEXPORT void JNICALL F(decLiberar)(JNIEnv *e, jclass c, jlong h)
{
	(void)e; (void)c;
	free((void *)(intptr_t)h);
}

/* ---- renderizador solo ---- */

struct render_jni { struct mqa_render r; int32_t *l, *rr, *ol, *orr; size_t cap; };

JNIEXPORT jlong JNICALL F(renderCrear)(JNIEnv *e, jclass c, jint ratio, jint filtro)
{
	struct render_jni *j = calloc(1, sizeof *j);
	(void)e; (void)c;
	if (!j) return 0;
	mqa_render_init(&j->r, (unsigned)ratio);
	if (filtro >= 0) mqa_render_set_stream(&j->r, 1, (unsigned)filtro);
	return (jlong)(intptr_t)j;
}

/* entrada: n cuadros intercalados de 24 bits; salida: n·ratio cuadros intercalados de 24 bits */
JNIEXPORT jint JNICALL F(renderCorrer)(JNIEnv *e, jclass c, jlong h, jintArray ent, jint n, jintArray sal)
{
	struct render_jni *j = (struct render_jni *)(intptr_t)h;
	size_t i, L = j->r.ratio;
	jint *pi, *po;
	(void)c;
	if ((size_t)n > j->cap) {
		free(j->l); free(j->rr); free(j->ol); free(j->orr);
		j->cap = (size_t)n;
		j->l = malloc(n * sizeof *j->l); j->rr = malloc(n * sizeof *j->rr);
		j->ol = malloc(n * L * sizeof *j->ol); j->orr = malloc(n * L * sizeof *j->orr);
		if (!j->l || !j->rr || !j->ol || !j->orr) { j->cap = 0; return -1; }
	}
	pi = (*e)->GetIntArrayElements(e, ent, NULL);
	for (i = 0; i < (size_t)n; i++) { j->l[i] = pi[2 * i]; j->rr[i] = pi[2 * i + 1]; }
	(*e)->ReleaseIntArrayElements(e, ent, pi, JNI_ABORT);
	mqa_render_run(&j->r, j->l, j->rr, (size_t)n, j->ol, j->orr);
	po = (*e)->GetIntArrayElements(e, sal, NULL);
	for (i = 0; i < (size_t)n * L; i++) { po[2 * i] = j->ol[i]; po[2 * i + 1] = j->orr[i]; }
	(*e)->ReleaseIntArrayElements(e, sal, po, 0);
	return (jint)(n * L);
}

JNIEXPORT void JNICALL F(renderLiberar)(JNIEnv *e, jclass c, jlong h)
{
	struct render_jni *j = (struct render_jni *)(intptr_t)h;
	(void)e; (void)c;
	if (!j) return;
	free(j->l); free(j->rr); free(j->ol); free(j->orr);
	free(j);
}
