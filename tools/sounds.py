"""Synthesise the bundled alarm sounds (run with imgpy; writes WAVs to argv[1]; then ffmpeg -i X.wav -c:a libvorbis -q:a 4 res/raw/X.ogg)."""
import sys, wave, numpy as np
SR = 44100
rng = np.random.default_rng(7)
def save(name, x, db=None):   # db: target loudness (RMS, dBFS), so the stages step up evenly; else peak-normalised
    x = x / np.abs(x).max() * 0.89
    if db is not None:
        x = x * 10 ** (db / 20) / np.sqrt((x ** 2).mean())
        x = np.where(np.abs(x) > .7, np.sign(x) * (.7 + .25 * np.tanh((np.abs(x) - .7) / .25)), x)   # soft limit under .95
    with wave.open(f"{sys.argv[1]}/{name}.wav", "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes((x * 32767).astype("<i2").tobytes())
def hz(m): return 440 * 2 ** ((m - 69) / 12)
def add(buf, t, y):   # wraps round, so the loop has no seam
    i = int(t * SR); idx = (i + np.arange(len(y))) % len(buf); np.add.at(buf, idx, y)
def pluck(m, d, v, bright):
    t = np.arange(int(d * SR)) / SR; f = hz(m)
    y = sum(a * np.sin(2 * np.pi * f * r * t) * np.exp(-t * k) for r, a, k in
            [(1, 1, 1.6), (2, .35 * bright, 2.6), (3, .15 * bright, 4), (5.4, .10 * bright, 9)])
    return v * y * np.minimum(1, t / .008) * np.minimum(1, (d - t) / .05)
def pad(m, d, v):
    t = np.arange(int(d * SR)) / SR; f = hz(m)
    y = np.sin(2*np.pi*f*t) + .6*np.sin(2*np.pi*f*1.003*t) + .25*np.sin(4*np.pi*f*t)
    return v * y * np.sin(np.pi * t / d) ** 1.2
CH = [[50, 57, 62, 66, 69], [47, 54, 62, 66, 71], [43, 55, 59, 62, 69], [45, 57, 61, 64, 71]]
# gentle: slow pad with sparse kalimba-like notes, D major
b = np.zeros(32 * SR)
for c in range(4):
    for m in CH[c][:4]: add(b, c * 8 - 1 if c else 31, pad(m + 12 if m < 50 else m, 10, .10))
    for k, t in enumerate([0, 1.5, 3, 4.5, 5.5]): add(b, c * 8 + t, pluck(CH[c][[2, 4, 3, 4, 2][k]] + 12, 4, .32, .5))
save("gentle", b)
# clear: same harmony, steady arpeggio at twice gentle's pace; soft mallet tone, so it sits between gentle and bright
b = np.zeros(16 * SR)
for c in range(4):
    for m in CH[c][:3]: add(b, c * 4 - .5 if c else 15.5, pad(m + 12 if m < 50 else m, 5, .06))
    for k in range(16):
        add(b, c * 4 + k * .25, pluck(CH[c][[1, 2, 3, 4, 3, 2, 4, 3][k % 8]] + 12, 2, .38 if k % 4 == 0 else .26, .9))
save("clear", b, -13.5)
# loud: insistent two-tone alarm with harmonics, gaps so it can't fade into the background
b = np.zeros(4 * SR)
for k, t in enumerate([0, .18, .36, .54, 1, 1.18, 1.36, 1.54, 2, 2.18, 2.36, 2.54, 3, 3.12, 3.24, 3.36, 3.48, 3.6]):
    d = .13; tt = np.arange(int(d * SR)) / SR; f = 988 if k % 2 == 0 else 1319
    y = sum(np.sin(2 * np.pi * f * n * tt) / n for n in (1, 3, 5, 7))
    add(b, t, y * np.minimum(1, np.minimum(tt, d - tt) / .004))
save("loud", b)
# bright: the same key, driving: faster, bouncing bass, eighth-note chords and a ringing tune on top. Wakes without hurting.
BT = 60 / 132; N = 32
b = np.zeros(int(N * BT * SR))
PR = [(50, [62, 66, 69]), (57, [61, 64, 69]), (59, [62, 66, 71]), (55, [62, 67, 71])] * 2
TUNE = [78, 81, 86, 0, 85, 81, 78, 81, 76, 81, 85, 0, 83, 81, 76, 73, 78, 83, 86, 0, 85, 83, 78, 83, 79, 83, 86, 0, 88, 86, 83, 79]
for c, (root, ch) in enumerate(PR):
    for q in range(4):
        add(b, (c * 4 + q) * BT, pluck(root + (12 if q % 2 else 0), .7, .6, 2))
        for h in (0, .5):
            for m in ch: add(b, (c * 4 + q + h + .25) * BT, pluck(m + 12, .35, .22 if h else .17, 2))
    for k in range(8):
        m = TUNE[(c * 8 + k) % 32]
        if m: add(b, (c * 4 + k / 2) * BT, pluck(m, 1, .6 if k % 2 == 0 else .5, 2.6) + np.pad(pluck(m + 12, .5, .18, 2), (0, SR // 2)))
save("bright", b, -11.8)
