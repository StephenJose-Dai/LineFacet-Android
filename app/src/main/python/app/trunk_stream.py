"""One persistent outbound SIP stream per configured TCP/TLS trunk.
Only the I/O thread touches the socket; the registrar enqueues bounded writes.
"""
import queue
import secrets
import threading
from .sip_transport import SipStream


class TrunkStream:
    def __init__(self, core, config):
        self.core=core;self.config=config;self.stop=threading.Event();self.thread=None
    def start(self):
        self.thread=threading.Thread(target=self.run,daemon=True);self.thread.start()
    def close(self):
        self.stop.set()
        if self.thread:self.thread.join(5)
    def run(self):
        from .sip_server import Peer
        from .trunk_registration import Registration
        c=self.config;name=c['name'];mode=c['transport']
        while not self.stop.is_set():
            stream=None;peer=None;out=queue.Queue(maxsize=128);alive=threading.Event()
            def send(data,alive=alive,out=out):
                if not alive.is_set():raise OSError('中继连接已关闭')
                try:out.put_nowait(data)
                except queue.Full:raise OSError('中继发送队列已满') from None
            try:
                stream=SipStream(c['host'],c['port'],2,mode=='TLS',c.get('tls_ca') or None,c.get('tls_name') or c['host'])
                peer=Peer(mode,stream.address,send,secrets.token_hex(12));alive.set()
                with self.core.lock:
                    if self.stop.is_set():break
                    self.core.stream_peers[name]=peer
                    if c.get('register_user'):
                        r=Registration(c);r.peer_key=peer.key;self.core.registrations[name]=r
                while not self.stop.is_set():
                    for _ in range(16):
                        try:data=out.get_nowait()
                        except queue.Empty:break
                        stream.sendto(data,peer.address)
                    result=stream.poll()
                    if result:self.core.receive(peer,result[0])
                    else:self.stop.wait(.01)
            except (OSError,ValueError,RuntimeError):pass
            finally:
                alive.clear()
                if stream:stream.close()
                if peer:
                    with self.core.lock:
                        if self.core.stream_peers.get(name) is peer:
                            self.core.stream_peers.pop(name,None);self.core.probes.pop(name,None);self.core.health.pop(name,None)
                            r=self.core.registrations.get(name)
                            if r:r.until=0;r.pending=None;r.status='down'
                            for call,d in list(self.core.dialogs.items()):
                                if peer.key in (d['a'].key,d['b'].key):self.core.drop_dialog(call)
                        self.core.disconnected(peer)
            self.stop.wait(2)
