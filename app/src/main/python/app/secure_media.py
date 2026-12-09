"""Optional SRTP/SRTCP using the native libSRTP 2.7.0 ABI.
SDES AES_CM_128_HMAC_SHA1_80 only. The signaling hop must use verified TLS.
Reference ABI: https://github.com/cisco/libsrtp/blob/v2.7.0/include/srtp.h
"""
import base64, ctypes as C, ctypes.util, os, sys, threading, secrets
from pathlib import Path
from functools import lru_cache

SUITE='AES_CM_128_HMAC_SHA1_80'

class CryptoPolicy(C.Structure):
    _fields_=[('cipher_type',C.c_uint),('cipher_key_len',C.c_int),('auth_type',C.c_uint),('auth_key_len',C.c_int),('auth_tag_len',C.c_int),('sec_serv',C.c_int)]
class SSRC(C.Structure):
    _fields_=[('type',C.c_int),('value',C.c_uint)]
class Policy(C.Structure):
    _fields_=[('ssrc',SSRC),('rtp',CryptoPolicy),('rtcp',CryptoPolicy),('key',C.c_void_p),('keys',C.c_void_p),('num_master_keys',C.c_ulong),('deprecated_ekt',C.c_void_p),('window_size',C.c_ulong),('allow_repeat_tx',C.c_int),('enc_xtn_hdr',C.c_void_p),('enc_xtn_hdr_count',C.c_int),('next',C.c_void_p)]

_gate=threading.Lock()
def _api(lib,name,result,*args):
    f=getattr(lib,name);f.restype=result;f.argtypes=args;return f

def _check(status):
    if status:raise ValueError(f'SRTP 数据保护失败（{status}）')

@lru_cache(maxsize=1)
def _library():
    explicit=os.environ.get('NEXUS_SRTP_DLL')
    if explicit:
        path=Path(explicit)
        if not path.is_absolute() or not path.is_file():raise RuntimeError('NEXUS_SRTP_DLL 必须指向可信库的绝对路径')
        source=str(path)
    elif sys.platform=='win32':raise RuntimeError('请安装可信 libSRTP 2.7.0 DLL 并配置 NEXUS_SRTP_DLL')
    else:source=ctypes.util.find_library('srtp2')
    if not source:raise RuntimeError('缺少 libSRTP 2.7.0')
    lib=C.CDLL(source);p=C.c_void_p;i=C.c_int
    version=_api(lib,'srtp_get_version_string',C.c_char_p)()
    if version!=b'libsrtp2 2.7.0':raise RuntimeError('仅支持已核对 ABI 的 libSRTP 2.7.0')
    _check(_api(lib,'srtp_init',i)())
    _api(lib,'srtp_create',i,C.POINTER(p),C.POINTER(Policy));_api(lib,'srtp_dealloc',i,p)
    # The RTCP default is also AES-CM-128/HMAC-SHA1-80.
    _api(lib,'srtp_crypto_policy_set_rtp_default',None,C.POINTER(CryptoPolicy))
    _api(lib,'srtp_crypto_policy_set_rtcp_default',None,C.POINTER(CryptoPolicy))
    for name in ('srtp_protect','srtp_unprotect','srtp_protect_rtcp','srtp_unprotect_rtcp'):_api(lib,name,i,p,p,C.POINTER(i))
    return lib

def library():
    with _gate:return _library()

def new_key():return secrets.token_bytes(30)
def crypto_line(key):
    if not isinstance(key,bytes) or len(key)!=30:raise ValueError('SRTP key length')
    return 'a=crypto:1 '+SUITE+' inline:'+base64.b64encode(key).decode('ascii')+'\r\n'

def parse_crypto(lines):
    if len(lines)!=1:raise ValueError('仅支持单个 SRTP crypto 描述')
    parts=lines[0].split()
    if len(parts)!=3 or parts[:2]!=['1',SUITE] or not parts[2].startswith('inline:'):raise ValueError('不支持的 SRTP 密钥协商')
    try:key=base64.b64decode(parts[2][7:],validate=True)
    except (ValueError,TypeError):raise ValueError('无效 SRTP 密钥') from None
    if len(key)!=30:raise ValueError('无效 SRTP 密钥长度')
    return key

class Context:
    def __init__(self,key,outbound):
        if not isinstance(key,bytes) or len(key)!=30:raise ValueError('SRTP key length')
        self.lib=library();self.lock=threading.Lock();self.ctx=C.c_void_p()
        p=Policy();p.ssrc=SSRC(3 if outbound else 2,0);p.window_size=128
        raw=(C.c_uint8*30).from_buffer_copy(key);p.key=C.cast(raw,C.c_void_p)
        self.lib.srtp_crypto_policy_set_rtp_default(C.byref(p.rtp));self.lib.srtp_crypto_policy_set_rtcp_default(C.byref(p.rtcp))
        try:_check(self.lib.srtp_create(C.byref(self.ctx),C.byref(p)))
        finally:C.memset(raw,0,30)
    def _transform(self,data,protect,rtcp):
        if not isinstance(data,bytes) or not (8 if rtcp else 12)<=len(data)<=16384:raise ValueError('无效 SRTP 包长度')
        buf=C.create_string_buffer(data,len(data)+64);n=C.c_int(len(data));name='srtp_'+('protect' if protect else 'unprotect')+('_rtcp' if rtcp else '')
        with self.lock:
            if not self.ctx:raise RuntimeError('SRTP 已关闭')
            _check(getattr(self.lib,name)(self.ctx,buf,C.byref(n)))
        if not 0<n.value<=len(buf):raise ValueError('无效 SRTP 输出长度')
        return buf.raw[:n.value]
    def close(self):
        with self.lock:
            if self.ctx:self.lib.srtp_dealloc(self.ctx);self.ctx=C.c_void_p()

class Pair:
    def __init__(self,local_key,remote_key):
        if local_key==remote_key:raise ValueError('SRTP 收发必须使用不同密钥')
        self.tx=Context(local_key,True)
        try:self.rx=Context(remote_key,False)
        except Exception:self.tx.close();raise
    def protect(self,data,rtcp=False):return self.tx._transform(data,True,rtcp)
    def unprotect(self,data,rtcp=False):return self.rx._transform(data,False,rtcp)
    def close(self):self.tx.close();self.rx.close()
