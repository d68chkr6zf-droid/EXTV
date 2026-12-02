"""Échantillons de voix pour Zap : plusieurs voix françaises Piper (licences libres), voix normale
et voix « personnage » (plus aiguë). Lancé par .github/workflows/zap-voice.yml, résultat en artefact."""
import subprocess, sys, urllib.request, wave
from pathlib import Path
from piper import PiperVoice, SynthesisConfig

BASE = "https://huggingface.co/rhasspy/piper-voices/resolve/main/fr/fr_FR"
VOICES = ["siwis/medium", "tom/medium", "upmc/medium", "gilles/low", "mls/medium"]
TEXT = ("Bonjour ! Moi c'est Zap. Dites-moi ce qui ne va pas, on va régler ça ensemble. "
        "Vous avez choisi : pas de son. Super ! C'est réparé. Bon visionnage !")
out = Path("zap-samples"); out.mkdir(exist_ok=True)
models = Path("voices"); models.mkdir(exist_ok=True)

for v in VOICES:
    name, q = v.split("/")
    stem = f"fr_FR-{name}-{q}"
    for ext in (".onnx", ".onnx.json"):
        dst = models / (stem + ext)
        if not dst.exists():
            urllib.request.urlretrieve(f"{BASE}/{name}/{q}/{stem}{ext}", dst)
    voice = PiperVoice.load(str(models / f"{stem}.onnx"))
    speakers = [None]
    if voice.config.num_speakers > 1:
        speakers = list(range(min(voice.config.num_speakers, 2)))
    for sp in speakers:
        tag = name + (f"-{sp}" if sp is not None else "")
        raw = out / f"{tag}-raw.wav"
        with wave.open(str(raw), "wb") as w:
            voice.synthesize_wav(TEXT, w, syn_config=SynthesisConfig(speaker_id=sp, length_scale=0.95))
        rate = voice.config.sample_rate
        for label, pitch in (("normale", 1.0), ("zap", 1.22), ("zap-plus", 1.38)):
            f = f"asetrate={rate}*{pitch},aresample={rate},atempo={1/pitch*1.05:.3f}" if pitch != 1.0 else "anull"
            subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", f,
                            "-c:a", "libmp3lame", "-b:a", "64k", str(out / f"{tag}-{label}.mp3")], check=True)
        raw.unlink()
print(sorted(p.name for p in out.iterdir()))
