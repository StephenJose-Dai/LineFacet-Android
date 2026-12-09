"""Optional reference-based normalized LMS echo reduction (8/16 kHz mono).

Uses the actual post-volume playback samples, not an unrelated microphone
signal. This is a linear acoustic-path filter; not a complete WebRTC AEC with
nonlinear suppression, delay search or asynchronous clock drift correction.
"""

class EchoCanceller:
    def __init__(self, sample_rate=8000, tail_ms=128):
        if sample_rate not in (8000,16000) or tail_ms not in (64,128):
            raise ValueError('回声消除支持8/16 kHz，尾长64或128ms')
        try:import numpy as np
        except ImportError as exc:raise RuntimeError('回声消除需要 numpy 依赖') from exc
        self.np=np;self.frame_samples=sample_rate//50;self.taps=sample_rate*tail_ms//1000
        self.weights=np.zeros(self.taps,dtype=np.float32);self.history=np.zeros(2*self.taps,dtype=np.float32)
        self.closed=False;self.reset()

    def reset(self):
        self.weights.fill(0);self.history.fill(0);self.index=0;self.last_seq=None
        self.ref_power=0.;self.mic_power=0.;self.error_power=0.

    def process(self, reference, microphone, sequence):
        if self.closed:raise RuntimeError('回声消除器已关闭')
        if len(reference)!=len(microphone) or len(microphone)!=self.frame_samples*2:
            raise ValueError('回声消除音频帧长度不匹配')
        if self.last_seq is not None and sequence!=self.last_seq+1:self.reset()
        self.last_seq=sequence;np=self.np
        ref=np.frombuffer(reference,dtype='<i2').astype(np.float32)/32768
        mic=np.frombuffer(microphone,dtype='<i2').astype(np.float32)/32768
        out=np.empty_like(mic);n=self.taps;hist=self.history;weights=self.weights;idx=self.index
        for i,(x,y) in enumerate(zip(ref,mic)):
            idx=(idx-1)%n;hist[idx]=hist[idx+n]=x;u=hist[idx:idx+n]
            prediction=float(np.dot(weights,u));err=float(y)-prediction
            self.ref_power=.995*self.ref_power+.005*float(x)**2
            self.mic_power=.995*self.mic_power+.005*float(y)**2
            self.error_power=.995*self.error_power+.005*err**2
            # Freeze adaptation for near-end dominant speech; do not gate or mute speech.
            power=float(np.dot(u,u))
            if self.ref_power>1e-6 and power>1e-5 and self.mic_power<max(5*self.ref_power,.0001):
                weights+=np.float32(.35*err/(power+.001))*u
            # A diverging/unreliable filter must not amplify the microphone signal.
            out[i]=err if abs(err)<=max(.06,2*abs(float(y))) else y
        self.index=idx
        return np.clip(np.rint(out*32768),-32768,32767).astype('<i2').tobytes()

    def close(self):
        self.reset();self.closed=True
