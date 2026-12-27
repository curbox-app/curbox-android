# /// script
# dependencies = ["numpy"]
# ///
"""Makes the focus mode sounds in app/src/main/res/raw. Needs ffmpeg.

    uv run tools/focus-sounds/focus_sounds.py            # writes the app's files
    uv run tools/focus-sounds/focus_sounds.py some/dir   # writes them somewhere else, plus WAV copies

All four are one small tune in F, so they are learned as a family and told apart by where they go:

- focus_resumed climbs F C G and stops there. It asks a question, which pulls you forward into the work.
- break_started falls G F C, each step slower than the last, over a chord that is not home. It rests, but is
  clearly not the end.
- focus_complete goes C G F. The G leans on the F and then gives way to it, so the tune lands at home.
- pomodoro_complete asks the whole question, F C G, and then answers it with a full chord that opens upward.

What keeps them kind to the ear:

- Notes are struck and fade, like a real instrument. Held beeps are more annoying and no easier to notice.
- A quiet swell comes in before the first note and the first note is soft, so nothing makes you jump.
- Little energy sits from 2 to 5 kHz, where ears are most sensitive and small speakers are harshest.
- A note is damped before its neighbor rings, since two notes a step apart buzz against each other.

Phone speakers play almost nothing below 500 Hz. The tune stays high enough to survive that, the low notes are
only a bonus for headphones, and loudness is set by what is left once the low end is gone.
"""
import subprocess
import sys
import wave
from pathlib import Path

import numpy as np

SR = 44100
RAW = Path(__file__).resolve().parents[2] / "app/src/main/res/raw"
SEMITONES = {"C": 0, "D": 2, "F": 5, "G": 7, "A": 9, "Bb": 10}


def hz(name):
    return 440 * 2 ** ((SEMITONES[name[:-1]] - 9) / 12 + int(name[-1]) - 4)


def rise(t, seconds):
    return 0.5 - 0.5 * np.cos(np.pi * np.clip(t / seconds, 0, 1))


def lowpass(x, cutoff):
    f = np.fft.rfftfreq(x.shape[-1], 1 / SR)
    return np.fft.irfft(np.fft.rfft(x) / (1 + (f / cutoff) ** 4), x.shape[-1])


class Clip:
    def __init__(self, seconds, seed):
        self.dry = np.zeros((2, int(seconds * SR)))
        self.random = np.random.default_rng(seed)

    def add(self, sound, start, pan):
        i = int(start * SR)
        sound = sound[: self.dry.shape[1] - i]
        angle = (pan + 1) * np.pi / 4
        self.dry[0, i:i + len(sound)] += sound * np.cos(angle)
        self.dry[1, i:i + len(sound)] += sound * np.sin(angle)

    def note(self, name, start, loud, until=None, soft=0.012, pan=0.0):
        """A felt piano note. [until] is when its string is damped, [soft] how long the hammer takes to press in."""
        freq = hz(name)
        t = np.arange(self.dry.shape[1] - int(start * SR)) / SR
        ring = 1.5 * (440 / freq) ** 0.4
        out = np.zeros_like(t)
        for k in range(1, 11):
            # Quiet notes are darker, and high parts die first. That is most of what makes it sound struck.
            level = k ** -1.0 * np.exp(-(k - 1) * (0.95 - 0.45 * loud)) * abs(np.sin(np.pi * k / 7.3)) / np.sin(np.pi / 7.3)
            partial = freq * k * np.sqrt(1 + 0.0004 * k * k)
            if partial > 9000:
                break
            tau = ring / (1 + 0.55 * (k - 1))
            fade = 0.7 * np.exp(-t / (0.35 * tau)) + 0.3 * np.exp(-t / tau)
            # Two strings a hair apart, so the note moves a little as it rings. One hammer hits both, so they
            # start together. Starting apart, they can cancel out and lose the note.
            phase = self.random.uniform(0, 2 * np.pi)
            for cents in (-0.4, 0.4):
                out += 0.5 * level * fade * np.sin(2 * np.pi * partial * 2 ** (cents / 1200) * t + phase)
        thud = lowpass(self.random.standard_normal(len(t)), 420) * np.exp(-t / 0.022)
        out = (out + 0.35 * thud) * rise(t, soft)
        if until is not None:
            out *= np.exp(-np.clip(t - (until - start), 0, None) / 0.07)
        self.add(out * loud, start, pan)

    def glow(self, names, start, loud, swell, ring):
        """A held chord with no strike at all, like a finger on the rim of a glass."""
        t = np.arange(self.dry.shape[1] - int(start * SR)) / SR
        for n, name in enumerate(names):
            out = np.zeros_like(t)
            for k, level in ((1, 1.0), (2, 0.3), (3, 0.08)):
                phase = self.random.uniform(0, 2 * np.pi)
                for drift in (-0.15, 0.15):
                    out += level * np.sin(2 * np.pi * (hz(name) * k + drift) * t + phase)
            out *= rise(t, swell) * np.exp(-np.clip(t - swell, 0, None) / ring)
            self.add(out * loud * 0.5, start, 0.5 * (-1) ** n)

    def finish(self, room, loudness):
        """Puts the clip in a small warm room, fades the very end and sets how loud its loudest moment is on a phone."""
        size = self.dry.shape[1]
        t = np.arange(int(1.8 * SR)) / SR
        wet = np.zeros_like(self.dry)
        for side in range(2):
            noise = self.random.standard_normal(len(t))
            # The walls soak up high sounds first.
            tail = lowpass(noise, 3200) * np.exp(-t / 0.16) + lowpass(noise, 1100) * np.exp(-t / 0.42)
            tail *= rise(t, 0.03)
            # A [room] of 1 is as loud as the notes, judged only where the notes are.
            f = np.fft.rfftfreq(len(t), 1 / SR)
            heard = np.abs(np.fft.rfft(tail))[(f > 300) & (f < 1600)]
            tail /= np.sqrt((heard ** 2).mean())
            source = 0.7 * self.dry[side] + 0.3 * self.dry[1 - side]
            n = size + len(t)
            wet[side] = np.fft.irfft(np.fft.rfft(source, n) * np.fft.rfft(tail, n), n)[:size]
        mix = self.dry + room * wet
        end = int(0.6 * SR)
        mix[:, -end:] *= 1 - rise(np.arange(end) / SR, 0.6)
        window = int(0.4 * SR)
        power = np.cumsum(((mix - lowpass(mix, 500)) ** 2).mean(axis=0))
        loudest = np.sqrt((power[window:] - power[:-window]).max() / window)
        return mix * 10 ** (loudness / 20) / loudest


def focus_resumed():
    clip = Clip(2.6, seed=1)
    clip.glow(["F4", "C5"], 0.0, 0.10, swell=0.35, ring=0.5)
    clip.note("F4", 0.12, 0.50, soft=0.03, pan=-0.2)
    clip.note("C5", 0.30, 0.62)
    clip.note("G5", 0.50, 0.74, pan=0.2)
    return clip.finish(room=0.35, loudness=-20)


def break_started():
    clip = Clip(4.2, seed=2)
    clip.glow(["F4", "C5"], 0.0, 0.10, swell=0.5, ring=1.2)
    clip.note("G5", 0.14, 0.58, until=0.50, soft=0.03, pan=0.2)
    clip.note("F5", 0.50, 0.56, soft=0.018)
    clip.note("Bb3", 0.98, 0.34, soft=0.025, pan=-0.25)
    clip.note("D4", 1.00, 0.26, soft=0.025, pan=-0.1)
    clip.note("C5", 1.02, 0.64, soft=0.02, pan=-0.05)
    return clip.finish(room=0.5, loudness=-21)


def focus_complete():
    clip = Clip(4.0, seed=3)
    clip.glow(["C5"], 0.0, 0.10, swell=0.4, ring=0.4)
    clip.note("C5", 0.12, 0.52, soft=0.03, pan=-0.1)
    clip.note("G5", 0.36, 0.70, until=0.82, pan=0.15)
    clip.note("F3", 0.80, 0.42, soft=0.02, pan=-0.3)
    clip.note("A4", 0.82, 0.36, soft=0.02, pan=-0.15)
    clip.note("F5", 0.84, 0.74)
    clip.glow(["F4", "C5", "F5"], 0.80, 0.09, swell=0.35, ring=0.9)
    return clip.finish(room=0.45, loudness=-20)


def pomodoro_complete():
    clip = Clip(5.2, seed=4)
    clip.glow(["F4", "C5"], 0.0, 0.10, swell=0.4, ring=0.5)
    clip.note("F4", 0.12, 0.48, soft=0.03, pan=-0.2)
    clip.note("C5", 0.32, 0.58, pan=-0.05)
    clip.note("G5", 0.54, 0.70, until=1.04, pan=0.15)
    clip.note("F3", 1.02, 0.46, soft=0.02, pan=-0.3)
    clip.note("C4", 1.03, 0.36, soft=0.02, pan=-0.2)
    clip.note("A4", 1.04, 0.38, soft=0.02, pan=-0.1)
    clip.note("F5", 1.06, 0.74)
    clip.glow(["F4", "C5", "F5", "A5"], 1.02, 0.09, swell=0.5, ring=1.2)
    clip.note("A5", 1.38, 0.46, soft=0.018, pan=0.2)
    clip.note("C6", 1.74, 0.40, soft=0.018, pan=0.35)
    return clip.finish(room=0.5, loudness=-20)


def main():
    folder = Path(sys.argv[1]) if len(sys.argv) > 1 else RAW
    folder.mkdir(parents=True, exist_ok=True)
    for make in (focus_resumed, break_started, focus_complete, pomodoro_complete):
        sound = make()
        pcm = (np.clip(sound, -1, 1).T * 32767).astype("<i2").tobytes()
        if folder != RAW:
            with wave.open(str(folder / f"{make.__name__}.wav"), "wb") as f:
                f.setnchannels(2)
                f.setsampwidth(2)
                f.setframerate(SR)
                f.writeframes(pcm)
        subprocess.run(
            ["ffmpeg", "-v", "error", "-y", "-f", "s16le", "-ar", str(SR), "-ac", "2", "-i", "-",
             "-c:a", "aac", "-b:a", "96k", "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact",
             str(folder / f"{make.__name__}.m4a")],
            input=pcm, check=True)
        print(f"{make.__name__}: {sound.shape[1] / SR:.1f}s, peak {20 * np.log10(abs(sound).max()):.1f} dBFS")


if __name__ == "__main__":
    main()
