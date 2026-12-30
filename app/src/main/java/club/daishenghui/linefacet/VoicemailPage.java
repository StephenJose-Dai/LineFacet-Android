package club.daishenghui.linefacet;
import android.app.AlertDialog;import android.graphics.Color;import android.media.MediaPlayer;import android.os.*;import android.view.*;import android.widget.*;
import org.json.*;import java.io.File;import java.util.*;

/** The "留言" page: lists this extension's voicemails, plays them (downloaded first), marks and deletes, and updates live over SSE. */
final class VoicemailPage extends LinearLayout {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,RED=0xffdc465d,GREEN=0xff19b967;
    private final MainActivity a;private final LinearLayout listBox;private final TextView statusLine;
    private final List<JSONObject> items=new ArrayList<>();private final Set<String> scopes=new HashSet<>();
    private String cursor;private boolean loading,loadedOnce,live;private String openId;// the voicemail to open once loaded
    private VoicemailEvents events;private MediaPlayer player;private String playingId;private SeekBar bar;private TextView playTime;private final Handler tick=new Handler(Looper.getMainLooper());

    VoicemailPage(MainActivity a,String openId){
        super(a);this.a=a;this.openId=openId;setOrientation(VERTICAL);
        LinearLayout head=a.row();head.setPadding(a.dp(6),a.dp(10),a.dp(10),a.dp(10));head.setBackground(a.bg(0xfff6f6ff,0));head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back=a.action("←",INK,Color.TRANSPARENT,a::onBackPressed);back.setTextSize(22);back.setContentDescription("返回");a.add(head,back,44,44);a.gap(head,2);
        head.addView(a.txt("语音留言",19,INK,true),new LayoutParams(0,-2,1));
        statusLine=a.txt("",12,SECOND,false);statusLine.setPadding(0,0,a.dp(8),0);head.addView(statusLine,new LayoutParams(-2,-2));
        head.addView(a.action("刷新",ACCENT,0xffe9eafb,this::reload),new LayoutParams(-2,-2));a.gap(head,6);
        head.addView(a.action("设置",ACCENT,0xffe9eafb,this::config),new LayoutParams(-2,-2));
        addView(head,new LayoutParams(-1,-2));
        listBox=a.column();listBox.setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(10));
        ScrollView scroll=new ScrollView(a);scroll.addView(listBox,new FrameLayout.LayoutParams(-1,-2));addView(scroll,new LayoutParams(-1,0,1));
        render();
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();resume();}
    @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();suspend();}
    /** Start live updates and load the list; also called when the app returns to the foreground. */
    void resume(){
        if(!Voicemail.configured(a)){render();return;}
        if(!loadedOnce)reload();else{render();reload();}
        if(events==null)events=new VoicemailEvents(a,sink);events.start();
    }
    /** Stop live updates and any playback; called when leaving the page or backgrounding the app. */
    void suspend(){if(events!=null)events.stop();stopPlayer();live=false;}

    private final VoicemailEvents.Sink sink=new VoicemailEvents.Sink(){
        public void created(String id){reload();}
        public void changed(String id){reload();}
        public void deleted(String id){remove(id);}
        public void reload(){VoicemailPage.this.reload();}
        public void connected(boolean on){live=on;showStatus();}
        public void unauthorized(){live=false;a.toast("留言令牌无效，请重新设置");config();}
    };

    private void showStatus(){statusLine.setText(!Voicemail.configured(a)?"":live?"● 实时":"○ 离线");statusLine.setTextColor(live?GREEN:SECOND);}

    private void reload(){
        if(!Voicemail.configured(a)){render();return;}
        loading=true;cursor=null;showStatus();
        new Thread(()->{
            try{JSONObject r=Voicemail.list(a,null);a.runOnUiThread(()->{received(r,true);});}
            catch(Exception e){a.runOnUiThread(()->fail(e));}
        }).start();
    }
    private void loadMore(){
        if(loading||cursor==null)return;loading=true;
        new Thread(()->{
            try{JSONObject r=Voicemail.list(a,cursor);a.runOnUiThread(()->received(r,false));}
            catch(Exception e){a.runOnUiThread(()->fail(e));}
        }).start();
    }
    private void received(JSONObject r,boolean fresh){
        loading=false;loadedOnce=true;if(fresh)items.clear();
        JSONArray arr=r.optJSONArray("items");if(arr!=null)for(int i=0;i<arr.length();i++){JSONObject o=arr.optJSONObject(i);if(o!=null)items.add(o);}
        cursor=r.isNull("next_cursor")?null:r.optString("next_cursor",null);
        if(fresh)loadProfile();
        render();openPending();
    }
    private void loadProfile(){
        new Thread(()->{try{JSONObject p=Voicemail.profile(a);a.runOnUiThread(()->{scopes.clear();JSONArray s=p.optJSONArray("scopes");if(s!=null)for(int i=0;i<s.length();i++)scopes.add(s.optString(i));render();});}catch(Exception ignored){}}).start();
    }
    private void fail(Exception e){
        loading=false;loadedOnce=true;String msg=e instanceof Voicemail.Fail?((Voicemail.Fail)e).tip():"连接失败，请检查地址和网络";
        if(e instanceof Voicemail.Fail&&((Voicemail.Fail)e).code==401){config();}
        a.toast(msg);render();
    }
    private void openPending(){
        if(openId==null)return;for(JSONObject o:items)if(openId.equals(o.optString("id"))){String id=openId;openId=null;play(o);return;}
        // Not on the first page: leave it; the user can find it in the list.
        openId=null;
    }
    private void remove(String id){for(Iterator<JSONObject> it=items.iterator();it.hasNext();)if(id.equals(it.next().optString("id"))){it.remove();break;}Voicemail.forget(a,id);if(id.equals(playingId))stopPlayer();render();}

    private void render(){
        listBox.removeAllViews();
        if(!Voicemail.configured(a)){card("还没有设置留言服务器","点右上角的「设置」填写服务器地址和令牌，就能查看语音留言。",null,null);return;}
        if(!loadedOnce&&loading){listBox.addView(a.txt("正在加载…",14,SECOND,false),new LayoutParams(-1,-2));return;}
        if(items.isEmpty()){card("没有语音留言","有新留言时会自动出现。",null,null);return;}
        int unread=0;for(JSONObject o:items)if(!o.optBoolean("heard"))unread++;
        TextView h=a.txt(unread>0?"未听 "+unread+" 条 · 共 "+items.size()+" 条":"共 "+items.size()+" 条",13,SECOND,false);h.setPadding(a.dp(4),0,0,a.dp(6));listBox.addView(h,new LayoutParams(-1,-2));
        for(JSONObject o:items)listBox.addView(row(o),new LayoutParams(-1,-2));
        if(cursor!=null){a.gap(listBox,4);listBox.addView(a.action(loading?"加载中…":"加载更多",ACCENT,0xffeef0ff,this::loadMore),new LayoutParams(-1,a.dp(44)));}
    }
    private void card(String title,String text,String button,Runnable run){
        LinearLayout c=a.column();c.setBackground(a.bg(Color.WHITE,18));c.setPadding(a.dp(16),a.dp(16),a.dp(16),a.dp(16));
        a.add(c,a.txt(title,16,INK,true),-1,-2);a.gap(c,6);TextView t=a.txt(text,14,SECOND,false);t.setLineSpacing(a.dp(3),1);a.add(c,t,-1,-2);
        if(button!=null){a.gap(c,12);TextView b=a.action(button,Color.WHITE,ACCENT,run);b.setPadding(a.dp(26),0,a.dp(26),0);a.add(c,b,-2,a.dp(42));}
        listBox.addView(c,new LayoutParams(-1,-2));
    }
    private LinearLayout row(JSONObject o){
        String id=o.optString("id"),caller=o.optString("caller");boolean heard=o.optBoolean("heard"),playing=id.equals(playingId);
        LinearLayout r=a.column();r.setPadding(a.dp(12),a.dp(10),a.dp(12),a.dp(10));r.setBackground(a.bg(playing?0xffe8e4ff:heard?0xfff4f5fc:0xffeef1ff,15));
        LayoutParams rp=new LayoutParams(-1,-2);rp.bottomMargin=a.dp(8);r.setLayoutParams(rp);
        LinearLayout top=a.row();top.setGravity(Gravity.CENTER_VERTICAL);
        Avatars.Badge face=new Avatars.Badge(a);face.show(Avatars.of(a,caller));a.add(top,face,40,40);a.gap(top,10);
        LinearLayout words=a.column();TextView name=a.txt(Contacts.nameOrNumber(a,caller),16,INK,true);name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.END);a.add(words,name,-1,-2);
        a.add(words,a.txt(Chats.when(o,true)+" · "+clock(o.optDouble("duration",0)),13,SECOND,false),-1,-2);top.addView(words,new LayoutParams(0,-2,1));
        if(!heard){TextView dot=a.txt("●",10,ACCENT,true);dot.setPadding(a.dp(6),0,a.dp(6),0);top.addView(dot,new LayoutParams(-2,-2));}
        TextView more=a.action("⋮",SECOND,Color.TRANSPARENT,()->menu(o));more.setTextSize(20);more.setContentDescription("更多");top.addView(more,new LayoutParams(a.dp(40),a.dp(40)));
        a.add(r,top,-1,-2);
        if(playing){
            LinearLayout pl=a.row();pl.setGravity(Gravity.CENTER_VERTICAL);pl.setPadding(0,a.dp(8),0,0);
            TextView play=a.action(isPaused()?"▶":"❚❚",ACCENT,0xffe0ddff,this::togglePlay);play.setTextSize(14);pl.addView(play,new LayoutParams(a.dp(48),a.dp(40)));a.gap(pl,8);
            bar=new SeekBar(a);bar.setMax(Math.max(1,player!=null?player.getDuration():1));bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int v,boolean u){if(u&&player!=null)player.seekTo(v);}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}});pl.addView(bar,new LayoutParams(0,-2,1));a.gap(pl,8);
            playTime=a.txt("",12,SECOND,false);pl.addView(playTime,new LayoutParams(-2,-2));
            a.add(r,pl,-1,-2);updateProgress();
        }
        r.setClickable(true);r.setOnClickListener(v->{if(playing)togglePlay();else play(o);});
        return r;
    }
    private void menu(JSONObject o){
        String id=o.optString("id");boolean heard=o.optBoolean("heard");List<String> labels=new ArrayList<>();List<Runnable> acts=new ArrayList<>();
        if(scopes.isEmpty()||scopes.contains("mark")){labels.add(heard?"标为未听":"标为已听");acts.add(()->mark(id,!heard));}
        if(scopes.contains("delete")){labels.add("删除");acts.add(()->new AlertDialog.Builder(a).setTitle("删除这条留言？").setMessage("录音会从服务器真正删除，不能恢复。").setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->delete(id)).show());}
        if(labels.isEmpty())return;
        new AlertDialog.Builder(a).setItems(labels.toArray(new String[0]),(d,w)->acts.get(w).run()).show();
    }
    private void mark(String id,boolean heard){
        for(JSONObject o:items)if(id.equals(o.optString("id")))try{o.put("heard",heard);}catch(JSONException ignored){}
        render();new Thread(()->{try{Voicemail.markRead(a,id,heard);}catch(Exception e){a.runOnUiThread(()->a.toast("标记失败，请稍后再试"));}}).start();
    }
    private void delete(String id){new Thread(()->{try{Voicemail.delete(a,id);a.runOnUiThread(()->remove(id));}catch(Exception e){a.runOnUiThread(()->a.toast(e instanceof Voicemail.Fail?((Voicemail.Fail)e).tip():"删除失败"));}}).start();}

    private boolean isPaused(){return player!=null&&!player.isPlaying();}
    private void togglePlay(){if(player==null)return;if(player.isPlaying())player.pause();else player.start();render();}
    private void play(JSONObject o){
        String id=o.optString("id");stopPlayer();playingId=id;render();
        if(!o.optBoolean("heard"))mark(id,true);
        new Thread(()->{
            try{File f=Voicemail.download(a,id);a.runOnUiThread(()->{if(!id.equals(playingId))return;start(id,f);});}
            catch(Exception e){a.runOnUiThread(()->{if(id.equals(playingId)){playingId=null;render();}a.toast(e instanceof Voicemail.Fail?((Voicemail.Fail)e).tip():"下载失败");});}
        }).start();
    }
    private void start(String id,File f){
        try{player=new MediaPlayer();player.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(f.getAbsolutePath());player.setOnCompletionListener(p->{render();});player.prepare();player.start();render();
        }catch(Exception e){AppLog.w("留言播放失败",e);a.toast("无法播放这条留言");playingId=null;render();}
    }
    private void stopPlayer(){tick.removeCallbacksAndMessages(null);if(player!=null){try{player.release();}catch(RuntimeException ignored){}player=null;}playingId=null;bar=null;playTime=null;}
    private void updateProgress(){
        if(player==null||bar==null)return;try{int pos=player.getCurrentPosition(),dur=player.getDuration();bar.setMax(Math.max(1,dur));bar.setProgress(pos);if(playTime!=null)playTime.setText(mmss(pos)+" / "+mmss(dur));}catch(RuntimeException ignored){}
        tick.removeCallbacksAndMessages(null);if(player!=null&&player.isPlaying())tick.postDelayed(this::updateProgress,300);
    }
    private static String clock(double seconds){int s=(int)Math.round(seconds);return s<=0?"0 秒":s<60?s+" 秒":(s/60)+" 分 "+(s%60)+" 秒";}
    private static String mmss(int ms){int s=ms/1000;return String.format(Locale.ROOT,"%d:%02d",s/60,s%60);}

    /** Connection method, host, port, realtime channel and token. Entered by the user; the token is kept encrypted. */
    private void config(){
        LinearLayout box=a.column();box.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4));
        final String[] sel={Voicemail.scheme(a),Voicemail.realtime(a)};
        String sip=a.getSharedPreferences("linefacet",android.content.Context.MODE_PRIVATE).getString("host","").trim();
        a.add(box,a.txt("连接方式（按服务端的设置选）",13,SECOND,false),-1,-2);
        box.addView(seg(new String[]{"HTTP","HTTPS"},new String[]{"http","https"},sel,0),new LayoutParams(-1,a.dp(44)));a.gap(box,8);
        a.add(box,a.txt("服务器地址（留空用 SIP 服务器）",13,SECOND,false),-1,-2);EditText host=a.capsule(sip.isEmpty()?"192.168.1.10 或域名":sip,Voicemail.rawHost(a));host.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);a.add(box,host,-1,-2);a.gap(box,8);
        a.add(box,a.txt("端口",13,SECOND,false),-1,-2);EditText port=a.capsule("8766",Voicemail.port(a));port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);a.add(box,port,-1,-2);a.gap(box,8);
        a.add(box,a.txt("实时通知方式",13,SECOND,false),-1,-2);
        box.addView(seg(new String[]{"WebSocket","SSE"},new String[]{"ws","sse"},sel,1),new LayoutParams(-1,a.dp(44)));a.gap(box,8);
        a.add(box,a.txt("实时端口（留空自动探测）",13,SECOND,false),-1,-2);EditText rtport=a.capsule("留空自动探测",Voicemail.rtPortRaw(a));rtport.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);a.add(box,rtport,-1,-2);a.gap(box,8);
        a.add(box,a.txt("设备令牌",13,SECOND,false),-1,-2);EditText tok=a.capsule("lfvm1.…",Voicemail.token(a));tok.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);a.add(box,tok,-1,-2);
        a.gap(box,6);TextView hint=a.txt("连接方式和实时方式要和电脑上服务端的设置一致。服务端的实时通知（WebSocket/SSE）常和留言接口不在同一个端口：留空「实时端口」时会自动探测（在 HTTP 端口附近依次尝试并记住连上的那个）；若想固定，可填服务端显示的实时地址端口。地址留空时自动用你登录的 SIP 服务器"+(sip.isEmpty()?"":"（"+sip+"）")+"。",12,SECOND,false);hint.setLineSpacing(a.dp(2),1);a.add(box,hint,-1,-2);
        new AlertDialog.Builder(a).setTitle("语音留言设置").setView(wrap(box)).setNegativeButton("取消",null)
            .setPositiveButton("保存",(d,w)->{
                Voicemail.scheme(a,sel[0]);Voicemail.realtime(a,sel[1]);Voicemail.host(a,host.getText().toString());Voicemail.port(a,port.getText().toString());Voicemail.rtPort(a,rtport.getText().toString());Voicemail.token(a,tok.getText().toString());Voicemail.forgetAll(a);
                if(events!=null){events.stop();events=null;}showStatus();resume();
            }).show();
    }
    /** A two-option segmented toggle; sel[idx] holds the chosen value. */
    private LinearLayout seg(String[] labels,String[] values,String[] sel,int idx){
        LinearLayout row=a.row();row.setBackground(a.bg(0xfff0f1fc,22));row.setPadding(a.dp(3),a.dp(3),a.dp(3),a.dp(3));final TextView[] btns=new TextView[labels.length];
        Runnable paint=()->{for(int j=0;j<btns.length;j++){boolean on=values[j].equals(sel[idx]);btns[j].setBackground(on?a.bg(ACCENT,19):null);btns[j].setTextColor(on?Color.WHITE:INK);}};
        for(int i=0;i<labels.length;i++){final int k=i;TextView b=a.txt(labels[i],14,INK,true);b.setGravity(Gravity.CENTER);b.setClickable(true);b.setOnClickListener(v->{sel[idx]=values[k];paint.run();});btns[i]=b;row.addView(b,new LayoutParams(0,a.dp(38),1));}
        paint.run();return row;
    }
    private View wrap(View v){ScrollView s=new ScrollView(a);int p=a.dp(16);s.setPadding(p,a.dp(6),p,0);s.addView(v);return s;}
}
