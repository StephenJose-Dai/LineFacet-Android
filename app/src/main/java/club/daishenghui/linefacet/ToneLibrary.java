package club.daishenghui.linefacet;

import android.app.NotificationManager;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import org.json.*;
import java.io.*;
import java.util.*;

/** App-private audio library, with independent ring and message preferences. */
final class ToneLibrary {
    static final String RING="ring", SMS="sms";
    static final String[] RING_NAMES={"钢琴序曲","经典电话","水晶铃声","清风","数字节拍","Linefacet 经典 1","Linefacet 经典 2","Linefacet 经典 3","Linefacet 经典 4","Linefacet 经典 5","Linefacet 经典 6","木琴跳跃","八音盒","吉他拨弦","竖琴流水","电子脉冲","晨光","竹韵","复古双铃"};
    static final int[] RING_RES={R.raw.ring_piano,R.raw.ring_classic,R.raw.ring_crystal,R.raw.ring_breeze,R.raw.ring_digital,R.raw.ring_legacy_1,R.raw.ring_legacy_2,R.raw.ring_legacy_3,R.raw.ring_legacy_4,R.raw.ring_legacy_5,R.raw.ring_legacy_6,R.raw.ring_xylophone,R.raw.ring_musicbox,R.raw.ring_guitar,R.raw.ring_harp,R.raw.ring_pulse,R.raw.ring_morning,R.raw.ring_bamboo,R.raw.ring_twinbell};
    static final String[] SMS_NAMES={"水滴","清脆玻璃","钢琴双音","轻柔提示","单音叮","Linefacet 经典提示","气泡","木琴","风铃","轻敲","上扬","拨弦","电子短音","小铃铛"};
    static final int[] SMS_RES={R.raw.sms_drop,R.raw.sms_glass,R.raw.sms_piano,R.raw.sms_soft,R.raw.sms_ping,R.raw.sms_legacy,R.raw.sms_bubble,R.raw.sms_xylophone,R.raw.sms_chime,R.raw.sms_knock,R.raw.sms_rise,R.raw.sms_pluck,R.raw.sms_beep,R.raw.sms_bell};
    static final int[] KEYS={R.raw.key_0,R.raw.key_1,R.raw.key_2,R.raw.key_3,R.raw.key_4,R.raw.key_5,R.raw.key_6,R.raw.key_7,R.raw.key_8,R.raw.key_9,R.raw.key_10,R.raw.key_11};
    static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences("linefacet",Context.MODE_PRIVATE);}
    static String selected(Context c,String kind){return prefs(c).getString("tone_"+kind,"builtin:0");}
    static JSONArray imports(Context c,String kind){try{return new JSONArray(prefs(c).getString("tones_"+kind,"[]"));}catch(Exception e){return new JSONArray();}}
    static String[] names(String kind){return RING.equals(kind)?RING_NAMES:SMS_NAMES;}
    static String label(Context c,String kind,String id){if(id.equals("silent"))return "无声";if(id.equals("system"))return "系统默认";if(id.startsWith("builtin:")){try{return names(kind)[Integer.parseInt(id.substring(8))];}catch(Exception ignored){}}JSONArray a=imports(c,kind);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id")))return o.optString("name");}return "未知音频";}
    static File directory(Context c){File f=new File(c.getFilesDir(),"tones");f.mkdirs();return f;}
    static File imported(Context c,String id){if(!id.matches("file:[0-9a-f-]{36}"))throw new IllegalArgumentException("无效音频编号");return new File(directory(c),id.substring(5)+".audio");}
    static AudioAttributes attributes(String kind){return new AudioAttributes.Builder().setUsage(RING.equals(kind)?AudioAttributes.USAGE_NOTIFICATION_RINGTONE:AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();}
    static boolean audible(Context c){AudioManager a=(AudioManager)c.getSystemService(Context.AUDIO_SERVICE);NotificationManager n=c.getSystemService(NotificationManager.class);int filter=n.getCurrentInterruptionFilter();return a.getRingerMode()==AudioManager.RINGER_MODE_NORMAL&&(filter==NotificationManager.INTERRUPTION_FILTER_ALL||filter==NotificationManager.INTERRUPTION_FILTER_UNKNOWN);}
    private static AudioAttributes media(){return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();}
    static MediaPlayer prepare(Context c,String kind,String id)throws IOException{return prepare(c,kind,id,attributes(kind));}
    private static MediaPlayer prepare(Context c,String kind,String id,AudioAttributes attributes)throws IOException{
        if("silent".equals(id))return null;
        MediaPlayer p=new MediaPlayer();try{p.setAudioAttributes(attributes);
            if(id.startsWith("builtin:")){int[] ids=RING.equals(kind)?RING_RES:SMS_RES;int i=Integer.parseInt(id.substring(8));try(AssetFileDescriptor fd=c.getResources().openRawResourceFd(ids[i])){p.setDataSource(fd.getFileDescriptor(),fd.getStartOffset(),fd.getLength());}}
            else if(id.equals("system"))p.setDataSource(c,RingtoneManager.getActualDefaultRingtoneUri(c,RING.equals(kind)?RingtoneManager.TYPE_RINGTONE:RingtoneManager.TYPE_NOTIFICATION));
            else p.setDataSource(imported(c,id).getAbsolutePath());
            p.prepare();return p;
        }catch(IOException|RuntimeException e){p.release();throw e;}
    }
    /** Settings preview: started by the user, so it uses media volume and also works in silent or vibrate mode. */
    static MediaPlayer preview(Context c,String kind,String id)throws IOException{return start(prepare(c,kind,id,media()),false);}
    static MediaPlayer play(Context c,String kind,String id,boolean loop)throws IOException{return start(prepare(c,kind,id),loop);}
    private static MediaPlayer start(MediaPlayer p,boolean loop){if(p!=null){try{p.setLooping(loop);p.start();}catch(RuntimeException e){p.release();throw e;}}return p;}
    static void release(MediaPlayer p){if(p!=null)try{p.release();}catch(RuntimeException ignored){}}
    static synchronized String importAudio(Context c,String kind,Uri uri)throws Exception{
        String name="导入音频";try(Cursor q=c.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(q!=null&&q.moveToFirst())name=q.getString(0);}catch(Exception ignored){}if(name==null||name.trim().isEmpty())name="导入音频";
        String id="file:"+UUID.randomUUID();File f=imported(c,id);
        try{try(InputStream in=c.getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(f)){if(in==null)throw new IOException("无法读取音频");byte[] b=new byte[8192];int n;long total=0;while((n=in.read(b))!=-1){total+=n;if(total>20L*1024*1024)throw new IOException("音频不能超过20 MB");out.write(b,0,n);}}
            MediaPlayer p=prepare(c,kind,id);try{if(p.getDuration()<=0)throw new IOException("无法识别音频时长");boolean audio=false;for(MediaPlayer.TrackInfo track:p.getTrackInfo())if(track.getTrackType()==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)audio=true;if(!audio)throw new IOException("文件没有音轨");if(SMS.equals(kind)&&p.getDuration()>30000)throw new IOException("短信提示音不能超过30秒");}finally{release(p);}
            JSONArray a=imports(c,kind);a.put(new JSONObject().put("id",id).put("name",name));if(!prefs(c).edit().putString("tones_"+kind,a.toString()).putString("tone_"+kind,id).commit())throw new IOException("保存设置失败");return id;
        }catch(Exception e){f.delete();throw e;}
    }
    static synchronized void deleteImport(Context c,String kind,String id){
        JSONArray kept=new JSONArray(),a=imports(c,kind);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&!id.equals(o.optString("id")))kept.put(o);}
        android.content.SharedPreferences.Editor e=prefs(c).edit().putString("tones_"+kind,kept.toString());if(id.equals(selected(c,kind)))e.putString("tone_"+kind,"builtin:0");e.apply();imported(c,id).delete();
    }
    static boolean mediaMuted(Context c){return ((AudioManager)c.getSystemService(Context.AUDIO_SERVICE)).getStreamVolume(AudioManager.STREAM_MUSIC)==0;}
    /** Dial keys. Idle: media volume, independent of silent mode. In a call: the call's own output path. */
    static final class Piano {
        private final Keys idle,call;
        Piano(Context c){idle=new Keys(c,AudioAttributes.USAGE_MEDIA);call=new Keys(c,AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING);}
        static boolean enabled(Context c){return prefs(c).getBoolean("piano_keys",true);}
        void key(Context c,String key,boolean inCall){if(!enabled(c))return;int i="123456789*0#".indexOf(key.equals("+")?"0":key);if(i>=0)(inCall?call:idle).play(i);}
        void close(){idle.pool.release();call.pool.release();}
        private static final class Keys {
            final SoundPool pool;private final int[] ids=new int[KEYS.length];private final Set<Integer> ready=new HashSet<>();private int waiting=-1;
            Keys(Context c,int usage){
                pool=new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(new AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build();
                pool.setOnLoadCompleteListener((p,id,status)->{if(status!=0){android.util.Log.w("LineFacet","钢琴音加载失败："+status);return;}ready.add(id);if(id==waiting){waiting=-1;sound(id);}});
                for(int i=0;i<ids.length;i++)ids[i]=pool.load(c,KEYS[i],1);
            }
            /** A key pressed before its sample has loaded sounds as soon as loading finishes. */
            void play(int i){if(ready.contains(ids[i]))sound(ids[i]);else waiting=ids[i];}
            private void sound(int id){pool.play(id,1,1,1,0,1);}
        }
    }
}
