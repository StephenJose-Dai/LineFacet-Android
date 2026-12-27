"""Pinyin of U+4E00..U+9FA5 for dialling by name. Needs pypinyin (MIT). Writes app/src/main/res/raw/pinyin.bin.

First line: all syllables without tones, separated by spaces. Then three big-endian 16-bit numbers
for each character: position of a syllable plus one, 0 for none. Common characters keep up to three readings.
"""
import struct
from pathlib import Path

from pypinyin import Style, pinyin

SURNAMES = {'曾': 'zeng', '单': 'shan', '解': 'xie', '仇': 'qiu', '区': 'ou', '查': 'zha', '朴': 'piao', '盖': 'ge', '翟': 'zhai', '乐': 'yue', '任': 'ren', '覃': 'qin', '冼': 'xian', '缪': 'miao', '尉': 'yu', '黑': 'he', '秘': 'bi', '种': 'chong', '员': 'yun', '召': 'shao', '洗': 'xian', '逄': 'pang', '佴': 'nai', '万': 'mo'}


def readings(ch):
    out = [p.replace('ü', 'v') for p in pinyin(ch, style=Style.NORMAL, heteronym=True, errors='ignore')[0]] if pinyin(ch, errors='ignore') else []
    out = [p for p in dict.fromkeys(out) if p.isascii() and p.isalpha()]
    try:
        common = 0xB0 <= ch.encode('gb2312')[0]
    except UnicodeEncodeError:
        common = False
    if not common:
        return out[:1]
    first = out[:3]
    extra = SURNAMES.get(ch)
    if extra and extra not in first:
        first = first[:2] + [extra]
    return first


table = [readings(chr(c)) for c in range(0x4E00, 0x9FA6)]
names = sorted({p for r in table for p in r})
index = {p: i + 1 for i, p in enumerate(names)}
data = ' '.join(names).encode() + b'\n' + b''.join(struct.pack('>3H', *([index[p] for p in r] + [0, 0, 0])[:3]) for r in table)
out = Path(__file__).resolve().parents[1] / 'app/src/main/res/raw/pinyin.bin'
out.write_bytes(data)
print(len(names), 'syllables,', len(data), 'bytes')
