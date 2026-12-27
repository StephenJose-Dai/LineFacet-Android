/* JNI bridge for Mp3.java: mono 16-bit PCM to MP3 with Shine. */
#include <jni.h>
#include <stdint.h>
#include "shine/shine.h"

JNIEXPORT jlong JNICALL Java_club_daishenghui_linefacet_Mp3_open(JNIEnv *env, jclass type, jint rate, jint bitrate) {
  shine_config_t c;
  (void)env; (void)type;
  if (shine_check_config(rate, bitrate) < 0) return 0;
  shine_set_config_mpeg_defaults(&c.mpeg);
  c.wave.channels = 1; c.wave.samplerate = rate; c.mpeg.mode = SHINE_MONO; c.mpeg.bitrate = bitrate;
  return (jlong)(intptr_t)shine_initialise(&c);
}
JNIEXPORT jint JNICALL Java_club_daishenghui_linefacet_Mp3_samples(JNIEnv *env, jclass type, jlong handle) {
  (void)env; (void)type;
  return shine_samples_per_pass((shine_t)(intptr_t)handle);
}
static jbyteArray result(JNIEnv *env, const unsigned char *data, int n) {
  jbyteArray out;
  if (n < 0) return NULL;
  out = (*env)->NewByteArray(env, n);
  if (out && n) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)data);
  return out;
}
/* pcm must hold exactly samples() values. Returns NULL when the encoder failed. */
JNIEXPORT jbyteArray JNICALL Java_club_daishenghui_linefacet_Mp3_encode(JNIEnv *env, jclass type, jlong handle, jshortArray pcm) {
  shine_t s = (shine_t)(intptr_t)handle;
  int16_t samples[SHINE_MAX_SAMPLES];
  unsigned char *data;
  int n = shine_samples_per_pass(s), written = 0;
  (void)type;
  if ((*env)->GetArrayLength(env, pcm) != n || n > SHINE_MAX_SAMPLES) return NULL;
  (*env)->GetShortArrayRegion(env, pcm, 0, n, samples);
  data = shine_encode_buffer_interleaved(s, samples, &written); /* a separate statement: it sets written */
  return result(env, data, written);
}
JNIEXPORT jbyteArray JNICALL Java_club_daishenghui_linefacet_Mp3_flush(JNIEnv *env, jclass type, jlong handle) {
  int written = 0;
  unsigned char *data = shine_flush((shine_t)(intptr_t)handle, &written);
  (void)type;
  return result(env, data, written);
}
JNIEXPORT void JNICALL Java_club_daishenghui_linefacet_Mp3_close(JNIEnv *env, jclass type, jlong handle) {
  (void)env; (void)type;
  shine_close((shine_t)(intptr_t)handle);
}
