"""Attachments: video or audio (or picture) is decided from the file's content, whatever its name (Sniff.java)."""
import shutil, struct, subprocess, tempfile, unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def box(kind, body=b''):
    return struct.pack('>I', 8 + len(body)) + kind + body


def mp4(handlers, brand=b'isom', moov_last=False):
    traks = b''.join(box(b'trak', box(b'mdia', box(b'hdlr', b'\0' * 8 + h + b'\0' * 12))) for h in handlers)
    ftyp, moov, mdat = box(b'ftyp', brand + b'\0\0\0\0' + brand), box(b'moov', traks), box(b'mdat', b'\0' * 2000)
    return ftyp + (mdat + moov if moov_last else moov + mdat)


SAMPLES = {
    # name: (bytes, expected)  — names deliberately misleading or missing
    'phone_video.m4a': (mp4([b'vide', b'soun'], moov_last=True), 'video'),
    'voice_note.mp4': (mp4([b'soun']), 'audio'),
    'song.mp4': (mp4([], brand=b'M4A '), 'audio'),
    'photo.mp4': (mp4([], brand=b'heic'), 'image'),
    'noext': (box(b'ftyp', b'qt  \0\0\0\0qt  ') + box(b'moov', box(b'trak', box(b'hdlr', b'\0' * 8 + b'vide' + b'\0' * 12))), 'video'),
    'clip.dat': (b'\x1a\x45\xdf\xa3' + b'\0' * 20 + b'\x86\x8fV_MPEG4/ISO/AVC' + b'\0' * 50, 'video'),
    'music.webm': (b'\x1a\x45\xdf\xa3' + b'\0' * 20 + b'\x86\x86A_OPUS' + b'\0' * 50, 'audio'),
    'a.bin': (b'RIFF\0\0\0\0AVI LIST' + b'\0' * 40, 'video'),
    'b.bin': (b'RIFF\0\0\0\0WAVEfmt ' + b'\0' * 40, 'audio'),
    'c.bin': (b'FLV\x01\x05' + b'\0' * 40, 'video'),
    'd.bin': (b'FLV\x01\x04' + b'\0' * 40, 'audio'),
    'e.ogg': (b'OggS' + b'\0' * 24 + b'\x80theora' + b'\0' * 40, 'video'),
    'f.ogg': (b'OggS' + b'\0' * 24 + b'\x01vorbis' + b'\0' * 40, 'audio'),
    'g': (b'ID3\x04' + b'\0' * 40, 'audio'),
    'h.txt': (b'\xff\xd8\xff\xe0' + b'\0' * 40, 'image'),
    'i.ts': ((b'\x47' + b'\0' * 187) * 3, 'video'),
    'j.mp4': (b'\x30\x26\xb2\x75\x8e\x66\xcf\x11' + b'\0' * 30 + bytes.fromhex('c0ef19bc4d5bcf11a8fd00805f5c442b'), 'video'),
    'k.txt': (b'hello, this is text', 'null'),
}


@unittest.skipUnless(shutil.which('javac'), 'needs a JDK')
class MediaKind(unittest.TestCase):
    def run_java(self, files, td):
        src = ROOT / 'app/src/main/java/club/daishenghui/linefacet/Sniff.java'
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', td, str(src), str(ROOT / 'tests/java/club/daishenghui/linefacet/SniffTest.java')], check=True, capture_output=True)
        out = subprocess.run(['java', '-cp', td, 'club.daishenghui.linefacet.SniffTest', *map(str, files)], check=True, capture_output=True, text=True).stdout
        return {l.split()[0]: l.split()[1:] for l in out.splitlines() if l.strip()}

    def test_content_decides(self):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            for n, (b, _) in SAMPLES.items(): (d / n).write_bytes(b)
            got = self.run_java([d / n for n in SAMPLES], td)
            for n, (_, want) in SAMPLES.items(): self.assertEqual(got[n][0], want, n)
            self.assertEqual(got['song.mp4'][1], 'video')      # the name alone would have been wrong

    @unittest.skipUnless(shutil.which('ffmpeg'), 'needs ffmpeg')
    def test_real_files(self):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td); v = ['-f', 'lavfi', '-i', 'testsrc=size=160x120:rate=10:duration=1']; a = ['-f', 'lavfi', '-i', 'sine=duration=1']
            jobs = {'v.mp4': v + a + ['-c:v', 'libx264', '-c:a', 'aac', '-shortest'], 'a.mp4': a + ['-c:a', 'aac'], 'v.mkv': v + ['-c:v', 'libx264'],
                    'a.mkv': a + ['-c:a', 'aac'], 'v.avi': v + ['-c:v', 'mpeg4'], 'v.mpg': v + ['-c:v', 'mpeg2video'], 'a.mp3': a + ['-c:a', 'libmp3lame'],
                    'a.flac': a + ['-c:a', 'flac'], 'v.wmv': v + ['-c:v', 'wmv2'], 'a.wma': a + ['-c:a', 'wmav2'], 'v.flv': v + ['-c:v', 'flv1']}
            made = []
            for n, args in jobs.items():
                if subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', *args, str(d / n)], capture_output=True).returncode == 0: made.append(n)
            got = self.run_java([d / n for n in made], td)
            for n in made: self.assertEqual(got[n][0], 'video' if n[0] == 'v' else 'audio', n)


if __name__ == '__main__':
    unittest.main()
