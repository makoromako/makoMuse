/*
 * makoMuse: the JNI side of io.github.nanomuse.speech.MakoEspeak (GPL-3.0-or-later).
 *
 * nativePhonemes answers one string: for each clause its phonemes, its terminator and "1" or
 * "0" (end of sentence), separated by U+001F, each clause ended by U+001E. The text comes in as
 * UTF-8 bytes rather than a jstring, since JNI's modified UTF-8 would mangle characters outside
 * the Basic Multilingual Plane (emoji); eSpeak's phonemes are all inside it.
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "mako_phonemes.h"

typedef struct {
    char *buf;
    size_t len;
    size_t cap;
    int failed;
} sbuf;

static void put(sbuf *b, const char *s) {
    size_t n = strlen(s);
    if (b->failed) return;
    if (b->len + n + 1 > b->cap) {
        size_t cap = b->cap ? b->cap : 256;
        while (b->len + n + 1 > cap) cap *= 2;
        char *grown = realloc(b->buf, cap);
        if (grown == NULL) {
            b->failed = 1;
            return;
        }
        b->buf = grown;
        b->cap = cap;
    }
    memcpy(b->buf + b->len, s, n);
    b->len += n;
    b->buf[b->len] = 0;
}

static int on_clause(void *user, const char *phonemes, const char *terminator, int end_of_sentence) {
    sbuf *b = (sbuf *)user;
    put(b, phonemes);
    put(b, "\x1f");
    put(b, terminator);
    put(b, "\x1f");
    put(b, end_of_sentence ? "1" : "0");
    put(b, "\x1e");
    return b->failed;
}

JNIEXPORT jint JNICALL
Java_io_github_nanomuse_speech_MakoEspeak_nativeInit(JNIEnv *env, jclass cls, jstring data_dir) {
    (void)cls;
    const char *dir = (*env)->GetStringUTFChars(env, data_dir, NULL);
    if (dir == NULL) return -1;
    int rc = mako_phonemes_init(dir);
    (*env)->ReleaseStringUTFChars(env, data_dir, dir);
    return rc;
}

JNIEXPORT jint JNICALL
Java_io_github_nanomuse_speech_MakoEspeak_nativeVoice(JNIEnv *env, jclass cls, jstring voice) {
    (void)cls;
    const char *v = (*env)->GetStringUTFChars(env, voice, NULL);
    if (v == NULL) return -1;
    int rc = mako_phonemes_voice(v);
    (*env)->ReleaseStringUTFChars(env, voice, v);
    return rc;
}

JNIEXPORT jstring JNICALL
Java_io_github_nanomuse_speech_MakoEspeak_nativePhonemes(JNIEnv *env, jclass cls, jbyteArray utf8) {
    (void)cls;
    jsize n = (*env)->GetArrayLength(env, utf8);
    char *text = malloc((size_t)n + 1);
    if (text == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, utf8, 0, n, (jbyte *)text);
    text[n] = 0;
    sbuf b = {0};
    put(&b, "");
    mako_phonemes_text(text, on_clause, &b);
    free(text);
    jstring out = b.failed ? NULL : (*env)->NewStringUTF(env, b.buf);
    free(b.buf);
    return out;
}
