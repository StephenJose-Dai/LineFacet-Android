"""Explicit IP-authenticated outbound UDP SIP peer routes (fixed destinations).
Optional Digest REGISTER and outbound INVITE; no PSTN media conversion or arbitrary dial-through.
"""
import ipaddress,re
from .sip_pool import NAME
from .sip_address import signal_ip, sip_host


def validate_trunk(value, account):
    name=str(value.get('name','')).strip()
    destination=str(value.get('destination','')).strip()
    if not NAME.fullmatch(name) or account(name):
        raise ValueError('中继别名无效或与分机重复')
    if not NAME.fullmatch(destination):
        raise ValueError('目标 SIP 用户无效')
    address=signal_ip(str(value.get('host','')).strip())
    port=int(value.get('port',5060));limit=int(value.get('limit',1))
    if not 1<=port<=65535 or not 1<=limit<=100:
        raise ValueError('端口或并发数无效')
    callers=value.get('callers',[])
    if not isinstance(callers,list) or not 1<=len(callers)<=1024 or any(not isinstance(n,str) or not NAME.fullmatch(n) or not account(n) for n in callers) or len(set(callers))!=len(callers):
        raise ValueError('必须明确选择允许使用中继的本地分机')
    inbound_did=str(value.get('inbound_did','')).strip();inbound_extension=str(value.get('inbound_extension','')).strip()
    if bool(inbound_did)!=bool(inbound_extension) or (inbound_did and (not NAME.fullmatch(inbound_did) or not NAME.fullmatch(inbound_extension) or not account(inbound_extension))):
        raise ValueError('入局需同时指定有效 DID 和本地分机；留空则禁止入局')
    mode=str(value.get("transport","UDP")).upper()
    if mode not in ("UDP","TCP","TLS"):raise ValueError("中继传输协议无效")
    tls_name=str(value.get("tls_name","")).strip();tls_ca=str(value.get("tls_ca","")).strip()
    if mode=="TLS" and tls_name and not re.fullmatch(r"[A-Za-z0-9.-]{1,253}",tls_name):raise ValueError("TLS 证书主机名无效")
    raw_media=value.get('media_ips',[])
    if not isinstance(raw_media,list) or len(raw_media)>32:raise ValueError('Invalid trunk media IP allowlist')
    media_ips=[]
    for entry in raw_media:
        if not isinstance(entry,str):raise ValueError('Invalid trunk media IP')
        ip=ipaddress.IPv4Address(entry.strip())
        if ip.is_unspecified or ip.is_multicast or ip==ipaddress.IPv4Address('255.255.255.255'):raise ValueError('Trunk media IP must be unicast IPv4')
        if str(ip) not in media_ips:media_ips.append(str(ip))
    from .sip_ice_relay import validate_ipv6_media_ips
    ice_media_ips=validate_ipv6_media_ips(value.get('ice_media_ips',[]))
    rtp_family=value.get('rtp_family','auto')
    if rtp_family not in ('auto','IPv4','IPv6') or (rtp_family=='IPv6' and not ice_media_ips):raise ValueError('Invalid RTP address family or missing IPv6 media allowlist')
    registration=bool(value.get('register_user'))
    extra={}
    if registration:
        u=str(value.get('register_user',''));domain=sip_host(str(value.get('register_domain','')));secret=str(value.get('register_secret',''));expiry=int(value.get('register_expires',300))
        if not NAME.fullmatch(u) or not re.fullmatch(r'(?:[A-Za-z0-9.-]{1,253}|\[[0-9A-Fa-f:]+\])(?::[0-9]{1,5})?',domain) or not 1<=len(secret)<=256 or any(ch in secret for ch in '\r\n') or not 60<=expiry<=3600:raise ValueError('注册式中继账户、域、密码或周期无效')
        extra=dict(register_user=u,register_domain=domain,register_secret=secret,register_expires=expiry)
    return dict(**extra,rtp_family=rtp_family,media_ips=media_ips,ice_media_ips=ice_media_ips,transport=mode,tls_name=tls_name,tls_ca=tls_ca,inbound_did=inbound_did,inbound_extension=inbound_extension,name=name, destination=destination, host=str(address), port=port, limit=limit, callers=list(callers), enabled=bool(value.get('enabled',False)), health_probe=bool(value.get('health_probe',False)))
