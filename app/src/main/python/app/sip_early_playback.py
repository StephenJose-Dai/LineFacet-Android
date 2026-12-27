"""Receive-only provisional G.711 audio on the already reserved RTP socket.
No microphone, outgoing RTP, RTCP, ICE or SRTP. Final dialog owns the socket.
"""
import queue
import select
import struct
import threading
import time
from .sip import parse_sdp_audio, parse_rtp, mulaw_to_linear, alaw_to_linear
from .rtp_buffer import ReorderBuffer

class EarlyPlayback:
    def __init__(self, reservation, output_device, payloads, *, backend=None, pcm_sink=None):
        self.reservation=reservation;self.device=output_device;self.payloads=tuple(p for p in payloads if p in (0,8));self.backend=backend;self.pcm_sink=pcm_sink
        self.stop=threading.Event();self.thread=None;self.stream=None;self.remote=None;self.tag=None;self.signature=None;self.error=None;self.frames=queue.Queue(20);self.remainder=b'';self.bytes_received=0;self.heard_at=None

    def response(self,status,headers,body,peer):
        if status>=200:
            self.close();return
        if status!=183 or self.thread or not self.payloads or '100rel' in headers.get('require','').lower():return
        try:
            from .sip_server import tag
            if headers.get('content-type','').split(';')[0].strip().lower()!='application/sdp' or not tag(headers.get('to','')):return
            if len([l for l in body.splitlines() if l.startswith('m=')])!=1 or any(l.startswith(('a=ice-','a=candidate:','a=crypto:','a=fingerprint:','a=setup:','a=rtcp-mux','a=group:')) for l in body.splitlines()):return
            d=parse_sdp_audio(body,self.payloads,allow_direction=True)
            if d['direction'] not in ('sendrecv','sendonly') or d['host']!=peer[0] or self.reservation.rtp is None:return
            self.remote=(d['host'],d['port']);self.tag=tag(headers['to']);self.signature=(self.tag,self.remote,d['payload_type'])
            self.allowed=d['negotiated_payloads'];self.socket=self.reservation.rtp
            if self.backend is None:
                import sounddevice
                self.backend=sounddevice
            self.stop.clear();self.stream=self.backend.RawOutputStream(device=self.device,samplerate=8000,channels=1,dtype='int16',blocksize=160,callback=self.play)
            self.stream.start();self.thread=threading.Thread(target=self.run,daemon=True);self.thread.start()
        except Exception as exc:
            self.error=type(exc).__name__;self.close()

    def play(self,outdata,frames,timing,status):
        needed=frames*2;data=self.remainder
        while len(data)<needed:
            try:data+=self.frames.get_nowait()
            except queue.Empty:break
        self.remainder=data[needed:];outdata[:]=data[:needed].ljust(needed,b'\0')

    def run(self):
        buf=ReorderBuffer(gap_factory=lambda _:b'')
        while not self.stop.is_set():
            try:
                if select.select([self.socket],[],[],.02)[0]:
                    raw,addr=self.socket.recvfrom(4096)
                    if addr==self.remote:
                        try:
                            m=parse_rtp(raw,self.allowed)
                            if 0<len(m['payload'])<=1600:
                                decode=mulaw_to_linear if m['payload_type']==0 else alaw_to_linear
                                values=[decode(v) for v in m['payload']];pcm=struct.pack('<'+'h'*len(values),*values)
                                if max(values)-min(values)>600:self.heard_at=time.monotonic() # not just silence
                                if buf.push(pcm,m):self.bytes_received+=len(pcm)
                        except ValueError:pass
                for pcm in buf.drain():
                    if not pcm:continue
                    if self.pcm_sink:
                        try:self.pcm_sink(pcm)
                        except Exception as exc:self.error='Early recording: '+type(exc).__name__
                    try:self.frames.put_nowait(pcm)
                    except queue.Full:
                        try:self.frames.get_nowait();self.frames.put_nowait(pcm)
                        except (queue.Empty,queue.Full):pass
            except OSError:
                self.error='RTP receive failed';break

    def close(self):
        self.stop.set()
        if self.thread:
            self.thread.join(1)
            if self.thread.is_alive():raise RuntimeError('Early RTP receiver did not stop')
            self.thread=None
        if self.stream:
            try:self.stream.stop()
            except Exception as exc:self.error=type(exc).__name__
            try:self.stream.close()
            except Exception as exc:self.error=type(exc).__name__
            self.stream=None
        self.remainder=b''
        while True:
            try:self.frames.get_nowait()
            except queue.Empty:break
