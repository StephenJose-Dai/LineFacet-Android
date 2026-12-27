package club.daishenghui.linefacet;

import android.app.NotificationManager;
import android.content.*;
import android.database.Cursor;
import android.media.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** App-private audio library, encrypted on disk and played from memory, with independent preferences for calls, messages and the tone heard while waiting for an answer. */
final class ToneLibrary {
    static final String RING="ring", SMS="sms", WAIT="wait";
    static final String[] WAIT_NAMES={"标准等待音（嘟—嘟—）","钢琴序曲","八音盒","吉他拨弦","竖琴流水","清风","晨光","竹韵"};
    static final int[] WAIT_RES={R.raw.wait_standard,R.raw.ring_piano,R.raw.ring_musicbox,R.raw.ring_guitar,R.raw.ring_harp,R.raw.ring_breeze,R.raw.ring_morning,R.raw.ring_bamboo};
    static final String[] RING_NAMES={"钢琴序曲","经典电话","水晶铃声","清风","数字节拍","Linefacet 经典 1","Linefacet 经典 2","Linefacet 经典 3","Linefacet 经典 4","Linefacet 经典 5","Linefacet 经典 6","木琴跳跃","八音盒","吉他拨弦","竖琴流水","电子脉冲","晨光","竹韵","复古双铃"};
    static final int[] RING_RES={R.raw.ring_piano,R.raw.ring_classic,R.raw.ring_crystal,R.raw.ring_breeze,R.raw.ring_digital,R.raw.ring_legacy_1,R.raw.ring_legacy_2,R.raw.ring_legacy_3,R.raw.ring_legacy_4,R.raw.ring_legacy_5,R.raw.ring_legacy_6,R.raw.ring_xylophone,R.raw.ring_musicbox,R.raw.ring_guitar,R.raw.ring_harp,R.raw.ring_pulse,R.raw.ring_morning,R.raw.ring_bamboo,R.raw.ring_twinbell};
    static final String[] SMS_NAMES={"水滴","清脆玻璃","钢琴双音","轻柔提示","单音叮","Linefacet 经典提示","气泡","木琴","风铃","轻敲","上扬","拨弦","电子短音","小铃铛"};
    static final int[] SMS_RES={R.raw.sms_drop,R.raw.sms_glass,R.raw.sms_piano,R.raw.sms_soft,R.raw.sms_ping,R.raw.sms_legacy,R.raw.sms_bubble,R.raw.sms_xylophone,R.raw.sms_chime,R.raw.sms_knock,R.raw.sms_rise,R.raw.sms_pluck,R.raw.sms_beep,R.raw.sms_bell};
    static final int[] KEYS={R.raw.key_0,R.raw.key_1,R.raw.key_2,R.raw.key_3,R.raw.key_4,R.raw.key_5,R.raw.key_6,R.raw.key_7,R.raw.key_8,R.raw.key_9,R.raw.key_10,R.raw.key_11};
    static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static String selected(Context c,String kind){return prefs(c).getString("tone_"+kind,"builtin:0");}
    static JSONArray imports(Context c,String kind){try{return new JSONArray(prefs(c).getString("tones_"+kind,"[]"));}catch(Exception e){return new JSONArray();}}
    static String[] names(String kind){return RING.equals(kind)?RING_NAMES:WAIT.equals(kind)?WAIT_NAMES:SMS_NAMES;}
    private static int[] resources(String kind){return RING.equals(kind)?RING_RES:WAIT.equals(kind)?WAIT_RES:SMS_RES;}
    static String title(String kind){return RING.equals(kind)?"来电铃声":WAIT.equals(kind)?"等待音":"短信提示音";}
    /** False for "" and for an imported sound that has been deleted. */
    static boolean exists(Context c,String id){return !id.isEmpty()&&(!id.startsWith("file:")||id.matches("file:[0-9a-f-]{36}")&&imported(c,id).isFile());}
    static String label(Context c,String kind,String id){if(id.equals("silent"))return "无声";if(id.equals("system"))return "系统默认";if(id.startsWith("builtin:")){try{return names(kind)[Integer.parseInt(id.substring(8))];}catch(Exception ignored){}}JSONArray a=imports(c,kind);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id")))return o.optString("name");}return "未知音频";}
    static File directory(Context c){File f=new File(c.getFilesDir(),"tones");f.mkdirs();return f;}
    static File imported(Context c,String id){if(!id.matches("file:[0-9a-f-]{36}"))throw new IllegalArgumentException("无效音频编号");return new File(directory(c),id.substring(5)+".audio");}
    private static byte[] read(Context c,String id)throws IOException{byte[] b=Vault.read(imported(c,id));try{return NlCrypt.sealed(b)?NlCrypt.open(Vault.key(),"tone:"+id,b):b;}catch(java.security.GeneralSecurityException e){throw new IOException("音频无法解密",e);}}
    private static void write(Context c,String id,byte[] audio)throws IOException{try{Vault.write(imported(c,id),NlCrypt.seal(Vault.key(),"tone:"+id,audio));}catch(java.security.GeneralSecurityException e){throw new IOException("音频无法加密保存",e);}}
    /** Encrypts sounds imported by versions before 26.12.270032. */
    static synchronized void protect(Context c){for(String kind:new String[]{RING,SMS,WAIT}){JSONArray a=imports(c,kind);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);String id=o==null?"":o.optString("id");try{if(!exists(c,id))continue;byte[] b=Vault.read(imported(c,id));if(!NlCrypt.sealed(b))write(c,id,b);}catch(Exception|OutOfMemoryError e){AppLog.w("导入的声音加密失败，稍后重试",e);}}}}
    static AudioAttributes attributes(String kind){if(WAIT.equals(kind))return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();return new AudioAttributes.Builder().setUsage(RING.equals(kind)?AudioAttributes.USAGE_NOTIFICATION_RINGTONE:AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();}
    /** Vibration follows ring and vibrate mode, but not silent mode or Do Not Disturb. */
    static boolean mayVibrate(Context c,String setting){
        if(!c.getSharedPreferences("linefacet",Context.MODE_PRIVATE).getBoolean(setting,true))return false;int filter=c.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
        return ((AudioManager)c.getSystemService(Context.AUDIO_SERVICE)).getRingerMode()!=AudioManager.RINGER_MODE_SILENT&&(filter==NotificationManager.INTERRUPTION_FILTER_ALL||filter==NotificationManager.INTERRUPTION_FILTER_UNKNOWN);
    }
    @SuppressWarnings("deprecation")
    static void vibrate(Context c,long[] pattern,int repeat,int usage){
        android.os.Vibrator v=(android.os.Vibrator)c.getSystemService(Context.VIBRATOR_SERVICE);if(v==null||!v.hasVibrator())return;AudioAttributes a=new AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        if(android.os.Build.VERSION.SDK_INT>=26)v.vibrate(android.os.VibrationEffect.createWaveform(pattern,repeat),a);else v.vibrate(pattern,repeat,a);
    }
    static boolean audible(Context c){AudioManager a=(AudioManager)c.getSystemService(Context.AUDIO_SERVICE);NotificationManager n=c.getSystemService(NotificationManager.class);int filter=n.getCurrentInterruptionFilter();return a.getRingerMode()==AudioManager.RINGER_MODE_NORMAL&&(filter==NotificationManager.INTERRUPTION_FILTER_ALL||filter==NotificationManager.INTERRUPTION_FILTER_UNKNOWN);}
    private static AudioAttributes media(){return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();}
    static MediaPlayer prepare(Context c,String kind,String id)throws IOException{return prepare(c,kind,id,attributes(kind));}
    private static MediaPlayer prepare(Context c,String kind,String id,AudioAttributes attributes)throws IOException{
        if("silent".equals(id))return null;
        MediaPlayer p=new MediaPlayer();try{p.setAudioAttributes(attributes);
            if(id.startsWith("builtin:")){int[] ids=resources(kind);int i=Integer.parseInt(id.substring(8));p.setDataSource(BuiltinAudio.source(c,ids[i]));}
            else if(id.equals("system"))p.setDataSource(c,RingtoneManager.getActualDefaultRingtoneUri(c,SMS.equals(kind)?RingtoneManager.TYPE_NOTIFICATION:RingtoneManager.TYPE_RINGTONE));
            else p.setDataSource(new MemoryAudio(read(c,id)));
            p.prepare();return p;
        }catch(IOException|RuntimeException e){p.release();throw e;}
    }
    private static final String[] SAY={"busy","declined","noanswer","offline","invalid","denied"};
    private static final int[] SAY_RES={R.raw.say_busy,R.raw.say_declined,R.raw.say_noanswer,R.raw.say_offline,R.raw.say_invalid,R.raw.say_denied};
    /** Announcement for a call that was not connected, in the earpiece like the call itself. */
    static MediaPlayer say(Context c,String what)throws IOException{
        int id=R.raw.say_line;for(int i=0;i<SAY.length;i++)if(SAY[i].equals(what))id=SAY_RES[i];
        MediaPlayer p=new MediaPlayer();try{p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());p.setDataSource(BuiltinAudio.source(c,id));p.prepare();return start(p,false);}catch(IOException|RuntimeException e){p.release();throw e;}
    }
    /** Settings preview: started by the user, so it uses media volume and also works in silent or vibrate mode. */
    static MediaPlayer preview(Context c,String kind,String id)throws IOException{return start(prepare(c,kind,id,media()),false);}
    static MediaPlayer play(Context c,String kind,String id,boolean loop)throws IOException{return start(prepare(c,kind,id),loop);}
    private static MediaPlayer start(MediaPlayer p,boolean loop){if(p!=null){try{p.setLooping(loop);p.start();}catch(RuntimeException e){p.release();throw e;}}return p;}
    static void release(MediaPlayer p){if(p!=null)try{p.release();}catch(RuntimeException ignored){}}
    /** select: also use it for everybody. Otherwise it is only added to the list, for one contact. */
    static synchronized String importAudio(Context c,String kind,Uri uri,boolean select)throws Exception{
        String name="导入音频";try(Cursor q=c.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(q!=null&&q.moveToFirst())name=q.getString(0);}catch(Exception ignored){}if(name==null||name.trim().isEmpty())name="导入音频";
        String id="file:"+UUID.randomUUID();File f=imported(c,id);
        try{byte[] audio;try(InputStream in=c.getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("无法读取音频");audio=NlCrypt.all(in,20L*1024*1024);}catch(OutOfMemoryError e){throw new IOException("音频过大");}
            write(c,id,audio);MediaPlayer p=prepare(c,kind,id);try{if(p.getDuration()<=0)throw new IOException("无法识别音频时长");boolean sound=false;for(MediaPlayer.TrackInfo track:p.getTrackInfo())if(track.getTrackType()==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)sound=true;if(!sound)throw new IOException("文件没有音轨");if(SMS.equals(kind)&&p.getDuration()>30000)throw new IOException("短信提示音不能超过30秒");}finally{release(p);}
            JSONArray a=imports(c,kind);a.put(new JSONObject().put("id",id).put("name",name));android.content.SharedPreferences.Editor edit=prefs(c).edit().putString("tones_"+kind,a.toString());if(select)edit.putString("tone_"+kind,id);if(!edit.commit())throw new IOException("保存设置失败");return id;
        }catch(Exception e){f.delete();throw e;}
    }
    static synchronized void deleteImport(Context c,String kind,String id){
        JSONArray kept=new JSONArray(),a=imports(c,kind);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&!id.equals(o.optString("id")))kept.put(o);}
        android.content.SharedPreferences.Editor e=prefs(c).edit().putString("tones_"+kind,kept.toString());if(id.equals(selected(c,kind)))e.putString("tone_"+kind,"builtin:0");e.apply();imported(c,id).delete();
    }
    static boolean mediaMuted(Context c){return ((AudioManager)c.getSystemService(Context.AUDIO_SERVICE)).getStreamVolume(AudioManager.STREAM_MUSIC)==0;}
    /** Dial keys. Idle: media volume, independent of silent mode. In a call: the call's own output path. */
    static final class Piano {
        private final Context app;private final BuiltinAudio.Pcm[] sounds=new BuiltinAudio.Pcm[KEYS.length];
        /** Android limits the number of outputs for each app, so only those used last are kept. */
        private final LinkedHashMap<Integer,AudioTrack> tracks=new LinkedHashMap<>(16,.75f,true);
        private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"linefacet-keys");t.setDaemon(true);t.setPriority(Thread.MAX_PRIORITY);return t;});
        Piano(Context c){app=c.getApplicationContext();worker.execute(()->{try{for(int i=0;i<KEYS.length;i++)sound(i);}catch(Exception e){AppLog.w("钢琴音加载失败",e);}});}
        static boolean enabled(Context c){return prefs(c).getBoolean("piano_keys",true);}
        void key(Context c,String key,boolean inCall){
            if(!enabled(c))return;int i="123456789*0#".indexOf(key.equals("+")?"0":key);if(i<0)return;
            worker.execute(()->{try{AudioTrack t=track(i,inCall);if(t.getPlayState()!=AudioTrack.PLAYSTATE_STOPPED)t.stop();t.reloadStaticData();t.play();}catch(Exception e){AppLog.w("钢琴音播放失败",e);}});
        }
        /** The whole sound lies ready in the audio system, so a key sounds at once. */
        private AudioTrack track(int i,boolean inCall)throws IOException{
            int at=inCall?i+KEYS.length:i;AudioTrack t=tracks.get(at);if(t!=null)return t;byte[] pcm=sound(i).data;if(tracks.size()>=6){Iterator<AudioTrack> old=tracks.values().iterator();old.next().release();old.remove();}
            t=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(inCall?AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING:AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).setAudioFormat(new AudioFormat.Builder().setSampleRate(sounds[i].rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(pcm.length).setTransferMode(AudioTrack.MODE_STATIC).build();
            if(t.write(pcm,0,pcm.length)!=pcm.length){t.release();throw new IOException("音频输出初始化失败");}tracks.put(at,t);return t;
        }
        private BuiltinAudio.Pcm sound(int i)throws IOException{if(sounds[i]==null)sounds[i]=BuiltinAudio.pcm(app,KEYS[i]);return sounds[i];}
        void close(){worker.execute(()->{for(AudioTrack t:tracks.values())t.release();tracks.clear();});worker.shutdown();}
    }
}
