"""Restricted RFC 4733 receive support for the cellular gateway (8 kHz, 0-11).
Only a completed single event is actionable; no RFC 2198 redundancy or long segments.
"""
import re
import struct

DIGITS='0123456789*#'


def negotiate(description, text):
    """Find one dynamic telephone-event payload and an offered supported event set."""
    for pt in description['payloads']:
        if not 96 <= pt <= 127 or description['codecs'].get(pt,'').lower() not in ('telephone-event/8000','telephone-event/8000/1'):
            continue
        values=re.findall(r'^a=fmtp:'+str(pt)+r'[ \t]+([^\r\n]+)',text,re.M)
        if len(values)>1:raise ValueError('duplicate telephone-event fmtp')
        if not values:return pt,tuple(range(12))
        events=set()
        for term in values[0].strip().split(','):
            if not re.fullmatch(r'\d{1,3}(?:-\d{1,3})?',term):raise ValueError('invalid telephone-event range')
            bounds=list(map(int,term.split('-')));lo,hi=bounds[0],bounds[-1]
            if not 0<=lo<=hi<=255:raise ValueError('invalid telephone-event range')
            events.update(range(lo,hi+1))
        supported=tuple(sorted(events & set(range(12))))
        if supported:return pt,supported
    return None,()


def answer_sdp(body,pt,events):
    if pt is None:return body
    lines=body.splitlines()
    for i,line in enumerate(lines):
        if line.startswith('m=audio '):lines[i]=line+' '+str(pt);break
    lines.extend((f'a=rtpmap:{pt} telephone-event/8000',f'a=fmtp:{pt} '+','.join(map(str,events))))
    return '\r\n'.join(lines)+'\r\n'


class CompletedEvents:
    def __init__(self,events):
        self.events=frozenset(events);self.seen=set();self.source=None
    def accept(self,meta):
        if len(meta['payload'])!=4:return None
        event,flags,duration=struct.unpack('!BBH',meta['payload'])
        # Only end reports for a single short DTMF event, no reserved flag.
        if event not in self.events or flags&0x40 or not flags&0x80 or not 320<=duration<=8000:return None
        if self.source is None:self.source=meta['ssrc']
        if self.source!=meta['ssrc']:return None
        stamp=meta['timestamp']
        if stamp in self.seen or len(self.seen)>=256:return None
        self.seen.add(stamp)
        return DIGITS[event]
