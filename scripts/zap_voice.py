"""Voix de Zap : fabrique un fichier MP3 par phrase de l'assistant (ui/ZapAssistant.kt).

Voix choisie par JONATHAN le 02/12/2026 : Piper fr_FR « upmc » medium, locutrice 0 (Jessica),
rendue très aiguë (hauteur × 1,38). Chaque phrase est rangée dans app/src/main/assets/zap/ sous le
nom <sha1(texte)[:12]>.mp3 ; l'appli calcule le même nom (ZapVoice.kt) pour la retrouver.
Lancé par .github/workflows/zap-voice.yml quand les textes changent (branches d'essai seulement).
"""
import hashlib, io, json, re, subprocess, urllib.request, wave
from pathlib import Path
import numpy as np
import parselmouth
from parselmouth.praat import call
from piper import PiperVoice, SynthesisConfig

SRC = Path("app/src/main/java/com/extv/player/ui/ZapAssistant.kt")
OUT = Path("app/src/main/assets/zap")
BASE = "https://huggingface.co/rhasspy/piper-voices/resolve/main/fr/fr_FR/upmc/medium"
STEM = "fr_FR-upmc-medium"
SPEAKER, PITCH = 0, 1.38


def spoken(text: str) -> str:
    """Même nettoyage que ZapVoice.clean() côté appli."""
    return re.sub(r"\s+", " ", text.replace("**", "")).strip()


# Prononciation (seulement pour la voix : le nom du fichier reste celui du texte affiché).
SAY = [
    (r"(?i)\bmise à jour", "miza jour"),  # liaison fluide choisie par JONATHAN (03/12/2026)
    (r"^Ok !$", "Oké !"),  # « OK » de Zap après une réponse
    (r"\bVLC\b", "V L C"), (r"\bFHD\b", "F H D"), (r"\bHD\b", "H D"), (r"\bSD\b", "S D"),
    (r"\bEXTV\b", "E X T V"), (r"\b0000\b", "zéro zéro zéro zéro"), (r"\b4K\b", "4 K"),
    (r"\bVOSTFR\b", "V O S T F R"), (r"\bVF\b", "V F"), (r"OpenSL ES", "Open S L E S"),
    (r"AudioTrack", "Audio Track"), (r"Wi-Fi", "wifi"), (r"\bOK\b", "O K"), (r"AnyDesk", "Ani Desk"),
    (r"YouTube", "You Tube"), (r"\bAAC\b", "A A C"), (r"\bAC3\b", "A C 3"), (r"\bPCM\b", "P C M"),
    (r"\b4G\b", "4 G"), (r"\b5G\b", "5 G"), (r"«\s*i\s*»", "i"), (r"›", ","), (r"…", "."),
]


def pronounce(text: str) -> str:
    for a, b in SAY:
        text = re.sub(a, b, text)
    return text


# Ponctuation (demande de JONATHAN, 03/12/2026, version « marquée » choisie) : Piper lit tout sur le même ton,
# alors chaque morceau entre deux signes est lu à part, puis sa hauteur est retouchée : la voix monte sur « ? »,
# prend de l'élan sur « ! », descend sur « . », remonte un peu sur « , » « ; » « : », avec une pause après.
STYLE = dict(q=1.45, ex=1.16, fall=0.86, comma=1.10, pause={",": .26, ";": .34, ":": .34, ".": .55, "?": .58, "!": .55})
PROSODY = "ponctuation-c"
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


def speak(voice, text, st=STYLE):
    rate = voice.config.sample_rate
    cfg = SynthesisConfig(speaker_id=SPEAKER, length_scale=0.95)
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


def key(text: str) -> str:
    return hashlib.sha1(spoken(text).encode("utf-8")).hexdigest()[:12]


def phrases() -> list[str]:
    src = SRC.read_text(encoding="utf-8")
    lits = re.findall(r'"((?:[^"\\]|\\.)*)"', src)
    keep = set()
    for s in lits:
        s = s.replace('\\"', '"')
        if "$" in s or "{v}" in s or "{n}" in s or "{d}" in s or not re.search(r"[A-Za-zÀ-ÿ]", s):
            continue
        if " " not in s and not s[:1].isupper():
            continue  # identifiants internes (ch0, start, success…)
        for touch in (False, True):
            # « [version TV|version tactile] » : même règle que adapt() dans ZapAssistant.kt.
            t = re.sub(r"\[([^|\]]*)\|([^\]]*)\]", lambda m: m.group(2 if touch else 1), s)
            for p in ("1", "2"):
                v = spoken(t.replace("{p}", p))
                if v:
                    keep.add(v)
    return sorted(keep)


def main():
    models = Path("voices"); models.mkdir(exist_ok=True)
    for ext in (".onnx", ".onnx.json"):
        dst = models / (STEM + ext)
        if not dst.exists():
            urllib.request.urlretrieve(f"{BASE}/{STEM}{ext}", dst)
    OUT.mkdir(parents=True, exist_ok=True)
    try:
        card = urllib.request.urlopen(f"{BASE}/MODEL_CARD").read().decode("utf-8")
    except Exception as e:  # noqa: BLE001
        card = f"MODEL_CARD introuvable : {e}"
    (OUT / "VOICE_LICENSE.txt").write_text(card, encoding="utf-8")

    voice = PiperVoice.load(str(models / f"{STEM}.onnx"))
    rate = voice.config.sample_rate
    wanted = {key(t): t for t in phrases()}
    manifest_path = Path("scripts/zap_voice_manifest.json")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.exists() else {}
    for old in OUT.glob("*.mp3"):
        if old.stem not in wanted:
            old.unlink()
    for k, text in wanted.items():
        mp3 = OUT / f"{k}.mp3"
        # Refait la phrase si sa prononciation a changé (manifeste hors de l'APK).
        if mp3.exists() and manifest.get(k) == f"{PROSODY}|{pronounce(text)}":
            continue
        a, r = speak(voice, pronounce(text))
        raw = models / "tmp.wav"
        with wave.open(str(raw), "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(r)
            w.writeframes((np.clip(a, -1, 1) * 32767).astype(np.int16).tobytes())
        af = f"asetrate={rate}*{PITCH},aresample=24000,atempo={1 / PITCH * 1.05:.3f}"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", af, "-ac", "1",
                        "-c:a", "libmp3lame", "-b:a", "48k", str(mp3)], check=True)
    manifest_path.write_text(json.dumps({k: f"{PROSODY}|{pronounce(t)}" for k, t in sorted(wanted.items())}, ensure_ascii=False, indent=0), encoding="utf-8")
    print(f"{len(wanted)} phrases")


if __name__ == "__main__":
    main()
