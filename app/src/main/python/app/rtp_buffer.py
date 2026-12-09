"""Small bounded G.711 reorder buffer. This is not an adaptive RTP/RTCP engine.

Uses an initial hold and a bounded gap timeout. The audio device clocks playback;
missing packets are represented as silence only when a later packet establishes
that a short sequence gap exists. Long gaps resynchronize, never allocate a large
silence burst. All PCM is 8 kHz signed 16-bit mono.
"""
import time


class ReorderBuffer:
    def __init__(self, delay=.04, capacity=12, clock=time.monotonic, gap_factory=bytes):
        self.delay=delay; self.capacity=capacity; self.clock=clock;self.gap_factory=gap_factory
        self.pending={}; self.expected=None; self.ssrc=None
        self.started=False; self.first_at=None; self.frame_bytes=320
        self.duplicates=0; self.lost=0; self.resyncs=0

    def push(self, pcm, meta):
        seq=meta['sequence']; src=meta['ssrc']; at=self.clock()
        if self.ssrc is None:self.ssrc=src
        if src!=self.ssrc:return False
        if self.expected is None:
            self.expected=seq; self.first_at=at
        delta=(seq-self.expected)&65535
        if delta>=32768:
            if not self.started and 65536-delta<self.capacity:
                self.expected=seq
            else:
                self.duplicates+=1;return False
        elif delta>=self.capacity:
            self.pending.clear();self.expected=seq;self.first_at=at;self.started=False;self.resyncs+=1
        if seq in self.pending:
            self.duplicates+=1;return False
        if len(self.pending)>=self.capacity:return False
        self.pending[seq]=(at,pcm,meta if pcm is None else None)
        return True

    def drain(self, on_event=None):
        at=self.clock();result=[]
        if self.expected is None:return result
        if not self.started:
            if at-self.first_at<self.delay:return result
            self.started=True
        while self.pending:
            item=self.pending.pop(self.expected,None)
            if item is not None:
                _,pcm,event=item
                if pcm is not None:self.frame_bytes=len(pcm);result.append(pcm)
                elif on_event:on_event(event)
            else:
                oldest=min(item[0] for item in self.pending.values())
                if at-oldest<self.delay:break
                distance=min((seq-self.expected)&65535 for seq in self.pending)
                if distance>3:
                    self.resyncs+=1;self.lost+=distance
                    self.expected=(self.expected+distance)&65535
                    continue
                self.lost+=1;result.append(self.gap_factory(self.frame_bytes))
            self.expected=(self.expected+1)&65535
        return result
