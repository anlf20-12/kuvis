"""다누 놀이 효과음·배경 음악 합성 (전부 새로 만든 소리 — 녹음/남의 음원 없음)"""
import os, subprocess, sys
import numpy as np
from scipy.signal import lfilter, butter
from scipy.io import wavfile

SR = 22050
OUT = sys.argv[1]
rng = np.random.default_rng(7)
os.makedirs(f"{OUT}/sfx", exist_ok=True)
os.makedirs(f"{OUT}/bgm", exist_ok=True)


def t_(d): return np.arange(int(SR * d)) / SR


def glide(points, d):
    """points: [(시간비율, 주파수)...] → 매 샘플 주파수"""
    t = np.linspace(0, 1, int(SR * d))
    xs, ys = zip(*points)
    return np.interp(t, xs, ys)


def osc(freq, kind="saw"):
    ph = np.cumsum(freq) / SR
    if kind == "sine": return np.sin(2 * np.pi * ph)
    if kind == "tri": return 2 * np.abs(2 * (ph % 1) - 1) - 1
    if kind == "square": return np.sign(np.sin(2 * np.pi * ph)) * 0.6
    # 부드러운 톱니 (고음 줄인)
    s = 2 * (ph % 1) - 1
    return lfilter(*butter(1, 5000 / (SR / 2)), s)


def env(n, a=0.01, r=0.08, sus=1.0):
    e = np.ones(n) * sus
    na, nr = max(1, int(a * SR)), max(1, int(r * SR))
    e[:na] = np.linspace(0, 1, na) * sus
    if nr < n: e[-nr:] *= np.linspace(1, 0, nr)
    return e


def bp(x, f, q=5):
    lo, hi = f / (1 + 1 / q), f * (1 + 1 / q)
    hi = min(hi, SR / 2 * 0.95)
    b, a = butter(2, [lo / (SR / 2), hi / (SR / 2)], btype="band")
    return lfilter(b, a, x)


def lp(x, f):
    return lfilter(*butter(2, min(f, SR / 2 * 0.95) / (SR / 2)), x)


def hp(x, f):
    return lfilter(*butter(2, f / (SR / 2), btype="high"), x)


VOW = {"a": (800, 1200, 2500), "o": (500, 900, 2400), "u": (350, 700, 2300),
       "e": (500, 1800, 2500), "i": (300, 2200, 2900)}


def voice(freq, vowels, d, breath=0.05, vib=(0, 0)):
    """톱니 소리에 모음 울림(포먼트) 입히기. vowels: 처음→끝 모음 목록"""
    n = int(SR * d)
    f = freq if np.ndim(freq) else np.full(n, freq)
    f = f[:n]
    if vib[1]: f = f * (1 + vib[1] * np.sin(2 * np.pi * vib[0] * t_(d)[:n]))
    src = osc(f, "saw") + breath * rng.standard_normal(n)
    out = np.zeros(n)
    seg = n // len(vowels)
    for i, v in enumerate(vowels):
        w = np.zeros(n)
        c = int((i + 0.5) * seg)
        w = np.exp(-0.5 * ((np.arange(n) - c) / (seg * 0.6)) ** 2)
        y = sum(bp(src, fr, 6) * g for fr, g in zip(VOW[v], (1, 0.6, 0.25)))
        out += y * w
    return out / (np.max(np.abs(out)) + 1e-9)


def cat(*parts, gap=0.04):
    z = np.zeros(int(SR * gap))
    out = []
    for p in parts:
        out += [p, z]
    return np.concatenate(out[:-1])


def norm(x, peak=0.85):
    x = x - np.mean(x)
    return x / (np.max(np.abs(x)) + 1e-9) * peak


def save(name, x):
    x = x - np.mean(x)
    x = x / (np.sqrt(np.mean(x ** 2)) + 1e-9) * 0.24
    x = np.tanh(x * 1.4) / 1.4  # 큰 소리는 부드럽게 눌러 줌
    fade = min(len(x), int(0.01 * SR))
    x[-fade:] *= np.linspace(1, 0, fade)
    wavfile.write(f"{OUT}/sfx/{name}.wav", SR, (x * 32767).astype(np.int16))


def sine(f, d, a=0.005, r=None):
    n = int(SR * d)
    fr = f if np.ndim(f) else np.full(n, f)
    return osc(fr[:n], "sine") * env(n, a, r if r is not None else d * 0.8)


def bell(f, d=0.8, amp=1.0):
    n = int(SR * d); t = t_(d)
    x = sum(g * np.sin(2 * np.pi * f * m * t) * np.exp(-t * k) for m, g, k in ((1, 1, 4), (2.76, 0.45, 7), (5.4, 0.22, 11), (8.9, 0.1, 16)))
    return x * env(n, 0.002, 0.05) * amp


# ───────── 효과음 ─────────

def bark():
    one = lambda: voice(glide([(0, 330), (0.3, 360), (1, 200)], 0.16), ["a", "o"], 0.16, 0.25) * env(int(0.16 * SR), 0.005, 0.07)
    return cat(one(), one(), gap=0.09)


def quack():
    one = lambda: (voice(glide([(0, 520), (1, 380)], 0.17), ["e", "a"], 0.17, 0.15) + 0.3 * bp(rng.standard_normal(int(0.17 * SR)), 1500, 3)) * env(int(0.17 * SR), 0.005, 0.06)
    return cat(one(), one(), gap=0.07)


def squeak(n=3, lo=1800, hi=2700):
    return cat(*[sine(glide([(0, lo), (0.6, hi), (1, hi * 0.9)], 0.07), 0.07) for _ in range(n)], gap=0.05)


def chime(notes=(1047, 1319, 1568, 2093)):
    out = np.zeros(int(SR * 1.2))
    for i, f in enumerate(notes):
        b = bell(f, 0.9)
        s = int(i * 0.09 * SR)
        out[s:s + len(b)] += b[:len(out) - s]
    return out


def gull():
    one = lambda: voice(glide([(0, 900), (0.4, 1500), (1, 1100)], 0.3), ["i", "a"], 0.3, 0.1, vib=(25, 0.04)) * env(int(0.3 * SR), 0.01, 0.12)
    return cat(one(), one() * 0.8, gap=0.06)


def whale():
    d = 1.3
    f = glide([(0, 220), (0.4, 420), (1, 260)], d)
    x = voice(f, ["u", "o", "u"], d, 0.02, vib=(5, 0.02)) * env(int(d * SR), 0.15, 0.4)
    return lp(x, 1500)


def bubbles(n=5):
    parts = []
    for i in range(n):
        f0 = rng.uniform(350, 650)
        parts.append(sine(glide([(0, f0), (1, f0 * 2.2)], 0.07), 0.07, 0.003, 0.03))
    return cat(*parts, gap=0.045)


def clicks(n=5):
    parts = [hp(rng.standard_normal(int(0.015 * SR)), 2500) * env(int(0.015 * SR), 0.001, 0.012) for _ in range(n)]
    return cat(*parts, gap=0.07)


def moo():
    d = 0.95
    f = glide([(0, 150), (0.2, 175), (1, 120)], d)
    x = voice(f, ["u", "o", "o", "u"], d, 0.06) * env(int(d * SR), 0.12, 0.25)
    return lp(x, 2200)


def oink():
    one = lambda: (voice(glide([(0, 280), (1, 220)], 0.14), ["o", "i"], 0.14, 0.5) * env(int(0.14 * SR), 0.01, 0.05))
    return cat(one(), one(), gap=0.06)


def baa():
    d = 0.65
    return voice(glide([(0, 520), (1, 460)], d), ["e", "a", "a"], d, 0.1, vib=(8, 0.06)) * env(int(d * SR), 0.03, 0.2)


def cluck():
    s = lambda d, f: voice(glide([(0, f), (1, f * 0.8)], d), ["a"], d, 0.2) * env(int(d * SR), 0.004, d * 0.5)
    return cat(s(0.06, 700), s(0.06, 700), s(0.06, 720), s(0.22, 900), gap=0.05)


def peep(n=3):
    return cat(*[sine(glide([(0, 3200), (0.5, 3800), (1, 3300)], 0.09), 0.09) for _ in range(n)], gap=0.08)


def trumpet():
    d = 0.7
    f = glide([(0, 380), (0.15, 640), (0.7, 600), (1, 420)], d)
    x = osc(f * (1 + 0.03 * np.sin(2 * np.pi * 6 * t_(d)[:len(f)])), "saw")
    x = bp(x, 900, 1.2) + 0.5 * bp(x, 1800, 2)
    return x * env(len(x), 0.04, 0.25)


def roar(base=150, d=0.7):
    f = glide([(0, base), (0.3, base * 1.2), (1, base * 0.7)], d)
    x = voice(f, ["a", "a", "o"], d, 0.9) * env(int(d * SR), 0.06, 0.3)
    grr = 1 + 0.4 * np.sin(2 * np.pi * 28 * t_(d)[:len(x)])
    return lp(x * grr, 2500)


def monkey():
    s = lambda v, f0, f1: voice(glide([(0, f0), (1, f1)], 0.16), [v], 0.16, 0.1) * env(int(0.16 * SR), 0.01, 0.06)
    return cat(s("u", 420, 560), s("u", 450, 600), s("a", 650, 520), s("a", 700, 540), gap=0.05)


def neigh():
    d = 0.8
    f = glide([(0, 600), (0.25, 950), (1, 450)], d)
    return voice(f, ["i", "e", "a"], d, 0.1, vib=(14, 0.08)) * env(int(d * SR), 0.02, 0.3)


def ribbit():
    one = lambda: voice(np.full(int(0.13 * SR), 260), ["i", "u"], 0.13, 0.2) * (0.6 + 0.4 * np.sign(np.sin(2 * np.pi * 45 * t_(0.13)))) * env(int(0.13 * SR), 0.005, 0.05)
    return cat(one(), one(), gap=0.08)


def tweet():
    return cat(*[sine(glide([(0, rng.uniform(2800, 3400)), (1, rng.uniform(4000, 4800))], 0.06), 0.06) for _ in range(4)], gap=0.04)


def meow():
    d = 0.55
    return voice(glide([(0, 520), (0.4, 760), (1, 480)], d), ["i", "e", "a", "o", "u"], d, 0.05) * env(int(d * SR), 0.03, 0.18)


def hoot():
    h = lambda d, f: lp(voice(np.full(int(d * SR), f), ["u"], d, 0.15), 900) * env(int(d * SR), 0.05, d * 0.5)
    return cat(h(0.22, 380), h(0.35, 340), gap=0.12)


def chitter():
    return cat(*[sine(glide([(0, 2500), (1, 3100)], 0.03), 0.03, 0.002, 0.015) for _ in range(9)], gap=0.025)


def grunt():
    d = 0.45
    return lp(voice(glide([(0, 95), (1, 75)], d), ["o", "u"], d, 0.5) * env(int(d * SR), 0.02, 0.2), 1200)


def boing():
    d = 0.45
    f = 300 + 500 * (1 - np.exp(-t_(d) * 10)) + 80 * np.sin(2 * np.pi * 14 * t_(d)) * np.exp(-t_(d) * 5)
    return sine(f, d, 0.003, 0.3)


def slide():
    d = 0.55
    return sine(glide([(0, 420), (1, 1150)], d) * (1 + 0.01 * np.sin(2 * np.pi * 6 * t_(d))), d, 0.03, 0.15)


def boop():
    d = 0.32
    return sine(glide([(0, 420), (0.3, 520), (1, 380)], d), d, 0.02, 0.2) + 0.3 * sine(glide([(0, 840), (1, 760)], d), d, 0.02, 0.2)


def sniff():
    s = lambda: bp(rng.standard_normal(int(0.07 * SR)), 2800, 2) * env(int(0.07 * SR), 0.01, 0.04)
    return cat(s(), s(), s(), squeak(1, 2200, 2800), gap=0.05)


def snap():
    return cat(clicks(2), squeak(1, 1600, 2000), clicks(2), gap=0.03)


def dino_roar(base=230, d=0.6):
    return roar(base, d) * 0.9 + 0.2 * sine(glide([(0, base * 2), (1, base * 1.4)], d), d, 0.05, 0.2)


def stomp():
    one = lambda: sine(glide([(0, 90), (1, 45)], 0.22), 0.22, 0.002, 0.18) + 0.2 * lp(rng.standard_normal(int(0.22 * SR)), 400) * env(int(0.22 * SR), 0.001, 0.15)
    return cat(one(), one(), gap=0.12)


def crack():
    cr = np.concatenate([hp(rng.standard_normal(int(0.01 * SR)), 2000) * env(int(0.01 * SR), 0.001, 0.008) * rng.uniform(0.4, 1) for _ in range(7)])
    return cat(cr, peep(2), gap=0.08)


def honk():  # 목 긴 공룡: 낮고 긴 '부우'
    d = 0.8
    return lp(voice(glide([(0, 140), (0.5, 190), (1, 130)], d), ["o", "u"], d, 0.05), 1400) * env(int(d * SR), 0.1, 0.3)


def screech():  # 익룡: 높은 '끼야'
    d = 0.45
    return voice(glide([(0, 1100), (0.4, 1600), (1, 1000)], d), ["i", "a"], d, 0.15) * env(int(d * SR), 0.01, 0.15)


SFX = {
    "bark": bark, "quack": quack, "squeak": squeak, "chime": chime, "gull": gull, "whale": whale,
    "bubbles": bubbles, "clicks": clicks, "moo": moo, "oink": oink, "baa": baa, "cluck": cluck,
    "peep": peep, "trumpet": trumpet, "roar": lambda: roar(150, 0.7), "roar_small": lambda: roar(210, 0.5),
    "monkey": monkey, "neigh": neigh, "ribbit": ribbit, "tweet": tweet, "meow": meow, "hoot": hoot,
    "chitter": chitter, "grunt": grunt, "boing": boing, "slide": slide, "boop": boop, "sniff": sniff,
    "snap": snap, "dino_roar": dino_roar, "dino_small": lambda: dino_roar(330, 0.4), "stomp": stomp,
    "crack": crack, "honk": honk, "screech": screech,
    "sparkle": lambda: chime((1568, 2093, 2637, 3136)),
}
for k, fn in SFX.items():
    save(k, fn())
print("sfx", len(SFX))

# ───────── 배경 음악 ─────────

NOTE = {n: i for i, n in enumerate(["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"])}


def hz(n):  # "E5"
    return 440 * 2 ** ((NOTE[n[:-1]] + 12 * (int(n[-1]) + 1) - 69) / 12)


def pluck(f, d, bright=0.5):
    n = int(SR * d); p = max(2, int(SR / f))
    buf = rng.uniform(-1, 1, p)
    out = np.zeros(n)
    for i in range(n):
        out[i] = buf[i % p]
        nxt = buf[(i + 1) % p]
        buf[i % p] = (buf[i % p] * bright + nxt * (1 - bright)) * 0.996
    return out * env(n, 0.002, 0.05)


def marimba(f, d=0.5):
    t = t_(d)
    return (np.sin(2 * np.pi * f * t) + 0.25 * np.sin(2 * np.pi * f * 4 * t) * np.exp(-t * 25)) * np.exp(-t * 7) * env(len(t), 0.002, 0.03)


def whistle(f, d):
    t = t_(d)
    return np.sin(2 * np.pi * f * t * (1) + 0.4 * np.sin(2 * np.pi * 5.5 * t)) * env(len(t), 0.04, 0.08)


def tom(f=90, d=0.3):
    return sine(glide([(0, f * 1.6), (1, f)], d), d, 0.001, d * 0.9) * np.exp(-t_(d) * 9)[:int(d * SR)]


def shaker(d=0.06):
    return hp(rng.standard_normal(int(d * SR)), 5000) * env(int(d * SR), 0.005, d * 0.8) * 0.25


def bass(f, d):
    t = t_(d)
    return (np.sin(2 * np.pi * f * t) + 0.3 * np.sin(4 * np.pi * f * t)) * np.exp(-t * 2.5) * env(len(t), 0.005, 0.05)


CHORDS = {"C": ["C", "E", "G"], "G": ["G", "B", "D"], "Am": ["A", "C", "E"], "F": ["F", "A", "C"],
          "Dm": ["D", "F", "A"], "Em": ["E", "G", "B"]}


def song(name, bpm, prog, melody, lead, comp, drums=None, extra=None, gain=0.5):
    """prog: 마디별 코드, melody: [(박, 음, 길이박)...] 전체 반복 한 번 분량"""
    beat = 60 / bpm
    bars = len(prog)
    L = int(bars * 4 * beat * SR)
    mix = np.zeros(L + SR * 3)

    def put(x, at, g=1.0):
        s = int(at * SR)
        mix[s:s + len(x)] += x[:len(mix) - s] * g

    for b, ch in enumerate(prog):
        comp(put, b * 4 * beat, beat, CHORDS[ch])
        if drums: drums(put, b * 4 * beat, beat, b)
    for at, nt, ln in melody:
        if nt: put(lead(hz(nt), ln * beat * 1.05), at * beat, 0.9)
    if extra: extra(mix, L)
    # 간단한 울림
    d = int(0.11 * SR)
    for k, g in ((1, 0.35), (2, 0.18), (3, 0.08)):
        mix[k * d:] += mix[:-k * d] * g if k * d < len(mix) else 0
    # 끝 꼬리를 앞에 겹쳐 자연스럽게 반복
    loop = mix[:L].copy()
    tail = mix[L:L + SR * 3]
    loop[:len(tail)] += tail
    loop = norm(loop, gain)
    wav = f"/tmp/{name}.wav"
    wavfile.write(wav, SR, (loop * 32767).astype(np.int16))
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", wav, "-c:a", "libvorbis", "-q:a", "2", f"{OUT}/bgm/{name}.ogg"], check=True)
    print("bgm", name, round(L / SR, 1), "s")


def mel(seq, start=0.0):
    """seq: '음:박 음:박 ...' (쉼표는 - )"""
    out, at = [], start
    for tok in seq.split():
        n, l = tok.split(":")
        l = float(l)
        out.append((at, None if n == "-" else n, l))
        at += l
    return out


# 1 사파리: 마림바 + 북 + 흔들이
def comp_mar(put, at, beat, ch):
    for i in range(4):
        put(marimba(hz(ch[i % 3] + "3"), 0.45), at + i * beat, 0.35)
        put(marimba(hz(ch[(i + 1) % 3] + "4"), 0.3), at + (i + 0.5) * beat, 0.2)


def drum_safari(put, at, beat, b):
    for i in range(4):
        put(tom(85 if i % 2 == 0 else 120), at + i * beat, 0.55)
        put(shaker(), at + (i + 0.5) * beat, 1)
    put(tom(160, 0.2), at + 3.5 * beat, 0.35)


saf_m = mel("E5:1 G5:0.5 E5:0.5 D5:1 C5:1 D5:1 E5:0.5 G5:0.5 E5:2 "
            "C5:1 D5:0.5 E5:0.5 G5:1 A5:1 G5:1 E5:1 D5:2 "
            "E5:1 G5:0.5 E5:0.5 D5:1 C5:1 A4:1 C5:0.5 D5:0.5 E5:2 "
            "D5:1 E5:1 G5:1 E5:1 D5:1 C5:1 C5:2")
song("safari", 104, ["C", "G", "Am", "F", "C", "G", "F", "C"], saf_m, lambda f, d: marimba(f, max(d, 0.5)), comp_mar, drum_safari, gain=0.45)


# 2 바닷가: 우쿨렐레 + 파도
def comp_uke(put, at, beat, ch):
    for i, k in enumerate([0, 1, 2, 1, 0, 1, 2, 1]):
        put(pluck(hz(ch[k] + "4"), 0.6, 0.45), at + i * beat * 0.5, 0.3)


def waves(mix, L):
    n = len(mix)
    w = lp(rng.standard_normal(n), 900)
    sw = 0.5 + 0.5 * np.sin(2 * np.pi * np.arange(n) / (SR * (L / SR / 4)))
    mix += norm(w, 1) * sw * 0.18


bea_m = mel("G4:1 A4:1 C5:1.5 D5:0.5 E5:2 D5:1 C5:1 A4:2 G4:2 "
            "C5:1 D5:1 E5:1.5 G5:0.5 E5:2 D5:2 C5:1 D5:1 E5:2 "
            "D5:1 C5:1 A4:1 G4:1 C5:4")
song("beach", 84, ["C", "Am", "F", "G", "C", "Am", "F", "G"], bea_m, lambda f, d: pluck(f * 2, max(d, 0.7), 0.55), comp_uke, extra=waves, gain=0.42)


# 3 농장: 휘파람 + 기타 + 가벼운 박자
def comp_gtr(put, at, beat, ch):
    put(bass(hz(ch[0] + "2"), beat * 0.9), at, 0.5)
    put(bass(hz(ch[2] + "2"), beat * 0.9), at + 2 * beat, 0.45)
    for i in (1, 3):
        for k, c in enumerate(ch):
            put(pluck(hz(c + "4"), 0.4, 0.6), at + i * beat + k * 0.015, 0.18)


def drum_farm(put, at, beat, b):
    for i in range(4):
        put(shaker(0.05), at + i * beat + beat * 0.5, 0.9)


far_m = mel("C5:0.5 D5:0.5 E5:1 E5:0.5 F5:0.5 G5:1 G5:1 A5:0.5 G5:0.5 E5:1 C5:1 "
            "D5:1 D5:0.5 E5:0.5 F5:1 E5:1 D5:2 G4:2 "
            "C5:0.5 D5:0.5 E5:1 E5:0.5 F5:0.5 G5:1 A5:1 G5:0.5 F5:0.5 E5:1 C5:1 "
            "D5:1 G5:1 E5:1 D5:1 C5:4")
song("farm", 112, ["C", "F", "C", "G", "C", "F", "G", "C"], far_m, whistle, comp_gtr, drum_farm, gain=0.4)


# 4 다누 낮: 오르골 / 밤: 자장가 오르골
def comp_box(put, at, beat, ch):
    for i, k in enumerate([0, 2, 1, 2]):
        put(bell(hz(ch[k] + "5"), 0.9, 0.5), at + i * beat, 0.25)


day_m = mel("E6:1 G6:1 C7:1 B6:1 A6:2 G6:2 F6:1 A6:1 G6:1 E6:1 D6:4 "
            "E6:1 G6:1 C7:1 D7:1 E7:2 D7:1 C7:1 A6:1 G6:1 F6:1 D6:1 C6:4")
song("danu_day", 92, ["C", "F", "Dm", "G", "C", "Am", "F", "C"], day_m, lambda f, d: bell(f, 1.2), comp_box, gain=0.38)

ngt_m = mel("G5:2 E5:2 G5:2 E5:2 D5:2 C5:2 D5:4 "
            "E5:2 G5:2 A5:2 G5:2 E5:2 D5:2 C5:4")


def comp_lull(put, at, beat, ch):
    for i, k in enumerate([0, 1, 2]):
        put(bell(hz(ch[k] + "4"), 1.4, 0.4), at + i * beat * 4 / 3, 0.2)


song("danu_night", 66, ["C", "Am", "F", "G", "C", "Am", "F", "C"], ngt_m, lambda f, d: bell(f, 1.8, 0.8), comp_lull, gain=0.33)


# 5 공룡: 통통 베이스 + 마림바 + 쿵쿵
def comp_dino(put, at, beat, ch):
    for i in range(4):
        put(bass(hz(ch[0 if i % 2 == 0 else 2] + "2"), beat * 0.8), at + i * beat, 0.55)
    put(marimba(hz(ch[1] + "4"), 0.3), at + 1.5 * beat, 0.25)
    put(marimba(hz(ch[2] + "4"), 0.3), at + 3.5 * beat, 0.25)


def drum_dino(put, at, beat, b):
    put(tom(60, 0.35), at, 0.7)
    put(tom(60, 0.35), at + 2 * beat, 0.6)
    for i in range(4): put(shaker(0.04), at + (i + 0.5) * beat, 0.7)


din_m = mel("C5:0.5 C5:0.5 G4:1 A4:0.5 B4:0.5 C5:1 E5:1 D5:1 C5:1 G4:1 "
            "A4:0.5 A4:0.5 F4:1 G4:0.5 A4:0.5 B4:1 D5:1 C5:1 B4:1 G4:1 "
            "C5:0.5 C5:0.5 G4:1 A4:0.5 B4:0.5 C5:1 E5:1 G5:1 E5:1 C5:1 "
            "D5:1 B4:1 G4:1 B4:1 C5:3 -:1")
song("dino", 100, ["C", "Am", "F", "G", "C", "Am", "G", "C"], din_m, lambda f, d: marimba(f, max(d, 0.45)), comp_dino, drum_dino, gain=0.45)
