"""Échantillons temporaires (à supprimer avant fusion) : ponctuation de Zap (. , ? ! : ;)."""
import io, re, subprocess, wave
from pathlib import Path
import numpy as np
import parselmouth
from parselmouth.praat import call
from piper import PiperVoice, SynthesisConfig
import zap_voice as z

PHRASES = [
    "Bonjour ! Moi c'est Zap.",
    "On est bien sur une télé ou un boîtier connecté, n'est-ce pas ?",
    "C'est fait, vous êtes sur le profil 2. Relancez la chaîne : ça marche ?",
    "Le son n'est pas coupé sur la télé ? Ni sur la box ? Sur les deux télécommandes, appuyez d'abord sur Muet, puis sur Volume + : le son revient et le volume s'affiche à l'écran.",
    "Voilà sûrement le problème !",
    "Une seule chaîne, ou toutes les chaînes ?",
]

# Réglages par signe : (montée finale du ?, hauteur du !, pauses en secondes)
STYLES = {
    "b": dict(q=1.30, ex=1.10, fall=0.90, comma=1.06, pause={",": .20, ";": .28, ":": .28, ".": .42, "?": .45, "!": .42}),
    "c": dict(q=1.45, ex=1.16, fall=0.86, comma=1.10, pause={",": .26, ";": .34, ":": .34, ".": .55, "?": .58, "!": .55}),
}
CHUNK = re.compile(r".+?(?:[,;:.!?]+(?=\s|$)|$)")


def synth(voice, text, cfg):
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        voice.synthesize_wav(text, w, syn_config=cfg)
    buf.seek(0)
    with wave.open(buf, "rb") as r:
        a = np.frombuffer(r.readframes(r.getnframes()), dtype=np.int16).astype(np.float64) / 32768
    return a


def trim(a, rate):
    thr = max(1e-4, np.abs(a).max() * 0.02)
    idx = np.where(np.abs(a) > thr)[0]
    if len(idx) == 0:
        return a
    m = int(0.03 * rate)
    return a[max(0, idx[0] - m): idx[-1] + m]


def contour(a, rate, f):
    """f(k, t, dur) -> facteur de hauteur, k = position dans la phrase (0 → 1)."""
    snd = parselmouth.Sound(a, sampling_frequency=rate)
    man = call(snd, "To Manipulation", 0.01, 75, 600)
    tier = call(man, "Extract pitch tier")
    n = call(tier, "Get number of points")
    if n < 2:
        return a
    pts = [(call(tier, "Get time from index", i + 1), call(tier, "Get value at index", i + 1)) for i in range(n)]
    call(tier, "Remove points between", 0, snd.duration)
    end = pts[-1][0]
    for t, v in pts:
        call(tier, "Add point", t, v * f(t, end))
    call([tier, man], "Replace pitch tier")
    return call(man, "Get resynthesis (overlap-add)").values[0]


def ramp(t, end, span, top):
    start = end - span
    if t <= start:
        return 1.0
    k = min(1.0, (t - start) / span)
    return 1 + (top - 1) * k * k


def speak(voice, text, st):
    rate = voice.config.sample_rate
    cfg = SynthesisConfig(speaker_id=z.SPEAKER, length_scale=0.95)
    out = []
    for m in CHUNK.finditer(text.strip()):
        part = m.group(0).strip()
        if not re.search(r"\w", part):
            continue
        mark = re.search(r"([,;:.!?])[,;:.!?]*$", part)
        mark = mark.group(1) if mark else "."
        a = trim(synth(voice, part, cfg), rate)
        if mark == "?":
            a = contour(a, rate, lambda t, e: ramp(t, e, 0.55, st["q"]))
        elif mark == "!":
            a = contour(a, rate, lambda t, e: st["ex"] * ramp(t, e, 0.40, 0.94))
        elif mark == ".":
            a = contour(a, rate, lambda t, e: ramp(t, e, 0.45, st["fall"]))
        else:
            a = contour(a, rate, lambda t, e: ramp(t, e, 0.30, st["comma"]))
        out.append(a)
        out.append(np.zeros(int(st["pause"][mark] * rate)))
    return np.concatenate(out[:-1] + [np.zeros(int(0.1 * rate))]), rate


def save(a, rate, path: Path):
    raw = path.with_suffix(".wav")
    with wave.open(str(raw), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate)
        w.writeframes((np.clip(a, -1, 1) * 32767).astype(np.int16).tobytes())
    af = f"asetrate={rate}*{z.PITCH},aresample=24000,atempo={1 / z.PITCH * 1.05:.3f}"
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", af, "-ac", "1",
                    "-c:a", "libmp3lame", "-b:a", "48k", str(path)], check=True)
    raw.unlink()


def main():
    out = Path("zap-samples"); out.mkdir(exist_ok=True)
    for old in out.glob("*.mp3"):
        old.unlink()
    voice = PiperVoice.load(f"voices/{z.STEM}.onnx")
    rate = voice.config.sample_rate
    for i, p in enumerate(PHRASES):
        text = z.pronounce(p)
        save(trim(synth(voice, text, SynthesisConfig(speaker_id=z.SPEAKER, length_scale=0.95)), rate), rate, out / f"p{i}-a.mp3")
        for tag, st in STYLES.items():
            a, r = speak(voice, text, st)
            save(a, r, out / f"p{i}-{tag}.mp3")


if __name__ == "__main__":
    main()
