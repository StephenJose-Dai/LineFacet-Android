"""Desktop stand-in for Vault.java, with the same cipher and a fixed key."""
import base64
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
import android_phone, client

KEY = bytes([7]) * 32


class Vault:
    """broken: like a phone whose key store does not answer."""
    broken = False
    def encrypt(self, nonce, data, aad):
        if self.broken: raise RuntimeError('密钥库不可用')
        return AESGCM(KEY).encrypt(nonce, data, aad)
    def decrypt(self, nonce, data, aad): return AESGCM(KEY).decrypt(nonce, data, aad)
    def seal(self, name, text):
        nonce = bytes(range(12)); return 'nlmeta1:' + base64.b64encode(b'NLMETA1' + nonce + self.encrypt(nonce, text.encode(), b'NLMETA1' + name.encode())).decode()
    def open(self, name, text):
        raw = base64.b64decode(text[8:]); return self.decrypt(raw[7:19], raw[19:], b'NLMETA1' + name.encode()).decode()


def History(root, vault=None): return client.History(root, vault or Vault())
def Bridge(root, factory, log=None): return android_phone.Bridge(root, factory, Vault(), log)
