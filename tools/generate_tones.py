"""Generate original, redistributable PCM tones, no OEM recordings or samples. Writes custom_tones; then run encrypt_tones.py."""
import math, wave, struct, pathlib
R=22050; out=pathlib.Path(__file__).resolve().parents[1]/'custom_tones'; out.mkdir(parents=True,exist_ok=True)
def note(midi,dur,kind='piano'):
    f=440*2**((midi-69)/12); n=int(R*dur); a=[]
    for i in range(n):
        t=i/R; env=min(1,t/.006)*min(1,(dur-t)/.025)*math.exp(-t*(5 if kind=='piano' else 2.3))
        if kind=='piano':
            s=sum(w*math.sin(2*math.pi*f*k*(1+0.00015*k*k)*t)*math.exp(-t*k*1.4) for k,w in enumerate((1,.45,.22,.13,.06),1))
            s+=.13*math.sin(2*math.pi*f*1.002*t)
        elif kind=='bell':s=math.sin(2*math.pi*f*t)+.32*math.sin(2*math.pi*f*2.01*t)+.13*math.sin(2*math.pi*f*3.02*t)
        else:s=math.sin(2*math.pi*f*t)+.22*math.sin(2*math.pi*f*2*t)
        a.append(.36*env*s)
    return a
def silence(d):return [0.]*int(d*R)
def seq(notes,kind='piano'):
    a=[]
    for pitch,dur,rest in notes:a+=note(pitch,dur,kind)+silence(rest)
    return a
def write(name,a):
    with wave.open(str(out/(name+'.wav')),'wb') as w:
        w.setnchannels(1);w.setsampwidth(2);w.setframerate(R);w.writeframes(b''.join(struct.pack('<h',int(max(-.99,min(.99,x))*32767)) for x in a))
for name,kind,notes in [('ring_piano','piano',[(72,.33,.06),(76,.33,.06),(79,.45,.12),(74,.32,.05),(77,.32,.05),(81,.5,.8)]),('ring_classic','bell',[(76,.22,.08),(76,.22,.08),(71,.24,.08),(76,.25,.55)]),('ring_crystal','bell',[(79,.32,.05),(83,.30,.05),(86,.48,.2),(81,.36,.05),(84,.45,.7)]),('ring_breeze','soft',[(69,.4,.03),(72,.38,.04),(76,.5,.09),(74,.33,.05),(72,.48,.85)]),('ring_digital','soft',[(84,.13,.07),(81,.13,.07),(84,.13,.3),(86,.16,.07),(83,.16,.7)])]:write(name,seq(notes,kind)*2)
for name,kind,notes in [('sms_drop','bell',[(81,.22,.04),(76,.32,.02)]),('sms_glass','bell',[(84,.2,.03),(88,.38,.01)]),('sms_piano','piano',[(72,.18,.02),(79,.36,.02)]),('sms_soft','soft',[(74,.2,.04),(76,.24,.01)]),('sms_ping','bell',[(86,.4,.01)])]:write(name,seq(notes,kind))
