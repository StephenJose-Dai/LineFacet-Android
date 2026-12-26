"""Generate the V26.12.2602 tones: original melodies, synthesized, no recordings or samples. Needs numpy."""
import pathlib, sys, wave
import numpy as np
R=32000
OUT=pathlib.Path(sys.argv[1]) if len(sys.argv)>1 else pathlib.Path(__file__).resolve().parents[1]/'app/src/main/res/raw'
hz=lambda m:440*2**((m-69)/12)

def bars(m,d,partials,decay,attack=.002):
    t=np.arange(int(R*d))/R;f=hz(m)
    y=sum(a*np.sin(2*np.pi*f*k*t)*np.exp(-t*decay*q) for k,a,q in partials if f*k<R*.45)
    return y*np.minimum(1,t/attack)
def xylophone(m,d=.7):return bars(m,d,[(1,1,1),(3.93,.35,2.6),(9.2,.12,5)],7)
def musicbox(m,d=1.6):return bars(m,d,[(1,1,1),(2.01,.25,1.3),(5.4,.22,3),(8.9,.08,5)],3)
def bell(m,d=1.4):return bars(m,d,[(1,1,1),(2.0,.5,1.4),(2.76,.35,1.9),(5.4,.2,3)],3.2)
def bamboo(m,d=.9):
    y=bars(m,d,[(1,1,1),(2.8,.22,3),(6.1,.08,6)],5.5);n=int(R*.012)
    y[:n]+=np.random.default_rng(m).normal(0,.18,n)*np.linspace(1,0,n);return y
def pluck(m,d=1.5,bright=.5):
    size=int(R*d);f=hz(m);p=max(8,int(R/f));ratio=(p+.5)*f/R;n=int(size*ratio)+2;buf=np.random.default_rng(m).uniform(-1,1,p)
    k=.35+.3*(1-bright);buf=np.convolve(np.r_[buf,buf[:2]],[k/2,1-k,k/2],'valid')[:p] if p>2 else buf
    y=np.zeros(n);buf=np.r_[buf,np.zeros(p-len(buf))]
    for i in range(0,n,p):
        y[i:i+p]=buf[:len(y[i:i+p])];buf=.996*(.5*buf+.5*np.roll(buf,1))
    # the averaging filter makes the loop p+.5 samples long; resample to the exact pitch
    y=np.interp(np.arange(size)*ratio,np.arange(n),y)
    return y*np.minimum(1,np.arange(size)/(R*.002))
def pad(m,d=1.8):
    t=np.arange(int(R*d))/R;f=hz(m)
    return sum(np.sin(2*np.pi*f*x*t)*a for x,a in((1,.5),(1.003,.5),(2,.18)))*np.sin(np.pi*np.minimum(1,t/d))**.8
def pulse(m,d=.12):
    t=np.arange(int(R*d))/R;f=hz(m)
    return sum(np.sin(2*np.pi*f*k*t)/k for k in(1,3,5) if f*k<R*.45)*np.minimum(1,t/.004)*np.minimum(1,(d-t)/.03)
def sweep(a,b,d):
    t=np.arange(int(R*d))/R;f=a*(b/a)**(t/d)
    return np.sin(2*np.pi*np.cumsum(f)/R)*np.sin(np.pi*t/d)**.7
def knock(f,d=.16):
    t=np.arange(int(R*d))/R
    return (np.sin(2*np.pi*f*t)+.5*np.sin(2*np.pi*f*2.3*t))*np.exp(-t*38)*np.minimum(1,t/.001)

def place(length,events):
    y=np.zeros(int(R*length))
    for at,wave_,gain in events:
        i=int(at*R);n=min(len(wave_),len(y)-i);y[i:i+n]+=wave_[:n]*gain
    return y
def tune(voice,length,step,notes,**kw):
    """notes: (step index, midi, gain)"""
    return place(length,[(i*step,voice(m,**kw),g) for i,m,g in notes])
def write(name,y,peak=.62):
    n=int(R*.03);y=y-y.mean();y[-n:]*=np.linspace(1,0,n);y=np.tanh(1.3*y/np.abs(y).max());y*=peak/np.abs(y).max()
    with wave.open(str(OUT/(name+'.wav')),'wb') as w:w.setparams((1,2,R,0,'NONE',''));w.writeframes((y*32767).astype('<i2').tobytes())

def main():
    OUT.mkdir(parents=True,exist_ok=True)
    write('ring_xylophone',tune(xylophone,6,.15,[(i+o,m,g) for o in(0,18) for i,m,g in[(0,67,1),(1,74,.7),(3,71,.9),(4,79,1),(6,76,.8),(7,71,.6),(9,69,.9),(10,76,.7),(12,74,1),(13,83,.8)]]))
    write('ring_musicbox',tune(musicbox,7.6,.24,[(0,84,1),(1,79,.6),(2,88,.9),(3,86,.7),(5,83,.9),(6,79,.6),(7,86,.9),(9,81,1),(10,76,.6),(11,84,.9),(12,83,.7),(14,79,1),(15,74,.6),(16,83,.8),(18,84,1),(18,76,.5),(18,72,.5)]))
    write('ring_guitar',tune(pluck,7,.2,[(i+o,m,g) for o,c in((0,(45,57,60,64,69)),(8,(41,57,60,65,69)),(16,(43,55,59,62,67))) for i,m,g in zip((0,1,2,3,4,5,6),(c[0],c[1],c[2],c[3],c[4],c[3],c[2]),(1,.7,.7,.8,1,.7,.7))]+[(24,48,1),(24,55,.7),(24,64,.8),(24,72,1)],bright=.8))
    write('ring_harp',tune(pluck,6.6,.11,[(i,m,.75+.25*(i%4==0)) for i,m in enumerate([60,64,67,71,74,76,79,83,86,83,79,76])]+[(14+i,m,.8) for i,m in enumerate([57,60,64,67,71,72,76,79,84,79,76,72])]+[(28+i,m,.8) for i,m in enumerate([55,62,65,69,71,74,77,81])]+[(38,60,1),(38,67,.8),(38,76,.8),(38,84,.9)],bright=.3))
    write('ring_pulse',tune(pulse,4.8,.1,[(i+o,m,g) for o in(0,24) for i,m,g in[(0,76,1),(1,81,.8),(2,83,1),(4,76,1),(5,81,.8),(6,85,1),(9,83,.9),(10,81,.9),(11,78,.9),(13,76,1),(14,76,.6)]]))
    write('ring_morning',place(8,[(0,pad(60),.6),(0,pad(67),.5),(0,pad(76),.4),(1.7,pad(57),.6),(1.7,pad(64),.5),(1.7,pad(72),.4),(3.4,pad(65),.6),(3.4,pad(69),.5),(3.4,pad(77),.4),(5.1,pad(62),.6),(5.1,pad(67),.5),(5.1,pad(74),.4)]+[(.2+i*.42,musicbox(m),.55) for i,m in enumerate([79,83,88,86,84,76,81,83,81,77,84,86,83,79,86])]))
    write('ring_bamboo',tune(bamboo,6.4,.2,[(0,69,1),(2,72,.8),(3,74,.9),(5,79,1),(7,76,.8),(8,74,.8),(10,72,1),(13,67,.9),(15,69,.8),(16,72,.9),(18,76,1),(20,74,.8),(21,69,.8),(23,67,1),(23,79,.5)]))
    ring=place(1.9,[(i*.045,bell(84 if i%2 else 88,.5),.7+.3*(i<30)) for i in range(32)])
    write('ring_twinbell',np.concatenate([ring,np.zeros(int(R*.35)),ring,np.zeros(int(R*1.2))]))
    write('sms_bubble',place(.5,[(0,sweep(380,980,.11),1),(.15,sweep(520,1450,.12),.9)]))
    write('sms_xylophone',place(.95,[(0,xylophone(76),.8),(.11,xylophone(81),.8),(.22,xylophone(88),1)]))
    write('sms_chime',place(1.7,[(0,musicbox(91),.7),(.09,musicbox(86),.8),(.2,musicbox(95),.7),(.33,musicbox(88),.6)]))
    write('sms_knock',place(.5,[(0,knock(620),1),(.13,knock(620),.8),(.3,knock(830,.18),1)]))
    write('sms_rise',place(.75,[(i*.075,pulse(m,.11),.8) for i,m in enumerate([72,76,79,84,88])]))
    write('sms_pluck',place(1.3,[(0,pluck(67,1.2,.8),.9),(.09,pluck(74,1.2,.8),.9),(.18,pluck(83,1.1,.8),1)]))
    write('sms_beep',place(.45,[(0,pulse(88,.07),.8),(.11,pulse(88,.07),.8),(.22,pulse(93,.14),1)]))
    write('sms_bell',place(1.4,[(0,bell(91,1.3),.8),(.16,bell(96,1.2),1)]))
if __name__=='__main__':main()
