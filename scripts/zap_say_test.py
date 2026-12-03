"""Échantillons temporaires (à supprimer avant fusion) : intonation des questions de Zap."""
import subprocess, wave
from pathlib import Path
import parselmouth
from parselmouth.praat import call
from piper import PiperVoice, SynthesisConfig
import zap_voice as z

PHRASES = [
    "Est-ce que vous m'entendez parler ?",
    "On est bien sur une télé ou un boîtier connecté, n'est-ce pas ?",
    "Internet marche-t-il sur la box ?",
    "Que se passe-t-il avec la mise à jour ?",
]


def rise(src: Path, dst: Path, top: float, span: float = 0.55):
    """Fait monter la voix sur la fin de la phrase (montée progressive jusqu'à ×top)."""
    snd = parselmouth.Sound(str(src))
    pitch = snd.to_pitch()
    f0 = pitch.selected_array["frequency"]
    voiced = pitch.xs()[f0 > 0]
    end = voiced[-1] if len(voiced) else snd.duration
    start = max(0.0, end - span)
    man = call(snd, "To Manipulation", 0.01, 75, 600)
    tier = call(man, "Extract pitch tier")
    pts = [(call(tier, "Get time from index", i + 1), call(tier, "Get value at index", i + 1))
           for i in range(call(tier, "Get number of points"))]
    call(tier, "Remove points between", start, snd.duration)
    for tt, v in pts:
        if tt >= start:
            k = min(1.0, (tt - start) / max(1e-3, end - start))
            call(tier, "Add point", tt, v * (1 + (top - 1) * k * k))
    call([tier, man], "Replace pitch tier")
    call(man, "Get resynthesis (overlap-add)").save(str(dst), "WAV")


def mp3(raw: Path, rate: int, out: Path):
    af = f"asetrate={rate}*{z.PITCH},aresample=24000,atempo={1 / z.PITCH * 1.05:.3f}"
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(raw), "-af", af, "-ac", "1",
                    "-c:a", "libmp3lame", "-b:a", "48k", str(out)], check=True)


def main():
    out = Path("zap-samples"); out.mkdir(exist_ok=True)
    voice = PiperVoice.load(f"voices/{z.STEM}.onnx")
    rate = voice.config.sample_rate
    for i, p in enumerate(PHRASES):
        text = z.pronounce(p)
        for tag, cfg in (("a", SynthesisConfig(speaker_id=z.SPEAKER, length_scale=0.95)),
                         ("b", SynthesisConfig(speaker_id=z.SPEAKER, length_scale=0.95, noise_scale=0.85, noise_w_scale=1.1))):
            raw = Path(f"voices/q{i}{tag}.wav")
            with wave.open(str(raw), "wb") as w:
                voice.synthesize_wav(text, w, syn_config=cfg)
            mp3(raw, rate, out / f"q{i}-{tag}.mp3")
        base = Path(f"voices/q{i}a.wav")
        for tag, top in (("c", 1.25), ("d", 1.45)):
            r = Path(f"voices/q{i}{tag}.wav")
            rise(base, r, top)
            mp3(r, rate, out / f"q{i}-{tag}.mp3")


if __name__ == "__main__":
    main()
