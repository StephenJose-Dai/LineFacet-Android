"""Authenticated recording metadata; legacy plaintext is read-only compatible."""
import json, os, secrets, tempfile
from pathlib import Path
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.exceptions import InvalidTag

LEGACY = ('call_info.json', 'call.log')
ENCRYPTED = tuple(n + '.nlmeta' for n in LEGACY)
MAGIC = b'NLMETA1'
LIMIT = 16 * 1024 * 1024

def _check(name):
    if name not in LEGACY: raise ValueError('非法录音元数据文件名')

def _read(path):
    if path.is_symlink(): raise ValueError('录音元数据路径不安全')
    if not path.exists(): raise FileNotFoundError(path)
    if not path.is_file(): raise ValueError('录音元数据路径不安全')
    with path.open('rb') as f:
        data=f.read(LIMIT+len(MAGIC)+29)
    if len(data)>LIMIT+len(MAGIC)+28: raise ValueError('录音元数据过大')
    return data

def decode(name, blob, key):
    _check(name)
    if len(blob)<len(MAGIC)+28 or not blob.startswith(MAGIC): raise ValueError('加密元数据格式无效')
    pos=len(MAGIC)
    try: data=AESGCM(key).decrypt(blob[pos:pos+12],blob[pos+12:],MAGIC+name.encode())
    except InvalidTag as exc: raise ValueError('录音元数据密钥错误或文件已损坏') from exc
    if len(data)>LIMIT: raise ValueError('录音元数据过大')
    return data

def read(folder, name, key):
    _check(name); folder=Path(folder); enc=folder/(name+'.nlmeta')
    if enc.exists() or enc.is_symlink(): return decode(name,_read(enc),key)
    data=_read(folder/name)
    if len(data)>LIMIT: raise ValueError('录音元数据过大')
    return data

def write(folder, name, data, key):
    _check(name);folder=Path(folder)
    if len(data)>LIMIT: raise ValueError('录音元数据过大')
    target=folder/(name+'.nlmeta')
    if target.is_symlink(): raise ValueError('录音元数据路径不安全')
    nonce=secrets.token_bytes(12); blob=MAGIC+nonce+AESGCM(key).encrypt(nonce,data,MAGIC+name.encode())
    fd,tmp=tempfile.mkstemp(prefix='.meta-',suffix='.part',dir=folder)
    try:
        with os.fdopen(fd,'wb') as f:
            f.write(blob);f.flush();os.fsync(f.fileno())
        os.replace(tmp,target)
    finally:
        if os.path.exists(tmp):os.unlink(tmp)

def write_info(folder, info, key):
    write(folder,'call_info.json',json.dumps(info,ensure_ascii=False,indent=2).encode(),key)

def read_info(folder,key):
    return json.loads(read(folder,'call_info.json',key))

def append_log(folder,text,key):
    try: existing=read(folder,'call.log',key)
    except FileNotFoundError: existing=b''
    # Refuse corruption rather than silently discarding existing audit history.
    write(folder,'call.log',existing+text.encode(),key)

def migrate(folder,key):
    """Idempotent conversion; only unlink originals after verified encryption.
    If a previous run left both copies, require matching data before deletion.
    """
    folder=Path(folder)
    if folder.is_symlink() or not folder.is_dir() or any(folder.glob('*.part')): raise ValueError('录音目录不安全或录音尚未完成')
    count=0
    for name in LEGACY:
        old=folder/name; enc=folder/(name+'.nlmeta')
        if not old.exists() and not old.is_symlink():continue
        data=_read(old)
        if enc.exists() or enc.is_symlink():
            if decode(name,_read(enc),key)!=data: raise ValueError('新旧录音元数据冲突，保留原文件')
        else:write(folder,name,data,key)
        if decode(name,_read(enc),key)!=data:raise ValueError('元数据校验失败')
        if _read(old)!=data:raise ValueError('迁移期间旧元数据已变化')
        old.unlink();count+=1
    return count
