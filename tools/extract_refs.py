"""
Picks a clean passage from each example song and writes it as a Prism voice reference.

A reference is mono PCM16 at 22 050 Hz, which is what ClonedVoices stores and what every cloning
engine reads. The window is chosen by how much of the energy sits in the vocal band rather than at
the bass and in the cymbals, which is a rough way of preferring a sung verse over a dense chorus.
"""
import sys

import numpy as np
import soundfile as sf

RATE = 22_050
SECONDS = 12.0
HOP = 1.0

# One-pole biquad-free filters are enough to compare bands; the export is high-passed only.
def bands(mono, rate):
    """Energy in the vocal band and in the whole signal, per window, from a 1024-point FFT."""
    n = 1024
    hop = n // 2
    frames = 1 + (len(mono) - n) // hop
    window = np.hanning(n)
    freqs = np.fft.rfftfreq(n, 1.0 / rate)
    vocal = (freqs >= 250) & (freqs <= 3500)
    low = (freqs >= 40) & (freqs < 250)
    out = np.zeros((frames, 2))
    for i in range(frames):
        spec = np.abs(np.fft.rfft(mono[i * hop:i * hop + n] * window)) ** 2
        out[i, 0] = spec[vocal].sum()
        out[i, 1] = spec[low].sum() + 1e-12
    return out, hop


def choose(mono, rate):
    spec, hop = bands(mono, rate)
    per_second = max(1, int(round(rate / hop)))
    size = int(SECONDS * per_second)
    best, best_score = 0, -1.0
    for start in range(0, len(spec) - size, per_second):
        block = spec[start:start + size]
        total = block[:, 0].sum() + block[:, 1].sum()
        if total <= 0:
            continue
        ratio = block[:, 0].sum() / total
        # Vocals prominent *and* loud: a quiet intro scores badly on both.
        score = ratio * np.sqrt(block[:, 0].sum() / size)
        if score > best_score:
            best, best_score = start, score
    begin = int(best * hop)
    return begin, begin + int(SECONDS * rate), best_score


def pitch_of(mono, rate):
    """
    Median F0 by autocorrelation, with the octave corrected.

    The band is limited to where a female fundamental lives before the period is measured, so the
    bass line cannot set it; then a period that is two or three times the tallest peak is preferred
    when it correlates almost as well, which is what stops a second harmonic from reading as a
    voice an octave higher than it is.
    """
    from numpy.fft import irfft, rfft
    lo, hi = int(rate / 500), int(rate / 70)
    spectrum = rfft(mono)
    freqs = np.fft.rfftfreq(len(mono), 1.0 / rate)
    spectrum[(freqs < 130) | (freqs > 1_100)] = 0
    band = irfft(spectrum, len(mono))
    values = []
    step = int(rate * 0.05)
    for start in range(0, len(band) - hi - step, step):
        frame = band[start:start + hi + step]
        if np.sqrt(np.mean(frame * frame)) < 0.008:
            continue
        corr = irfft(np.abs(rfft(frame, 2 * len(frame))) ** 2)[: len(frame)]
        if corr[0] <= 0:
            continue
        lag = int(np.argmax(corr[lo:hi])) + lo
        if corr[lag] / corr[0] < 0.35:
            continue
        for divisor in (2, 3):
            if lag % divisor:
                continue
            candidate = lag // divisor
            # The opposite correction to the usual one: a period that is a whole multiple of the
            # real one correlates just as well, so halving while the half still correlates is what
            # recovers the true period instead of an octave below it.
            if candidate >= lo and corr[candidate] >= 0.90 * corr[lag]:
                lag = candidate
                break
        value = rate / lag
        if 70 <= value <= 500:
            values.append(value)
    return float(np.median(values)) if values else 0.0


def export(path, target, rate=RATE, seconds=SECONDS):
    data, source = sf.read(path, always_2d=True, dtype="float32")
    mono = data.mean(axis=1)
    if source != rate:
        count = int(len(mono) * rate / source)
        mono = np.interp(np.arange(count) * source / rate, np.arange(len(mono)), mono).astype("float32")
    begin, end, score = choose(mono, rate)
    clip = mono[begin:end].copy()
    # Rumble and bass out, so the clone hears the voice and not the kick drum.
    a = np.exp(-2 * np.pi * 80 / rate)
    out = np.empty_like(clip)
    previous_in = previous_out = 0.0
    for i, x in enumerate(clip):
        y = a * (previous_out + x - previous_in)
        out[i] = y
        previous_in, previous_out = x, y
    peak = float(np.abs(out).max()) or 1.0
    out = (out / peak * 0.89).astype("float32")
    # Raw little-endian PCM16, no header: it is read straight into floats by VoicePresets.
    sf.write(target, out, rate, subtype="PCM_16", format="RAW")
    print(f"{path} -> {target}")
    print(f"  window {begin / rate:.1f}s to {begin / rate + seconds:.1f}s (score {score:.4f})")
    print(f"  pitch {pitch_of(out, rate):.1f} Hz, peak {np.abs(out).max():.3f}, {len(out)} samples")


if __name__ == "__main__":
    export(sys.argv[1], sys.argv[2])
