"""What is stored on the phone cannot be read without the key, and has the server's formats."""
import json, os, shutil, sqlite3, subprocess, tempfile, unittest
from pathlib import Path
from app import archive_metadata
from app.recorder import EncryptedRecordingReader
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from fakes import Bridge, History, KEY, Vault
from test_android_bridge import FakePcm
from vault import RecordingWriter, binding
import sys
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
import logs


class Stored(unittest.TestCase):
    def setUp(self): self.tmp = tempfile.TemporaryDirectory(); self.root = Path(self.tmp.name)
    def tearDown(self): self.tmp.cleanup()
    def disk(self): return b''.join(f.read_bytes() for f in self.root.rglob('*') if f.is_file())
    def test_records_are_unreadable_on_disk(self):
        h = History(self.root); i = h.put('message', text='验证码 482913', source='10086', direction='呼入'); h.update(i, state='收到'); h.db.close()
        for secret in ('482913', '验证码', '10086', '收到'): self.assertNotIn(secret.encode(), self.disk())
        h = History(self.root); self.assertEqual(h.rows('message')[0]['text'], '验证码 482913'); self.assertEqual(h.rows('message')[0]['state'], '收到'); h.db.close()
    def test_old_plain_records_are_converted_without_leftovers(self):
        self.root.joinpath('x').mkdir(); db = sqlite3.connect(self.root / 'history.sqlite3'); db.execute('CREATE TABLE records(id TEXT PRIMARY KEY, kind TEXT, data TEXT)')
        with db:
            for n in range(300): db.execute('INSERT INTO records VALUES(?,?,?)', (f'{n}', 'message', json.dumps({'id': f'{n}', 'time': 't', 'text': f'PLAINTEXT {n}'})))
        db.close(); self.assertIn(b'PLAINTEXT', self.disk())
        for _ in range(2):
            h = History(self.root); self.assertEqual([r['text'] for r in h.every('message')], [f'PLAINTEXT {n}' for n in range(299, -1, -1)]); h.db.close()
            self.assertNotIn(b'PLAINTEXT', self.disk())
    def test_exchanged_records_are_refused(self):
        h = History(self.root); a, b = h.put('message', text='a'), h.put('message', text='b')
        with h.db: h.db.execute('UPDATE records SET data=(SELECT data FROM records WHERE id=?) WHERE id=?', (a, b))
        h.db.close(); h = History(self.root); self.assertEqual([r['text'] for r in h.rows('message')], ['a']); self.assertEqual(h.unreadable, 1); h.db.close()
    def test_without_the_key_nothing_plain_is_written_and_nothing_is_lost(self):
        h = History(self.root); h.put('message', text='alt'); h.db.close()
        v = Vault(); v.broken = True; h = History(self.root, v); said = []; h.warn = said.append
        i = h.put('call', target='SECRET-PEER', end=''); h.update(i, end='x'); self.assertEqual(h.rows('call')[0]['end'], 'x'); self.assertEqual(len(said), 1); h.db.close()
        self.assertNotIn(b'SECRET-PEER', self.disk())
        class Dead(Vault):
            def open(self, *a): raise RuntimeError('密钥库不可用')
        h = History(self.root, Dead()); self.assertEqual(h.rows('message'), []); h.db.close()
        h = History(self.root); self.assertEqual(h.rows('message')[0]['text'], 'alt'); h.db.close()
    def test_only_the_newest_blocked_records_are_kept(self):
        import client
        old, client.BLOCKED_KEPT = client.BLOCKED_KEPT, 5
        try:
            h = History(self.root)
            for n in range(9): h.put_blocked('blocked_call', 'x', target=str(n))
            h.db.close(); h = History(self.root); self.assertEqual([r['target'] for r in h.rows('blocked_call')], list('87654')); h.db.close()
        finally: client.BLOCKED_KEPT = old
    def test_logs_leave_through_the_log_function(self):
        lines = []; b = Bridge(self.tmp.name, FakePcm, lambda level, text: lines.append((level, text)))
        try:
            b.phone.trace('发出', b'MESSAGE sip:1202@x SIP/2.0\r\nAuthorization: Digest response="abc"\r\n\r\nSECRET'); b.phone.log('x'); s = json.loads(b.snapshot())
            self.assertNotIn('logs', s); self.assertEqual(lines, [('debug', '发出 MESSAGE sip:1202@x SIP/2.0'), ('info', 'x')])
        finally: b.shutdown()


@unittest.skipUnless(shutil.which('javac'), 'needs a JDK')
class SameAsJavaAndServer(unittest.TestCase):
    def test_all_three_read_each_other(self):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td); pcm = os.urandom(70_000); bind = __import__('hashlib').sha256(b'x\0y').digest(); (d / 'pcm').write_bytes(pcm)
            (d / 'python.meta').write_bytes(__import__('base64').b64decode(Vault().seal('call.log', '来自 Python')[8:]))
            w = RecordingWriter(d / 'python.wav', Vault(), 8000); w.header = w.header[:22] + bind; w.out.seek(0); w.out.write(w.header)
            for i in range(0, len(pcm), 320): w.write(pcm[i:i + 320])
            w.close()
            private = rsa.generate_private_key(65537, 2048); (d / 'public.pem').write_bytes(private.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo))
            src = ROOT / 'app/src/main/java/club/daishenghui/linefacet'
            subprocess.run(['javac', '-encoding', 'UTF-8', '-d', td, *[str(src / (n + '.java')) for n in ('NlCrypt', 'LogCipher', 'Numbers')], str(ROOT / 'tests/java/club/daishenghui/linefacet/NlCryptTest.java')], check=True, capture_output=True)
            subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', td, 'club.daishenghui.linefacet.NlCryptTest', 'exchange', td], check=True, capture_output=True)
            for n in ('java', 'python'):
                r = EncryptedRecordingReader(d / f'{n}.wav.nlrec', KEY, expected_binding=bind); self.assertEqual((r.samplerate, r.channels), (8000, 1)); self.assertEqual(b''.join(r.chunks()), pcm)
            self.assertEqual(archive_metadata.decode('call.log', (d / 'java.meta').read_bytes(), KEY).decode(), '来自 Java')
            blob = (d / 'java.nllog').read_bytes(); self.assertNotIn('日志'.encode(), blob); self.assertEqual(logs.decrypt(blob, private).decode(), '日志 1\n日志 2')
            with self.assertRaises(ValueError): logs.decrypt(blob[:-1] + bytes([blob[-1] ^ 1]), private)
            with self.assertRaises(ValueError): logs.decrypt(blob, rsa.generate_private_key(65537, 2048))
    def test_binding_matches(self): self.assertEqual(binding('id', 'call.wav'), __import__('hashlib').sha256(b'LineFacet-recording-v1\0id/call.wav').digest())


if __name__ == '__main__': unittest.main()
