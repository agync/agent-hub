#include <android/log.h>
#include <jni.h>
#include <stdint.h>

#include "tinyasr.h"

#define TAG "TinyAsrJni"

JNIEXPORT jint JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeVersion(JNIEnv *env, jclass clazz) {
  (void)env;
  (void)clazz;
  return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeLoadFile(
    JNIEnv *env,
    jclass clazz,
    jstring asr_path,
    jstring vad_path) {
  (void)clazz;
  if (asr_path == NULL || vad_path == NULL) {
    return 0;
  }

  const char *asr = (*env)->GetStringUTFChars(env, asr_path, NULL);
  if (asr == NULL) {
    return 0;
  }
  const char *vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
  if (vad == NULL) {
    (*env)->ReleaseStringUTFChars(env, asr_path, asr);
    return 0;
  }

  char err[512];
  err[0] = '\0';
  tinyasr_models *models = tinyasr_load_file(asr, vad, err, sizeof err);
  if (models == NULL && err[0] != '\0') {
    err[sizeof err - 1] = '\0';
    __android_log_print(ANDROID_LOG_ERROR, TAG, "tinyasr_load_file failed: %s", err);
  }

  (*env)->ReleaseStringUTFChars(env, vad_path, vad);
  (*env)->ReleaseStringUTFChars(env, asr_path, asr);
  return (jlong)(uintptr_t)models;
}

JNIEXPORT void JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeFree(JNIEnv *env, jclass clazz, jlong handle) {
  (void)env;
  (void)clazz;
  if (handle == 0) {
    return;
  }
  tinyasr_free((tinyasr_models *)(uintptr_t)handle);
}

JNIEXPORT jlong JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jstring lang) {
  (void)clazz;
  if (handle == 0 || lang == NULL) {
    return 0;
  }

  const char *c_lang = (*env)->GetStringUTFChars(env, lang, NULL);
  if (c_lang == NULL) {
    return 0;
  }

  char err[512];
  err[0] = '\0';
  tinyasr_models *models = (tinyasr_models *)(uintptr_t)handle;
  tinyasr_session *session = tinyasr_session_new(models, c_lang, NULL, 0, 0, err, sizeof err);
  if (session == NULL && err[0] != '\0') {
    err[sizeof err - 1] = '\0';
    __android_log_print(ANDROID_LOG_ERROR, TAG, "tinyasr_session_new failed: %s", err);
  }

  (*env)->ReleaseStringUTFChars(env, lang, c_lang);
  return (jlong)(uintptr_t)session;
}

JNIEXPORT jstring JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeSessionPush(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle,
    jfloatArray pcm,
    jint len) {
  (void)clazz;
  if (session_handle == 0 || pcm == NULL || len <= 0) {
    return NULL;
  }

  jsize total = (*env)->GetArrayLength(env, pcm);
  jsize count = len;
  if (count > total) {
    count = total;
  }
  if (count <= 0) {
    return NULL;
  }

  jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
  if (samples == NULL) {
    return NULL;
  }

  tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
  const char *json = tinyasr_session_push(session, samples, (size_t)count);
  (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);

  if (json == NULL || json[0] == '\0') {
    return NULL;
  }
  return (*env)->NewStringUTF(env, json);
}

JNIEXPORT jstring JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeSessionFinish(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle) {
  (void)clazz;
  if (session_handle == 0) {
    return NULL;
  }

  tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
  const char *json = tinyasr_session_finish(session);
  if (json == NULL || json[0] == '\0') {
    return NULL;
  }
  return (*env)->NewStringUTF(env, json);
}

JNIEXPORT void JNICALL
Java_dev_agync_agenthub_voice_TinyAsrJni_nativeSessionFree(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle) {
  (void)env;
  (void)clazz;
  if (session_handle == 0) {
    return;
  }
  tinyasr_session_free((tinyasr_session *)(uintptr_t)session_handle);
}
