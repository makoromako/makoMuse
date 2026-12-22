"""Record what GPT-SoVITS's own English front end does, for the app's unit tests.

Runs GPT-SoVITS text_normalize, NLTK's TweetTokenizer and tagger, wordsegment, g2p_en's
network and clean_text on a fixed set of inputs, and writes the results as JSON. The Kotlin
port in io.github.nanomuse.speech.gsv must give the same answers (GsvEnglishTest).

usage: python make_en_fixtures.py GSV_ROOT NLTK_DATA OUT.json
  GSV_ROOT   a GPT-SoVITS checkout's GPT_SoVITS folder (needs nltk, inflect, g2p_en, wordsegment)
"""

import json
import random
import re
import sys

SENTENCES = [
    "Hello there, I'm Johnny.",
    "Wake up. We've got a city to burn.",
    "e.g. I used openai's AI tool to draw a picture.",
    "In this; paper, we propose 1 DSPGAN, a GAN-based universal vocoder.",
    "I read the book yesterday, and I will read it again tomorrow.",
    "Please read the instructions.",
    "They live near the lead mine, where the wind is strong.",
    "Close the door before the wind gets close to the fire.",
    "The record shows I record every session.",
    "I object to that object on the desk.",
    "A tear rolled down as she began to tear the paper.",
    "He plays bass and caught a bass on Sunday.",
    "Wait a minute, that detail is minute.",
    "Use it well; there's no use crying.",
    "She wound the bandage around the wound.",
    "Does he know how many does are in the field?",
    "The present is a present.",
    "It costs $5.50, or maybe 32.3$ at most.",
    "That's £7.14 for two coffees and 1.1£ change.",
    "Meet me at 13:30, not 4:00 or 23:05.",
    "Add 3/4 cup, then 1/2 cup, then 3/2 cups, then 6/1 cups.",
    "He finished 1st, she was 22nd, and they came 103rd.",
    "1. Open the app 2. Pick a voice",
    "The year 1999 was wild, 2005 was quieter, and 2000 was strange.",
    "There were 1,234,567 people and 3000 cars.",
    "It was -19°C outside, about 4°F.",
    "Run 10km, then 1.2s rest, then 20h of sleep, then 1L of water.",
    "The temperature is 3.14 degrees, roughly 50% of normal.",
    "We sold 105 units in 1066 and 1800.",
    "Call 911 if 2 + 2 = 5.",
    "The value is 7 × 8 and 9 ÷ 3.",
    "i.e. the best one, I.E. the only one.",
    "Mr. Smith met Dr. Jones at St. Mary's.",
    "NASA and the U.S.A. launched it.",
    "My iPhone and MacBook are from Apple.",
    "OpenAI, ChatGPT, JSON and conda walk into a bar.",
    "Johnny's car is in Night City.",
    "The cat's toy, the boss's office, the bus's wheel.",
    "It's a well-known, state-of-the-art, twenty-first-century thing.",
    "Don't, won't, can't, shouldn't've.",
    "Hmm... really?! No way!!!",
    "What?? Are you sure...",
    "A",
    "OK",
    "I",
    "Go!",
    "Yes, no , maybe .",
    "Hello , world .",
    "makoMuse speaks offline now.",
    "Samurai, arasaka, militech, and kiroshi optics.",
    "Cyberpunk netrunners jack in through the braindance rig.",
    "The quick brown fox jumps over the lazy dog.",
    "She sells seashells by the seashore.",
    "Supercalifragilisticexpialidocious is a long word.",
    "Antidisestablishmentarianism and floccinaucinihilipilification.",
    "Zyxquorb and flimbleton are not words.",
    "Résumé, café, naïve and coöperate.",
    "\"Quoted,\" she said, 'single quoted' too.",
    "Wait—what? That's it… done.",
    "Is it 10:00 or 10:30?",
    "We need 2 or 3 more, maybe 4.",
    "The 1990s and the 80s.",
    "Version 2.5 and version 10.",
    "Agent 47 and room 101.",
    "That's 100% wrong.",
    "Up 0.5 and down .5 percent.",
    "I've been there 3 times, you've been 0 times.",
    "Fourteen-year-old Ana met forty-two people.",
    "He said: let's go; now.",
    "Thanks!",
    "Read.",
    "Lead the way.",
    "The lead pipe.",
    "I live here.",
    "Live music tonight.",
    "Present your ticket.",
    "A complex problem.",
    "The housing complex.",
    "Bow to the queen, then tie a bow.",
    "Desert the desert.",
    "Refuse the refuse.",
    "Produce the produce.",
    "The dove dove into the bushes.",
    "Polish the Polish furniture.",
    "Separate the separate pieces.",
    "Invalid input for the invalid.",
    "Content with the content.",
    "Contract the contract.",
    "Moped on the moped.",
    "Entrance to the entrance.",
    "I'm Johnny Silverhand, rockerboy.",
    "V, you there? Get up, choom.",
    "AI ARE OS HUD IOS AE.",
    "xyz abc qwerty",
    "LOL OMG BRB",
    "McDonald and MacArthur.",
    "co-op re-enter e-mail x-ray",
    "rock'n'roll and ma'am",
    "1st 2nd 3rd 4th 11th 12th 13th 21st 101st",
    "3 4 5",
]

PREDICT_EXTRA = [
    "makomuse",
    "chatgpt",
    "nanomuse",
    "arasaka",
    "militech",
    "kiroshi",
    "netrunner",
    "braindance",
    "choom",
    "flimbleton",
    "zyxquorb",
    "silverhand",
    "rockerboy",
    "samurai",
    "johnny's",
    "o'neil",
    "x-ray",
    "e-mail",
    "wifi",
    "bluetooth",
    "youtube",
    "tiktok",
    "instagram",
    "kubernetes",
    "postgres",
    "javascript",
    "typescript",
    "kotlin",
    "gradle",
    "onnx",
    "ollama",
    "anthropic",
    "deepseek",
    "qwen",
    "mistral",
    "llama",
    "gemini",
]

SEGMENT_EXTRA = [
    "thirtyfour",
    "twentyone",
    "openai",
    "makomuse",
    "wakeupsamurai",
    "nightcity",
    "wellknown",
    "stateoftheart",
    "chatgpt",
    "silverhand",
    "rockerboy",
    "netrunner",
    "braindance",
    "iphone",
    "macbook",
    "youtube",
    "flimbleton",
    "zyxquorb",
    "aword",
    "thequickbrownfox",
    "abc",
    "ai",
    "os",
]


def main():
    root, nltk_data, out = sys.argv[1:4]
    sys.path.insert(0, root)
    import nltk

    nltk.data.path.insert(0, nltk_data)
    import wordsegment
    from nltk import pos_tag
    from nltk.tokenize import TweetTokenizer
    from text import english, symbols2
    from text.cleaner import clean_text

    tok = TweetTokenizer().tokenize
    g = english._g2p
    fixtures = {
        "symbols": list(symbols2.symbols),
        "normalize": [],
        "tokens": [],
        "tags": [],
        "segment": [],
        "predict": [],
        "phones": [],
        "sentence": [],
    }
    for s in SENTENCES:
        norm = english.text_normalize(s)
        fixtures["normalize"].append([s, norm])
        words = tok(norm)
        fixtures["tokens"].append([norm, words])
        fixtures["tags"].append([words, [t for _, t in pos_tag(words)]])
        phones, _, _ = clean_text(s, "en", "v2")
        fixtures["phones"].append([s, phones])
        text = re.sub(r" {2,}", " ", s)
        ph, _, _ = clean_text(text, "en", "v2")
        if len(ph) < 6:
            ph, _, _ = clean_text("." + text, "en", "v2")
        fixtures["sentence"].append([s, ph])

    rng = random.Random(7)
    words = sorted(w for w in g.cmu if w.isalpha() and 4 <= len(w) <= 12)
    sample = rng.sample(words, 150)
    mutated = []
    for w in rng.sample(words, 250):
        i = rng.randrange(len(w))
        mutated.append(w[:i] + rng.choice("abcdefghijklmnopqrstuvwxyz") + w[i + 1 :])
    for w in PREDICT_EXTRA + sample + mutated:
        fixtures["predict"].append([w, g.predict(w)])
    seg_in = (
        SEGMENT_EXTRA
        + [a + b for a, b in zip(rng.sample(words, 60), rng.sample(words, 60), strict=True)]
        + mutated[:60]
    )
    for w in seg_in:
        fixtures["segment"].append([w, wordsegment.segment(w)])

    with open(out, "w", encoding="utf-8") as f:
        json.dump(fixtures, f, ensure_ascii=False, indent=0)
        f.write("\n")
    print({k: len(v) for k, v in fixtures.items()})


if __name__ == "__main__":
    main()
