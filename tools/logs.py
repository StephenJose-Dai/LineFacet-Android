"""Exported logs (.nllog) of the Android app, for the developer.

    python tools/logs.py decrypt FILE.nllog [--key PRIVATE.pem]    writes FILE.txt
    python tools/logs.py new-key                                   replaces the key pair

The private key is looked for as linefacet-log-private.pem in the project folder. It must never be
committed or sent to anybody: with it, every log exported by a user can be read. The app contains only
the public key (app/src/main/res/raw/log_public_key.pem). After new-key, build and release a new
version; keep the old private key for logs exported by older versions. Needs: pip install cryptography
"""
import argparse
import getpass
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PRIVATE = ROOT / 'linefacet-log-private.pem'
PUBLIC = ROOT / 'app/src/main/res/raw/log_public_key.pem'


def decrypt(blob, private):
    """Same layout as LogCipher.java: NLLOG1, wrapped key, NLMETA1 block."""
    from cryptography.exceptions import InvalidTag
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    if blob[:6] != b'NLLOG1' or len(blob) < 8:
        raise ValueError('这不是 LineFacet 导出的日志')
    size = struct.unpack('>H', blob[6:8])[0]
    wrapped, body = blob[8:8 + size], blob[8 + size:]
    if len(wrapped) != size or body[:7] != b'NLMETA1' or len(body) < 35:
        raise ValueError('日志文件不完整')
    try:
        key = private.decrypt(wrapped, padding.OAEP(padding.MGF1(hashes.SHA256()), hashes.SHA256(), None))
        return AESGCM(key).decrypt(body[7:19], body[19:], b'NLMETA1log')
    except (ValueError, InvalidTag) as exc:
        raise ValueError('无法解密：私钥不匹配，或文件已损坏') from exc


def load(path):
    from cryptography.hazmat.primitives.serialization import load_pem_private_key
    if not path.is_file():
        raise ValueError(f'找不到私钥 {path}')
    data = path.read_bytes()
    try:
        return load_pem_private_key(data, None)
    except TypeError:
        return load_pem_private_key(data, getpass.getpass('私钥密码：').encode())


def new_key():
    from cryptography.hazmat.primitives import serialization as s
    from cryptography.hazmat.primitives.asymmetric import rsa
    if PRIVATE.exists():
        raise ValueError(f'{PRIVATE.name} 已存在。请先改名保存，旧版本导出的日志仍要用它解密')
    password = getpass.getpass('给私钥设置密码（可留空）：').encode()
    key = rsa.generate_private_key(65537, 3072)
    PRIVATE.write_bytes(key.private_bytes(s.Encoding.PEM, s.PrivateFormat.PKCS8, s.BestAvailableEncryption(password) if password else s.NoEncryption()))
    PUBLIC.write_bytes(key.public_key().public_bytes(s.Encoding.PEM, s.PublicFormat.SubjectPublicKeyInfo))
    print(f'已生成。私钥：{PRIVATE}，请妥善备份，不要提交到仓库。重新构建后，新版本导出的日志用它解密。')


def main():
    p = argparse.ArgumentParser(description='查看 LineFacet 导出的加密日志')
    c = p.add_subparsers(dest='command', required=True)
    d = c.add_parser('decrypt'); d.add_argument('file', type=Path); d.add_argument('--key', type=Path, default=PRIVATE)
    c.add_parser('new-key')
    a = p.parse_args()
    try:
        if a.command == 'new-key':
            return new_key()
        out = a.file.with_suffix('.txt')
        out.write_bytes(decrypt(a.file.read_bytes(), load(a.key)))
        print(f'已解密：{out}')
    except (ValueError, OSError) as exc:
        sys.exit(f'失败：{exc}')


if __name__ == '__main__':
    main()
