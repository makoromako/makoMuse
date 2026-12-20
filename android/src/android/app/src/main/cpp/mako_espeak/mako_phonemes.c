/*
 * makoMuse: text to Piper's phonemes with eSpeak NG (GPL-3.0-or-later).
 *
 * Piper voices are trained on eSpeak NG's IPA, clause by clause, with the clause's
 * punctuation kept as a symbol. This is the same call and the same terminator rules as
 * Piper's espeakbridge.c (OHF-Voice/piper1-gpl), without Python. The caller serialises calls:
 * eSpeak NG keeps one global state.
 */
#include "mako_phonemes.h"

#include <espeak-ng/speak_lib.h>
#include <stdlib.h>
#include <string.h>

#define CLAUSE_INTONATION_FULL_STOP 0x00000000
#define CLAUSE_INTONATION_COMMA 0x00001000
#define CLAUSE_INTONATION_QUESTION 0x00002000
#define CLAUSE_INTONATION_EXCLAMATION 0x00003000
#define CLAUSE_TYPE_CLAUSE 0x00040000
#define CLAUSE_TYPE_SENTENCE 0x00080000

#define CLAUSE_PERIOD (40 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COMMA (20 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_QUESTION (40 | CLAUSE_INTONATION_QUESTION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_EXCLAMATION (45 | CLAUSE_INTONATION_EXCLAMATION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COLON (30 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_SEMICOLON (30 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)

static char *initialized_dir = NULL;

int mako_phonemes_init(const char *data_dir) {
    if (initialized_dir != NULL) {
        if (strcmp(initialized_dir, data_dir) == 0) return 0;
        /* a second initialize frees tables the current voice still points into */
        espeak_Terminate();
        free(initialized_dir);
        initialized_dir = NULL;
    }
    if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, data_dir, 0) < 0) return -1;
    initialized_dir = strdup(data_dir);
    return 0;
}

int mako_phonemes_voice(const char *voice) {
    if (initialized_dir == NULL) return -1;
    return espeak_SetVoiceByName(voice) == EE_OK ? 0 : -1;
}

int mako_phonemes_text(const char *text, mako_clause_fn fn, void *user) {
    if (initialized_dir == NULL || text == NULL) return 0;
    int clauses = 0;
    const void *p = text;
    while (p != NULL) {
        int terminator = 0;
        const char *phonemes = espeak_TextToPhonemesWithTerminator(&p, espeakCHARS_AUTO, espeakPHONEMES_IPA, &terminator);
        terminator &= 0x000FFFFF;
        const char *t = "";
        if (terminator == CLAUSE_PERIOD) t = ".";
        else if (terminator == CLAUSE_QUESTION) t = "?";
        else if (terminator == CLAUSE_EXCLAMATION) t = "!";
        else if (terminator == CLAUSE_COMMA) t = ",";
        else if (terminator == CLAUSE_COLON) t = ":";
        else if (terminator == CLAUSE_SEMICOLON) t = ";";
        clauses++;
        if (fn(user, phonemes ? phonemes : "", t, (terminator & CLAUSE_TYPE_SENTENCE) == CLAUSE_TYPE_SENTENCE)) break;
    }
    return clauses;
}
