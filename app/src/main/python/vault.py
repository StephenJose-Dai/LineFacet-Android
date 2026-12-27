"""Encryption of everything this phone stores about calls and messages.

Same formats as the Linefacet server: NLREC4 for recordings (app/recorder.py) and NLMETA1 for the
rest (app/archive_metadata.py), AES-256-GCM. The key stays in Vault.java, protected by the Android
Keystore; this module only asks for the cipher operation. Must match NlCrypt.java.
"""
import base64
import hashlib
import os
import secrets
import struct

BLOCK = 16000       # one second; the most that is lost when the process is killed during a call
HEADER = 54


class JavaVault:
    """encrypt/decrypt take and return bytes; seal/open work on text."""
    def __init__(self):
        from java import jclass
        self.java = jclass('club.daishenghui.linefacet.Vault')

    def _run(self, function, nonce, data, aad):
        return base64.b64decode(function(*(base64.b64encode(x).decode('ascii') for x in (nonce, data, aad))))

    def encrypt(self, nonce, data, aad): return self._run(self.java.encrypt, nonce, data, aad)
    def decrypt(self, nonce, data, aad): return self._run(self.java.decrypt, nonce, data, aad)
    def seal(self, name, text): return self.java.seal(name, text)
    def open(self, name, text): return self.java.open(name, text)


def binding(folder, name):
    return hashlib.sha256(b'LineFacet-recording-v1\0' + f'{folder}/{name}'.encode()).digest()


def _aad(header, name, count, kind):
    return header + name.encode() + b'\0' + count.to_bytes(4, 'big') + kind


class RecordingWriter:
    """Mono 16-bit PCM into FOLDER/NAME.nlrec. Nothing unencrypted ever reaches the disk."""
    def __init__(self, path, vault, rate):
        self.name, self.vault = path.name, vault
        self.final = path.with_name(path.name + '.nlrec')
        self.part = path.with_name(path.name + '.nlrec.part')
        self.pending = bytearray()
        self.count = 0
        self.header = b'NLREC4' + secrets.token_bytes(8) + struct.pack('>IHH', rate, 1, 2) + binding(path.parent.name, path.name)
        self.out = open(self.part, 'xb', buffering=0)
        self.out.write(self.header)

    def write(self, pcm):
        self.pending += pcm
        while len(self.pending) >= BLOCK:
            self._block(bytes(self.pending[:BLOCK]))
            del self.pending[:BLOCK]

    def _nonce(self): return self.header[6:14] + self.count.to_bytes(4, 'big')

    def _block(self, pcm):
        data = self.vault.encrypt(self._nonce(), pcm, _aad(self.header, self.name, self.count, b'D'))
        self.out.write(struct.pack('>I', len(data)) + data)
        self.count += 1

    def close(self):
        if self.out.closed:
            return
        try:
            if self.pending:
                self._block(bytes(self.pending))
                self.pending.clear()
            self._end()
        finally:
            self.out.close()
        os.replace(self.part, self.final)

    def _end(self):
        self.out.write(struct.pack('>I', 0) + self.vault.encrypt(self._nonce(), b'', _aad(self.header, self.name, self.count, b'F')))
        os.fsync(self.out.fileno())


def recover(part, vault):
    """Finishes a recording left behind when the process was killed: keeps every complete block."""
    self = RecordingWriter.__new__(RecordingWriter)
    self.vault, self.part, self.final, self.count, self.pending = vault, part, part.with_name(part.name[:-5]), 0, bytearray()
    self.name = self.final.name[:-6]
    with open(part, 'r+b', buffering=0) as f:
        self.out, self.header, end = f, f.read(HEADER), HEADER
        while len(self.header) == HEADER:
            size = f.read(4)
            if len(size) < 4 or not 16 < struct.unpack('>I', size)[0] <= BLOCK + 16:
                break
            data = f.read(struct.unpack('>I', size)[0])
            try:
                vault.decrypt(self._nonce(), data, _aad(self.header, self.name, self.count, b'D'))
            except Exception:
                break
            self.count += 1
            end += 4 + len(data)
        if self.count:
            f.truncate(end)
            f.seek(end)
            self._end()
    if self.count:
        os.replace(part, self.final)
    else:
        os.unlink(part)
