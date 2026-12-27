"""Built-in sounds of the app: turns WAV files into the encrypted files in app/src/main/res/raw.

    python tools/encrypt_tones.py [FOLDER]        FOLDER: custom_tones by default

Name each file like the sound it replaces, e.g. ring_piano.wav, sms_drop.wav, wait_standard.wav, key_1.wav.
WAV, mono, 16 bit, 8 to 48 kHz. All files are checked first; if one cannot be used, nothing is replaced.
The key is KEY in BuiltinAudio.java. Needs: pip install cryptography
"""
import hashlib
import re
import secrets
import struct
import sys
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RAW = ROOT / 'app/src/main/res/raw'
SOURCE = ROOT / 'app/src/main/java/club/daishenghui/linefacet/BuiltinAudio.java'
BLOCK = 16000


def key(): return bytes.fromhex(re.search(r'KEY="([0-9a-f]{64})"', SOURCE.read_text(encoding='utf-8'))[1])
def binding(name): return hashlib.sha256(b'Linefacet-prompt-v1\0' + name.encode()).digest()


def encrypt(pcm, rate, name, secret):
    """NLREC4, as in NlCrypt.java and the server's app/recorder.py."""
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    header = b'NLREC4' + secrets.token_bytes(8) + struct.pack('>IHH', rate, 1, 2) + binding(name)
    out, blocks = [header], [pcm[i:i + BLOCK] for i in range(0, len(pcm), BLOCK)]
    for n, block in enumerate([*blocks, b'']):
        end = n == len(blocks)
        data = AESGCM(secret).encrypt(header[6:14] + n.to_bytes(4, 'big'), block, header + name.encode() + b'\0' + n.to_bytes(4, 'big') + (b'F' if end else b'D'))
        out += [struct.pack('>I', 0 if end else len(data)), data]
    return b''.join(out)


def main(folder):
    files, ready = sorted(folder.glob('*.wav')), []
    if not files:
        sys.exit(f'{folder} 里没有 WAV 文件')
    for f in files:
        if not re.fullmatch(r'(ring|sms|wait|key|say)_[a-z0-9_]+', f.stem):
            sys.exit(f'{f.name}：文件名不对，应与要替换的声音相同，例如 ring_piano.wav')
        with wave.open(str(f), 'rb') as w:
            if w.getnchannels() != 1 or w.getsampwidth() != 2 or not 8000 <= w.getframerate() <= 48000 or not w.getnframes():
                sys.exit(f'{f.name}：需要单声道、16 位、8–48 kHz 的 WAV')
            ready.append((f.stem, encrypt(w.readframes(w.getnframes()), w.getframerate(), f.stem, key())))
    for name, data in ready:
        (RAW / (name + '.nlrec')).write_bytes(data)
        (RAW / (name + '.wav')).unlink(missing_ok=True)
    print(f'已加密 {len(ready)} 个声音')


if __name__ == '__main__':
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / 'custom_tones')
