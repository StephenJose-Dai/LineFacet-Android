"""Render original single piano notes using FluidSynth + separately licensed TimGM6mb audio sample bank.
Requires libfluidsynth and the SF2 sample bank. Runtime plays WAV only.
"""
import ctypes as C,ctypes.util,sys,wave
from pathlib import Path

def render(bank,folder):
    lib=C.CDLL(ctypes.util.find_library('fluidsynth') or 'libfluidsynth.so.3')
    def api(name,args,result=C.c_int):
        f=getattr(lib,name);f.argtypes=args;f.restype=result;return f
    ptr=C.c_void_p;i=C.c_int
    newsettings=api('new_fluid_settings',[],ptr);settings=newsettings()
    api('fluid_settings_setnum',[ptr,C.c_char_p,C.c_double])(settings,b'synth.sample-rate',44100)
    api('fluid_settings_setnum',[ptr,C.c_char_p,C.c_double])(settings,b'synth.gain',.8)
    synth=api('new_fluid_synth',[ptr],ptr)(settings)
    load=api('fluid_synth_sfload',[ptr,C.c_char_p,i]);sid=load(synth,str(bank).encode(),1)
    if sid<0:raise RuntimeError('Cannot load audio sample bank')
    choose=api('fluid_synth_program_select',[ptr,i,i,i,i]);on=api('fluid_synth_noteon',[ptr,i,i,i]);off=api('fluid_synth_noteoff',[ptr,i,i]);silence=api('fluid_synth_all_sounds_off',[ptr,i]);write=api('fluid_synth_write_s16',[ptr,i,ptr,i,i,ptr,i,i]);folder=Path(folder);folder.mkdir(parents=True,exist_ok=True)
    choose(synth,0,sid,0,0)
    for j,key in enumerate('123456789*0#'):
        silence(synth,0);note=60+j;on(synth,0,note,100);chunks=[]
        for n in (int(44100*.15),int(44100*.36)):
            a=(C.c_int16*n)();b=(C.c_int16*n)();write(synth,n,a,0,1,b,0,1);chunks.extend((int(x)+int(y))//2 for x,y in zip(a,b));off(synth,0,note)
        # fade the very end to avoid discontinuity
        for k in range(1102):chunks[-1102+k]=int(chunks[-1102+k]*(1102-k)/1102)
        peak=max(abs(x) for x in chunks);factor=min(4,26000/max(1,peak));out=(C.c_int16*len(chunks))(*(int(x*factor) for x in chunks));name={'*':'star','#':'hash'}.get(key,key)
        with wave.open(str(folder/(name+'.wav')),'wb') as w:w.setparams((1,2,44100,0,'NONE','not compressed'));w.writeframes(bytes(out))
    api('delete_fluid_synth',[ptr],None)(synth);api('delete_fluid_settings',[ptr],None)(settings)
if __name__=='__main__':render(Path(sys.argv[1]),Path(sys.argv[2]))
