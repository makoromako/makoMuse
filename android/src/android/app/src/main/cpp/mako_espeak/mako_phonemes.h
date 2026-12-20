/* makoMuse: text to Piper's phonemes with eSpeak NG, as Piper's own espeakbridge.c does. */
#ifndef MAKO_PHONEMES_H
#define MAKO_PHONEMES_H

/* One clause: its IPA phonemes, the punctuation that ended it ("" when none), and whether it
 * ended a sentence. The callback gets each in order; return non-zero from it to stop. */
typedef int (*mako_clause_fn)(void *user, const char *phonemes, const char *terminator, int end_of_sentence);

/* data_dir holds phontab, phondata, en_dict, lang/ ... Returns 0, or -1 when eSpeak fails. */
int mako_phonemes_init(const char *data_dir);
/* An eSpeak voice name such as "en-us". Returns 0, or -1 when there is no such voice. */
int mako_phonemes_voice(const char *voice);
/* UTF-8 text; calls fn once per clause. Returns the number of clauses. */
int mako_phonemes_text(const char *text, mako_clause_fn fn, void *user);

#endif
