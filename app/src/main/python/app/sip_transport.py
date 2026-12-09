"""Bounded SIP framing for a single configured TCP/TLS outbound connection."""
import re
import select
import socket
import ssl
import time


class SipStream:
    LIMIT = 65507

    def __init__(self, host, port, timeout, tls=False, cafile=None, server_hostname=None):
        self.peer = (host, port)
        self.buffer = bytearray()
        self.timeout = timeout
        raw = socket.create_connection(self.peer, timeout)
        try:
            if tls:
                context = ssl.create_default_context(cafile=cafile or None)
                context.minimum_version = ssl.TLSVersion.TLSv1_2
                raw = context.wrap_socket(raw, server_hostname=server_hostname or host)
            self.sock = raw
            self.address = raw.getpeername()
        except BaseException:
            raw.close()
            raise

    def getsockname(self):
        return self.sock.getsockname()

    def settimeout(self, value):
        self.timeout = value

    def sendto(self, data, peer):
        if peer not in (self.peer, self.address):
            raise ValueError('SIP 流连接目标不匹配')
        self.sock.settimeout(max(.1, self.timeout or 0))
        self.sock.sendall(data)
        return len(data)

    def _frame(self):
        while self.buffer.startswith(b'\r\n'):
            del self.buffer[:2]
        end = self.buffer.find(b'\r\n\r\n')
        if end < 0:
            if len(self.buffer) > self.LIMIT:
                raise ValueError('SIP 流消息头过大')
            return None
        head = bytes(self.buffer[:end])
        fields = re.findall(br'(?im)^(?:content-length|l)[ \t]*:[ \t]*([^\r\n]*)', head)
        if len(fields) != 1 or not re.fullmatch(br'[0-9]{1,8}', fields[0].strip()):
            raise ValueError('SIP 流 Content-Length 无效')
        size = end + 4 + int(fields[0])
        if size > self.LIMIT:
            raise ValueError('SIP 流消息过大')
        if len(self.buffer) < size:
            return None
        result = bytes(self.buffer[:size]); del self.buffer[:size]
        return result, self.address

    def _readable(self, wait):
        return (isinstance(self.sock, ssl.SSLSocket) and self.sock.pending() > 0) or bool(select.select([self.sock], [], [], wait)[0])

    def recvfrom(self, size):
        end = time.monotonic() + self.timeout
        while True:
            frame = self._frame()
            if frame is not None:
                return frame
            wait = end - time.monotonic()
            if wait <= 0 or not self._readable(wait):
                raise socket.timeout('SIP 流等待响应超时')
            self.sock.settimeout(max(.001, end-time.monotonic()))
            data = self.sock.recv(8192)
            if not data:
                raise ConnectionError('SIP 流连接已关闭')
            self.buffer.extend(data)

    def poll(self):
        """Return a whole message only; retain partial reads for the next poll."""
        old = self.timeout
        try:
            self.timeout = .005
            return self.recvfrom(self.LIMIT)
        except socket.timeout:
            return None
        finally:
            self.timeout = old

    def close(self):
        self.sock.close()
