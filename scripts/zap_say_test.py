"""Échantillons temporaires (à supprimer avant fusion) : variantes de prononciation de « mise à jour »."""
import subprocess, wave
from pathlib import Path
from piper import PiperVoice, SynthesisConfig
import zap_voice as z

VARIANTS = {
    "a": "miz à jour", "b": "miza jour", "c": "mizajour", "d": "mi-za-jour",
    "e": "mise-à-jour", "f": "[[ mizaʒuʁ ]]",
}
PHRASES = ["Que se passe-t-il avec la {m} ?", "La {m} reprend toute seule au démarrage."]

def main():
    out = Path("zap-samples"); out.mkdir(exist_ok=True)
    voice = PiperVoice.load(f"voices/{z.STEM}.onnx")
    rate = voice.config.sample_rate
    for v, m in VARIANTS.items():
        for i, p in enumerate(PHRASES):
            raw = Path("voices/tmp.wav")
            with wave.open(str(raw), "wb") as w:
                voice.synthesize_wav(p.format(m=m), w, syn_config=SynthesisConfig(speaker_id=z.SPEAKER, length_scale=0.95))
            af = f"asetrate={rate}*{z.PITCH},aresample=24000,atempo={1 / z.PITCH * 1.05:.3f}"
            subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", af, "-ac", "1",
                            "-c:a", "libmp3lame", "-b:a", "48k", str(out / f"maj-{v}{i}.mp3")], check=True)

if __name__ == "__main__":
    main()
