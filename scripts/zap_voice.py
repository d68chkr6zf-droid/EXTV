"""Voix de Zap : fabrique un fichier MP3 par phrase de l'assistant (ui/ZapAssistant.kt).

Voix choisie par JONATHAN le 02/12/2026 : Piper fr_FR « upmc » medium, locutrice 0 (Jessica),
rendue très aiguë (hauteur × 1,38). Chaque phrase est rangée dans app/src/main/assets/zap/ sous le
nom <sha1(texte)[:12]>.mp3 ; l'appli calcule le même nom (ZapVoice.kt) pour la retrouver.
Lancé par .github/workflows/zap-voice.yml quand les textes changent (branches d'essai seulement).
"""
import hashlib, json, re, subprocess, urllib.request, wave
from pathlib import Path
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


def key(text: str) -> str:
    return hashlib.sha1(spoken(text).encode("utf-8")).hexdigest()[:12]


def phrases() -> list[str]:
    src = SRC.read_text(encoding="utf-8")
    lits = re.findall(r'"((?:[^"\\]|\\.)*)"', src)
    keep = set()
    for s in lits:
        s = s.replace('\\"', '"')
        if "$" in s or "{v}" in s or "{n}" in s or not re.search(r"[A-Za-zÀ-ÿ]", s):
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
        if mp3.exists() and manifest.get(k) == pronounce(text):
            continue
        raw = models / "tmp.wav"
        with wave.open(str(raw), "wb") as w:
            voice.synthesize_wav(pronounce(text), w, syn_config=SynthesisConfig(speaker_id=SPEAKER, length_scale=0.95))
        af = f"asetrate={rate}*{PITCH},aresample=24000,atempo={1 / PITCH * 1.05:.3f}"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", af, "-ac", "1",
                        "-c:a", "libmp3lame", "-b:a", "48k", str(mp3)], check=True)
    manifest_path.write_text(json.dumps({k: pronounce(t) for k, t in sorted(wanted.items())}, ensure_ascii=False, indent=0), encoding="utf-8")
    print(f"{len(wanted)} phrases")


if __name__ == "__main__":
    main()
