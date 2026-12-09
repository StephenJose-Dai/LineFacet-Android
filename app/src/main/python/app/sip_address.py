"""Formatting for SIP URI/Via, not raw socket or SDP addresses."""
import ipaddress
import socket

def sip_host(host):
    try: ip=ipaddress.ip_address(host)
    except ValueError: return host
    return '['+str(ip)+']' if ip.version==6 else str(ip)

def hostport(host,port): return f'{sip_host(host)}:{port}'

def udp_family(host,port):
    candidates=socket.getaddrinfo(host,port,socket.AF_UNSPEC,socket.SOCK_DGRAM)
    return socket.AF_INET if any(x[0]==socket.AF_INET for x in candidates) else candidates[0][0]

def signal_ip(value, *, bind=False):
    ip=ipaddress.ip_address(value)
    if (getattr(ip,'scope_id',None) or ip.is_link_local or ip.is_multicast or getattr(ip,'ipv4_mapped',None) or (not bind and ip.is_unspecified) or str(ip)=='255.255.255.255'):
        raise ValueError('Invalid SIP signaling address')
    return ip


def peer_endpoint(peer):
    """Normalize scope-free IPv6 tuples without accepting scoped sources."""
    return peer[:2] if len(peer)==4 and peer[2:]==(0,0) else peer
