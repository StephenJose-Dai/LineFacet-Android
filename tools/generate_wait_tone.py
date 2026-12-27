"""Standard ringback tone in China: 450 Hz, 1 s on, 4 s off. Writes custom_tones/wait_standard.wav; then run encrypt_tones.py."""
import math
import struct
import wave
from pathlib import Path

RATE = 8000
out = Path(__file__).resolve().parents[1] / 'custom_tones/wait_standard.wav'
out.parent.mkdir(exist_ok=True)
samples = []
for i in range(RATE * 5):
    t = i / RATE
    level = min(1, t / .01, max(0, (1 - t) / .01)) if t < 1 else 0
    samples.append(int(9000 * level * math.sin(2 * math.pi * 450 * t)))
with wave.open(str(out), 'wb') as w:
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(RATE)
    w.writeframes(struct.pack(f'<{len(samples)}h', *samples))
