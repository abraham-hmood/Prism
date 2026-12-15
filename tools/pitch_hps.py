"""Harmonic product spectrum F0 for the packaged voice references."""
import sys

import numpy as np

RATE = 22_050
N = 2048
HOP = 512
CANDIDATES = np.arange(70.0, 500.0, 0.5)


def hps_f0(samples, rate=RATE):
    window = np.hanning(N)
    freqs = np.fft.rfftfreq(N, 1.0 / rate)
    values = []
    for start in range(0, len(samples) - N, HOP):
        frame = samples[start:start + N]
        if np.sqrt(np.mean(frame * frame)) < 0.01:
            continue
        log_spectrum = np.log(np.abs(np.fft.rfft(frame * window)) + 1e-9)
        score = np.zeros(len(CANDIDATES))
        for harmonic in range(1, 5):
            score += np.interp(CANDIDATES * harmonic, freqs, log_spectrum)
        values.append(CANDIDATES[int(np.argmax(score))])
    if not values:
        return 0.0, 0.0
    return float(np.median(values)), float(np.percentile(values, 20))


for path in sys.argv[1:]:
    raw = open(path, "rb").read()
    audio = np.frombuffer(raw, dtype="<i2").astype("float32") / 32768.0
    median, low = hps_f0(audio)
    print(f"{path}: median F0 {median:.1f} Hz, low percentile {low:.1f} Hz, {len(audio)/RATE:.1f}s")

# Only the band a female fundamental lives in: the bass and the kick cannot set the period then.
for path in sys.argv[1:]:
    raw = open(path, "rb").read()
    audio = np.frombuffer(raw, dtype="<i2").astype("float32") / 32768.0
    spectrum = np.fft.rfft(audio)
    freqs = np.fft.rfftfreq(len(audio), 1.0 / RATE)
    spectrum[(freqs < 250) | (freqs > 1500)] = 0
    banded = np.fft.irfft(spectrum, len(audio)).astype("float32")
    median, low = hps_f0(banded)
    print(f"{path}: BANDED median F0 {median:.1f} Hz, low {low:.1f} Hz")
