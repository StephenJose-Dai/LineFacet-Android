"""Optional native mono speech codecs. Explicit DLL paths on Windows.

PCM is signed 16-bit little endian at 16 kHz; RTP G.722 uses an 8 kHz
clock and Opus uses a 48 kHz clock (RFC 3551 / RFC 7587).
No third party binary is bundled or downloaded at runtime.
"""
import ctypes as C
import ctypes.util
import os
import sys
from pathlib import Path

SAMPLE_RATE=16000
CLOCKS={9:8000,111:48000}
_NAMES={9:('spandsp','NEXUS_SPANDSP_DLL'),111:('opus','NEXUS_OPUS_DLL')}


def library(pt):
    name,variable=_NAMES[pt]
    explicit=os.environ.get(variable)
    if explicit:
        path=Path(explicit)
        if not path.is_absolute() or not path.is_file():raise RuntimeError(f'{variable} 必须为已安装可信库的绝对路径')
        source=str(path)
    elif sys.platform=='win32':
        raise RuntimeError(f'请安装可信 {name} DLL 并配置 {variable}')
    else:
        source=ctypes.util.find_library(name)
        if not source:raise RuntimeError(f'缺少 {name} 动态库')
    try:return C.CDLL(source)
    except OSError as exc:raise RuntimeError(f'无法加载 {name} 动态库：{exc}') from exc


def _api(lib,name,result,*args):
    f=getattr(lib,name);f.restype=result;f.argtypes=args;return f


class Codec:
    def __init__(self,pt):
        self.pt=pt;self.enc=self.dec=None;self.lib=library(pt)
        p=C.c_void_p; i=C.c_int; b=C.POINTER(C.c_uint8); s=C.POINTER(C.c_int16)
        try:
            if pt==9:
                self.free_enc=_api(self.lib,'g722_encode_free',i,p)
                self.free_dec=_api(self.lib,'g722_decode_free',i,p)
                self.encode_fn=_api(self.lib,'g722_encode',i,p,b,s,i)
                self.decode_fn=_api(self.lib,'g722_decode',i,p,s,b,i)
                self.enc=_api(self.lib,'g722_encode_init',p,p,i,i)(None,64000,0)
                self.dec=_api(self.lib,'g722_decode_init',p,p,i,i)(None,64000,0)
            elif pt==111:
                self.free_enc=_api(self.lib,'opus_encoder_destroy',None,p)
                self.free_dec=_api(self.lib,'opus_decoder_destroy',None,p)
                self.encode_fn=_api(self.lib,'opus_encode',i,p,s,i,b,C.c_int32)
                self.decode_fn=_api(self.lib,'opus_decode',i,p,b,C.c_int32,s,i,i)
                err=i();self.enc=_api(self.lib,'opus_encoder_create',p,C.c_int32,i,i,C.POINTER(i))(SAMPLE_RATE,1,2048,C.byref(err))
                if err.value:raise RuntimeError(f'Opus encoder: {err.value}')
                self.dec=_api(self.lib,'opus_decoder_create',p,C.c_int32,i,C.POINTER(i))(SAMPLE_RATE,1,C.byref(err))
                if err.value:raise RuntimeError(f'Opus decoder: {err.value}')
            if not self.enc or not self.dec:raise RuntimeError('无法初始化音频编解码器')
        except Exception:
            self.close();raise

    def encode(self,pcm):
        if not self.enc:raise RuntimeError('编码器已关闭')
        if len(pcm)!=640:raise ValueError('高清语音发送必须为20ms 16kHz PCM')
        samples=(C.c_int16*320).from_buffer_copy(pcm);out=(C.c_uint8*1276)()
        if self.pt==9:n=self.encode_fn(self.enc,out,samples,320)
        else:n=self.encode_fn(self.enc,samples,320,out,len(out))
        if not 0<n<=len(out):raise ValueError(f'编码失败：{n}')
        return bytes(out[:n])

    def decode(self,payload):
        if not self.dec:raise RuntimeError('解码器已关闭')
        # G.722 maximum 200ms, Opus maximum packet duration 120ms.
        maximum=1600 if self.pt==9 else 1275*6+64
        if not 1<=len(payload)<=maximum:raise ValueError('高清语音包长度无效')
        data=(C.c_uint8*len(payload)).from_buffer_copy(payload);out=(C.c_int16*3200)()
        if self.pt==9:n=self.decode_fn(self.dec,out,data,len(data))
        else:n=self.decode_fn(self.dec,data,len(data),out,1920,0)
        if not 0<n<=len(out):raise ValueError(f'解码失败：{n}')
        return C.string_at(out,n*2)

    def close(self):
        if self.enc:self.free_enc(self.enc);self.enc=None
        if self.dec:self.free_dec(self.dec);self.dec=None


def check_available(pt):
    c=Codec(pt)
    c.close()


def upsample_music(pcm):
    # Music assets are 8 kHz. Linear interpolation to 16 kHz, including loop edge.
    import array
    src=array.array('h');src.frombytes(pcm)
    out=array.array('h')
    for i,v in enumerate(src):out.extend((v,(v+src[(i+1)%len(src)])//2))
    return out.tobytes()
