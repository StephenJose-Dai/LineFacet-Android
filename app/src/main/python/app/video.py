"""Optional LAN video, RFC 2435 RTP/JPEG type 1 (baseline 4:2:0).
No camera is opened until the user explicitly accepts video and SDP succeeds.
No H.264, video SRTP, ICE or camera access before call acceptance.
"""
import ipaddress, re, secrets, socket, struct, threading, time

MAX_FRAME = 2 * 1024 * 1024
MAX_WIDTH, MAX_HEIGHT = 1280, 720
PT = 26
_LAN=tuple(ipaddress.IPv4Network(x) for x in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','127.0.0.0/8'))

def lan_address(host):
    try:addr=ipaddress.IPv4Address(host)
    except ValueError:return False
    return any(addr in network for network in _LAN)


def media_layout(sdp):
    """Return bounded SDP media sections; never echo attributes blindly."""
    sections=[];session=[]
    for raw in sdp.splitlines():
        line=raw.strip()
        if line.startswith('m='):
            fields=line[2:].split()
            if len(fields)<4 or len(sections)>=16 or any(not re.fullmatch(r'[A-Za-z0-9/_.+\-]+',x) for x in fields):raise ValueError('无效 SDP 媒体描述')
            if not fields[1].isdigit() or not 0<=int(fields[1])<=65535:raise ValueError('无效 SDP 媒体端口')
            sections.append([fields,[]])
        elif sections:sections[-1][1].append(line)
        else:session.append(line)
    return session,sections


def video_offer(host, port):
    if not 1<=int(port)<=65535:raise ValueError('视频 RTP 端口无效')
    host=str(ipaddress.IPv4Address(host))
    if not lan_address(host):raise ValueError('仅支持局域网视频地址')
    return f'm=video {int(port)} RTP/AVP 26\r\nc=IN IP4 {host}\r\na=rtpmap:26 JPEG/90000\r\na=sendrecv\r\n'


def parse_video(sdp):
    session,sections=media_layout(sdp)
    def conn(lines):
        return next((x[9:] for x in lines if x.startswith('c=IN IP4 ')),None)
    def direction(lines):
        return next((x[2:] for x in lines if x in ('a=sendrecv','a=sendonly','a=recvonly','a=inactive')),None)
    for i,(fields,lines) in enumerate(sections):
        if fields[0]!='video':continue
        if not int(fields[1]) or fields[2]!='RTP/AVP' or '26' not in fields[3:]:return None
        if (direction(lines) or direction(session) or 'sendrecv')!='sendrecv':return None
        if any(x.startswith(('a=crypto:','a=ice-','a=rtcp-mux','a=fingerprint:')) for x in session+lines):return None
        if any(x.startswith('a=rtpmap:26 ') and x.upper()!='A=RTPMAP:26 JPEG/90000' for x in lines):return None
        try:addr=ipaddress.IPv4Address(conn(lines) or conn(session) or '')
        except ValueError:return None
        if not lan_address(str(addr)):return None
        return {'host':str(addr),'port':int(fields[1]),'index':i}
    return None


def answer_layout(audio_sdp, offer_sdp, video=None):
    """Preserve m-line ordering; reject unsupported streams with port zero."""
    _,sections=media_layout(offer_sdp)
    start,sep,body=audio_sdp.partition('m=audio ')
    if not sep:raise ValueError('缺少本地音频描述')
    audio=sep+body;out=[start];selected=False
    for i,(fields,lines) in enumerate(sections):
        if fields[0]=='audio' and not selected:
            out.append(audio);selected=True
        elif video and i==video['index']:
            out.append(video_offer(video['local_host'],video['local_port']))
        else:out.append('m='+fields[0]+' 0 '+fields[2]+' '+fields[3]+'\r\n')
    if not selected:raise ValueError('对端未提供音频')
    return ''.join(out)


def jpeg_parts(data):
    if not isinstance(data,bytes) or not data.startswith(b'\xff\xd8') or not data.endswith(b'\xff\xd9') or len(data)>MAX_FRAME:raise ValueError('JPEG 帧无效')
    pos=2;tables={};huffman=[];width=height=None;scan=None
    while pos+4<=len(data):
        if data[pos]!=255:raise ValueError('JPEG marker 无效')
        marker=data[pos+1];size=int.from_bytes(data[pos+2:pos+4],'big');end=pos+2+size
        if size<2 or end>len(data):raise ValueError('JPEG 段截断')
        value=data[pos+4:end]
        if marker==0xdb:
            for off in range(0,len(value),65):
                v=value[off:off+65]
                if len(v)!=65 or v[0] not in (0,1):raise ValueError('只支持 8 位双量化表')
                tables[v[0]]=v[1:]
        elif marker==0xc0:
            if len(value)!=15 or value[0]!=8 or value[5:]!=b'\x03\x01\x22\x00\x02\x11\x01\x03\x11\x01':raise ValueError('只支持 baseline JPEG 4:2:0')
            height,width=struct.unpack_from('!HH',value,1)
        elif marker==0xc4:huffman.append(data[pos:end])
        elif marker==0xda:
            if value!=b'\x03\x01\x00\x02\x11\x03\x11\x00\x3f\x00':raise ValueError('不支持自定义 JPEG 扫描')
            scan=data[end:-2];break
        elif marker not in (*range(0xe0,0xf0),0xfe):raise ValueError('不支持 JPEG 扩展或重启标记')
        pos=end
    if set(tables)!={0,1} or not width or not height or width%8 or height%8 or width>MAX_WIDTH or height>MAX_HEIGHT or not scan:raise ValueError('JPEG 参数不完整或超出范围')
    return width,height,tables[0]+tables[1],b''.join(huffman),scan


def encode_image(frame):
    import cv2
    frame=cv2.resize(frame,(320,240))
    ok,data=cv2.imencode('.jpg',frame,[cv2.IMWRITE_JPEG_QUALITY,65,cv2.IMWRITE_JPEG_OPTIMIZE,0,cv2.IMWRITE_JPEG_PROGRESSIVE,0])
    if not ok:raise RuntimeError('视频编码失败')
    return data.tobytes()


def huffman_tables():
    import numpy as np
    return jpeg_parts(encode_image(np.zeros((240,320,3),dtype=np.uint8)))[3]


def packetize(jpeg, seq, ts, ssrc, standard_huffman):
    w,h,qt,huff,scan=jpeg_parts(jpeg)
    if huff!=standard_huffman:raise ValueError('不支持自定义 Huffman 表')
    for off in range(0,len(scan),1000):
        last=off+1000>=len(scan)
        header=b'\x00'+off.to_bytes(3,'big')+bytes((1,255,w//8,h//8))
        if not off:header+=b'\x00\x00\x00\x80'+qt
        yield struct.pack('!BBHII',0x80,PT|(0x80 if last else 0),seq&65535,ts&0xffffffff,ssrc)+header+scan[off:off+1000]
        seq+=1


def segment(marker, data):return bytes((255,marker))+struct.pack('!H',len(data)+2)+data


def rebuild(w,h,qt,huffman,scan):
    return (b'\xff\xd8'+segment(0xdb,b'\x00'+qt[:64])+segment(0xdb,b'\x01'+qt[64:])+
            segment(0xc0,b'\x08'+struct.pack('!HH',h,w)+b'\x03\x01\x22\x00\x02\x11\x01\x03\x11\x01')+
            huffman+segment(0xda,b'\x03\x01\x00\x02\x11\x03\x11\x00\x3f\x00')+scan+b'\xff\xd9')


class Assembler:
    def __init__(self,huffman):self.huffman=huffman;self.key=None;self.scan=bytearray();self.params=None
    def push(self,packet):
        if not 20<=len(packet)<=1500 or packet[0]!=0x80 or packet[1]&127!=PT:return None
        _,flags,seq,ts,ssrc=struct.unpack_from('!BBHII',packet)
        key=(ssrc,ts);offset=int.from_bytes(packet[13:16],'big');typ,q,w,h=packet[16:20];w*=8;h*=8
        if typ!=1 or q!=255 or not 0<w<=MAX_WIDTH or not 0<h<=MAX_HEIGHT:return None
        if offset==0:
            if self.key==key:return None
            if len(packet)<153 or packet[20:24]!=b'\x00\x00\x00\x80':return None
            self.key=key;self.params=(w,h,packet[24:152]);self.scan=bytearray();payload=packet[152:]
        else:
            if self.key!=key or offset!=len(self.scan) or self.params is None or self.params[:2]!=(w,h):return None
            payload=packet[20:]
        if len(self.scan)+len(payload)>MAX_FRAME:self.params=None;return None
        self.scan.extend(payload)
        if flags&128 and self.params:
            scan=bytes(self.scan);params=self.params;self.params=None
            if re.search(b'\xff(?!\x00)',scan):return None
            return rebuild(*params,self.huffman,scan)
        return None


class VideoSession:
    """Bound UDP socket; explicit start with a camera index or injected frame source."""
    def __init__(self):
        self.sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);self.sock.bind(('',0));self.sock.settimeout(.1)
        self.stop=threading.Event();self.threads=[];self.remote=None;self.latest=None;self.local=None;self.error='';self.capture=None;self.paused=False
    @property
    def port(self):return self.sock.getsockname()[1]
    def start(self,peer,camera=0,source=None):
        if self.threads or self.stop.is_set():raise RuntimeError('视频会话已开始或关闭')
        self.remote=(str(ipaddress.IPv4Address(peer['host'])),int(peer['port']))
        if not lan_address(self.remote[0]) or not 1<=self.remote[1]<=65535:raise ValueError('非局域网或无效视频端口')
        huffman=huffman_tables()
        if source is None:
            import cv2
            self.capture=cv2.VideoCapture(int(camera))
            if self.stop.is_set() or not self.capture.isOpened():self.close();raise RuntimeError('视频已取消或无法打开摄像头')
            self.capture.set(cv2.CAP_PROP_FRAME_WIDTH,320);self.capture.set(cv2.CAP_PROP_FRAME_HEIGHT,240)
            def source():
                ok,frame=self.capture.read()
                if not ok:raise RuntimeError('摄像头读取失败')
                return frame
        def send():
            seq=secrets.randbelow(65536);ts=secrets.randbits(32);ssrc=secrets.randbits(32)
            try:
                while not self.stop.is_set():
                    if not self.paused:
                        data=encode_image(source());self.local=data
                        for packet in packetize(data,seq,ts,ssrc,huffman):
                            if self.stop.is_set() or self.paused:break
                            self.sock.sendto(packet,self.remote);seq=(seq+1)&65535
                        ts=(ts+9000)&0xffffffff
                    self.stop.wait(.1)
            except Exception as exc:
                if not self.stop.is_set():self.error=str(exc);self.stop.set()
            finally:
                if self.capture:self.capture.release()
        def receive():
            assembler=Assembler(huffman)
            while not self.stop.is_set():
                try:p,addr=self.sock.recvfrom(2048)
                except socket.timeout:continue
                except OSError:break
                if addr==self.remote and not self.paused:
                    jpeg=assembler.push(p)
                    if jpeg:self.latest=jpeg
        self.threads=[threading.Thread(target=fn,daemon=True) for fn in (send,receive)]
        for t in self.threads:t.start()
    def close(self):
        self.stop.set();self.sock.close()
        for t in self.threads:
            if t is not threading.current_thread() and t.is_alive():t.join(1)
        if self.capture and not self.threads:self.capture.release()
