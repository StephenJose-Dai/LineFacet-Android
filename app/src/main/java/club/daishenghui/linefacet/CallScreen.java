package club.daishenghui.linefacet;
import android.content.Context;import android.graphics.Color;import android.graphics.Typeface;import android.graphics.drawable.*;import android.view.*;import android.widget.*;
import org.json.JSONObject;import java.util.*;

/** Full-screen view for a ringing, outgoing or connected call. Shows state only; actions go to the host. */
final class CallScreen extends LinearLayout {
    interface Host {void command(String name,Object... args);boolean toggleSpeaker();void key(String key);void minimize();
        /** Server-mixed conference: members=true opens the member list, false asks whom to add. */
        void conference(boolean members);}
    private static final int ACTIVE=0xffffffff,IDLE=0x40ffffff,DARK=0xff2b2163,SOFT=0xffcfc9f5,GREEN=0xff19b967,RED=0xffe5484d;
    /** Kept across rotation; cleared when a new call starts. */
    private static boolean keypad;private static final StringBuilder sent=new StringBuilder();
    static void reset(){keypad=false;sent.setLength(0);}
    private final class Round {
        final LinearLayout view;final ImageView icon;final TextView label;final int idle;
        Round(String text,int image,int fill,int size,Runnable run){
            idle=fill;view=new LinearLayout(getContext());view.setOrientation(VERTICAL);view.setGravity(Gravity.CENTER);icon=new Disc(getContext());icon.setImageResource(image);icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);int p=dp(size*.26f);icon.setPadding(p,p,p,p);icon.setBackground(circle(fill));
            label=text(text,13,Color.WHITE,false);label.setPadding(0,dp(5),0,0);label.setSingleLine();view.addView(icon,new LayoutParams(dp(size),dp(size)));view.addView(label,new LayoutParams(-2,-2));label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);icon.setClickable(true);icon.setFocusable(true);icon.setContentDescription(text);icon.setOnClickListener(v->run.run());MainActivity.pressed(icon);
        }
        void set(boolean on,String text,String description){icon.setBackground(circle(on?ACTIVE:idle));icon.setColorFilter(on?DARK:Color.WHITE);label.setText(Lang.L(text));icon.setContentDescription(Lang.L(description));icon.setSelected(on);}
        void enable(boolean on){icon.setEnabled(on);view.setAlpha(on?1:.35f);}
    }
    /** Only touches inside the circle count; those next to it do nothing. */
    private static class Disc extends ImageView {
        Disc(Context c){super(c);}
        static boolean inside(float x,float y,float w,float h){float dx=x-w/2,dy=y-h/2,r=Math.min(w,h)/2;return dx*dx+dy*dy<=r*r;}
        @Override public boolean dispatchTouchEvent(MotionEvent e){return (e.getActionMasked()!=MotionEvent.ACTION_DOWN||inside(e.getX(),e.getY(),getWidth(),getHeight()))&&super.dispatchTouchEvent(e);}
    }
    /** Lock-screen style like iPhone: a frosted track with one round knob (phone icon); slide right to answer, left to decline. */
    private final class LockSlide extends FrameLayout {
        private final Knob knob;private float trackAlpha;
        LockSlide(Context c,int size,Runnable answer,Runnable decline){
            super(c);setClipChildren(false);setWillNotDraw(false);setContentDescription("来电，向右滑接听，向左滑拒接");
            knob=new Knob(c,answer,decline);
            FrameLayout.LayoutParams k=new FrameLayout.LayoutParams(dp(size),dp(size));k.gravity=Gravity.CENTER;addView(knob,k);
        }
        /** The track is invisible at rest and fades in only while dragging. */
        void trackAlpha(float f){f=Math.max(0,Math.min(1,f));if(f!=trackAlpha){trackAlpha=f;invalidate();}}
        @Override protected void onDraw(android.graphics.Canvas canvas){
            if(trackAlpha<=.01f)return;float w=getWidth(),h=getHeight(),r=h/2f;android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(((int)(0x40*trackAlpha)<<24)|0xffffff);canvas.drawRoundRect(0,0,w,h,r,r,p);
            p.setStyle(android.graphics.Paint.Style.STROKE);p.setStrokeWidth(dp(1));p.setColor(((int)(0x55*trackAlpha)<<24)|0xffffff);canvas.drawRoundRect(dp(.5f),dp(.5f),w-dp(.5f),h-dp(.5f),r,r,p);
        }
    }
    /** The round handle: colour grows green (right) or red (left) with the drag, with a continuous iPhone-like sheen. */
    private final class Knob extends View {
        private final Runnable answer,decline;private final android.graphics.drawable.Drawable icon;
        private final android.graphics.Paint fill=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG),sheen=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float from,travel,pos;private int armed;private long done;
        Knob(Context c,Runnable answer,Runnable decline){
            super(c);this.answer=answer;this.decline=decline;icon=c.getDrawable(R.drawable.ic_call_answer);
            setLayerType(LAYER_TYPE_SOFTWARE,null);setClickable(true);setContentDescription("来电");setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(android.graphics.Canvas c){
            float w=getWidth(),h=getHeight(),r=Math.min(w,h)/2f-dp(3),cx=w/2,cy=h/2;
            float f=travel>0?Math.min(1,Math.abs(pos)/travel):0;int col=blend(0xffffffff,pos>0?GREEN:pos<0?RED:0xffffffff,f);
            fill.setStyle(android.graphics.Paint.Style.FILL);fill.setColor(col);fill.setShadowLayer(dp(5),0,dp(2),0x55000000);c.drawCircle(cx,cy,r,fill);fill.clearShadowLayer();
            int save=c.save();android.graphics.Path clip=new android.graphics.Path();clip.addCircle(cx,cy,r,android.graphics.Path.Direction.CW);c.clipPath(clip);
            float t=now()%1500/1500f,gx=cx+(-1.3f+2.6f*t)*r,band=r*.6f;
            sheen.setShader(new android.graphics.LinearGradient(gx-band,cy-r,gx+band,cy+r,new int[]{0x00ffffff,0x70ffffff,0x00ffffff},new float[]{0,.5f,1},android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(cx,cy,r,sheen);c.restoreToCount(save);
            if(icon!=null){icon.setTint(blend(GREEN,Color.WHITE,f));int s=(int)r;icon.setBounds((int)(cx-s/2),(int)(cy-s/2),(int)(cx+s/2),(int)(cy+s/2));icon.draw(c);}
            if(isShown()&&isAttachedToWindow())postInvalidateDelayed(40);
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int a=e.getActionMasked();LockSlide host=(LockSlide)getParent();
            if(a==MotionEvent.ACTION_DOWN){from=e.getRawX();armed=0;travel=Math.max(1,(host.getWidth()-getWidth())/2f-dp(6));animate().cancel();}
            else if(a==MotionEvent.ACTION_MOVE){pos=Math.max(-travel,Math.min(travel,e.getRawX()-from));setTranslationX(pos);host.trackAlpha(Math.abs(pos)/travel*1.3f);int now=pos>=travel*.9f?1:pos<=-travel*.9f?-1:0;if(now!=armed){armed=now;if(now!=0)performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);}invalidate();}
            else if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL){int go=a==MotionEvent.ACTION_UP?armed:0;armed=0;pos=0;host.trackAlpha(0);animate().translationX(0).setDuration(180).start();invalidate();if(go!=0&&now()-done>=3000){done=now();(go>0?answer:decline).run();}}
            return true;
        }
    }
    /** Blend two ARGB colours, f from 0 (a) to 1 (b). */
    private static int blend(int a,int b,float f){f=Math.max(0,Math.min(1,f));int aa=a>>>24,ar=(a>>16)&255,ag=(a>>8)&255,ab=a&255;int d=(int)(aa+((b>>>24)-aa)*f)<<24|(int)(ar+(((b>>16)&255)-ar)*f)<<16|(int)(ag+(((b>>8)&255)-ag)*f)<<8|(int)(ab+((b&255)-ab)*f);return d;}
    private final Host host;private final Avatars.Badge avatar;private final TextView name,number,status,note;private final TextView digits;
    private final LinearLayout grid,keys;private final FrameLayout panel;private final Round mute,pad,speaker,record,hold,hide,hangup;private final LinearLayout ends,tapRing;private final LockSlide lockRing;
    private final LinearLayout info,work;
    // Video (LAN extension-to-extension): a full-screen remote picture with a small self-preview and its own controls.
    private final FrameLayout videoLayer;private final SurfaceView remoteSurface;private final TextureView localTexture;private final TextView videoName,videoHint,vdigits;private final Round videoMute,videoSpeaker,videoRecord,videoFlip,videoPad,videoDowngrade,videoCamera,videoHangup;private final LinearLayout videoKeys;
    /** The “视频” button in the audio layout: upgrades an ongoing voice call to video (re-INVITE). */
    private final Round toVideo;
    /** Conference (server-mixed, extensions only): add people / member list, in both layouts. */
    private final Round addPeople,people,videoAdd,videoPeople;private boolean conferencing;
    private H264Encoder encoder;private H264Decoder decoder;
    private boolean videoOn,videoOffered,videoFront=true,videoWanted,surfReady,texReady,videoKeypad,videoAllowed,cameraOff;
    private boolean muted,recording,held;private int barHeight;
    /** After a tap, the engine needs a moment to report the new state; do not flip the button back meanwhile. */
    private long muteTap,recordTap;
    private static long now(){return android.os.SystemClock.elapsedRealtime();}

    CallScreen(Context c,boolean compact,int heightDp,Host host){
        super(c);this.host=host;setOrientation(compact?HORIZONTAL:VERTICAL);setGravity(Gravity.CENTER);setClickable(true);
        // The photo reaches under the system bars; the controls stay between them.
        final int side=dp(16),edge=dp(compact?8:20);setPadding(side,edge,side,edge);
        setOnApplyWindowInsetsListener((v,i)->{insL=i.getSystemWindowInsetLeft();insT=i.getSystemWindowInsetTop();insR=i.getSystemWindowInsetRight();insB=i.getSystemWindowInsetBottom();padFor(side,edge);return i;});
        padSide=side;padEdge=edge;
        info=new LinearLayout(c);info.setOrientation(VERTICAL);info.setGravity(Gravity.CENTER);
        name=text("",compact?26:32,Color.WHITE,true);name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.END);number=text("",16,SOFT,false);number.setSingleLine();number.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);status=text("",18,Color.WHITE,false);status.setPadding(0,dp(8),0,0);note=text("",13,SOFT,false);note.setPadding(0,dp(6),0,0);note.setMaxLines(3);
        int face=dp(compact?60:heightDp<600?64:104);avatar=new Avatars.Badge(c);LayoutParams ap=new LayoutParams(face,face);ap.bottomMargin=dp(compact||heightDp<600?8:16);info.addView(avatar,ap);
        for(TextView t:new TextView[]{name,number,status,note}){t.setGravity(Gravity.CENTER);info.addView(t,new LayoutParams(-1,-2));}
        int size=compact||heightDp<600?48:62;
        mute=new Round("静音",R.drawable.ic_call_mic,IDLE,size,()->{muted=!muted;muteTap=now();host.command("mute",muted);paint();});
        pad=new Round("拨号键",R.drawable.ic_call_keypad,IDLE,size,()->showKeys(true));
        speaker=new Round("免提",R.drawable.ic_call_speaker,IDLE,size,()->paintSpeaker(host.toggleSpeaker()));
        record=new Round("录音",R.drawable.ic_call_record,IDLE,size,()->{recording=!recording;recordTap=now();host.command("record",recording);callToast(recording?"开始录音，请告知对方":"录音已停止");paint();});
        hold=new Round("保持",R.drawable.ic_call_hold,IDLE,size,()->host.command("hold"));
        hide=new Round("收起",R.drawable.ic_call_minimize,IDLE,size,host::minimize);hide.icon.setContentDescription("收起通话界面，通话继续");
        toVideo=new Round("视频",R.drawable.ic_call_video,IDLE,size,this::askAddVideo);toVideo.icon.setContentDescription("切换到视频通话（仅分机互打）");
        addPeople=new Round("加人",R.drawable.ic_call_add_person,IDLE,size,()->host.conference(false));addPeople.icon.setContentDescription("邀请分机加入，转为多方会议");
        people=new Round("成员",R.drawable.ic_call_people,IDLE,size,()->host.conference(true));people.icon.setContentDescription("查看会议成员");
        grid=table(new Round[][]{{mute,pad,speaker},{record,hold,hide},{toVideo,addPeople,people}});
        keys=new LinearLayout(c);keys.setOrientation(VERTICAL);
        LinearLayout top=new LinearLayout(c);top.setGravity(Gravity.CENTER_VERTICAL);digits=text("",22,Color.WHITE,true);digits.setSingleLine();digits.setEllipsize(android.text.TextUtils.TruncateAt.START);digits.setGravity(Gravity.CENTER);digits.setPadding(dp(8),0,dp(8),0);top.addView(digits,new LayoutParams(0,-1,1));
        TextView close=text("收起键盘",14,Color.WHITE,true);close.setGravity(Gravity.CENTER);close.setPadding(dp(14),0,dp(14),0);close.setBackground(pill(IDLE));close.setClickable(true);close.setFocusable(true);close.setOnClickListener(v->showKeys(false));top.addView(close,new LayoutParams(-2,-1));keys.addView(top,new LayoutParams(-1,dp(40)));
        String[] all={"1","2","3","4","5","6","7","8","9","*","0","#"};
        for(int r=0;r<4;r++){LinearLayout line=new LinearLayout(c);for(int i=0;i<3;i++){String k=all[r*3+i];TextView b=text(k,24,Color.WHITE,true);b.setGravity(Gravity.CENTER);b.setBackground(pill(IDLE));b.setClickable(true);b.setFocusable(true);b.setSoundEffectsEnabled(false);b.setOnClickListener(v->{sent.append(k);digits.setText(sent);host.key(k);});LayoutParams p=new LayoutParams(0,-1,1);p.setMargins(dp(4),dp(4),dp(4),dp(4));line.addView(b,p);}keys.addView(line,new LayoutParams(-1,0,1));}
        panel=new FrameLayout(c);panel.addView(grid,new FrameLayout.LayoutParams(-1,-1));panel.addView(keys,new FrameLayout.LayoutParams(-1,-1));
        int main=compact||heightDp<600?56:70;
        hangup=new Round("挂断",R.drawable.ic_call_hangup,RED,main,()->host.command("hangup"));
        boolean low=compact||heightDp<600;barHeight=low?60:72;
        // Locked: a single slider (answer right, decline left), like iPhone. Unlocked: two tap buttons, like iPhone.
        lockRing=new LockSlide(c,barHeight-12,()->host.command("answer",videoOffered),()->host.command("hangup"));
        Round decline=new Round("拒绝",R.drawable.ic_call_hangup,RED,main,()->host.command("hangup")),pick=new Round("接听",R.drawable.ic_call_answer,GREEN,main,()->host.command("answer",videoOffered));
        tapRing=new LinearLayout(c);tapRing.addView(decline.view,new LayoutParams(0,-2,1));tapRing.addView(pick.view,new LayoutParams(0,-2,1));
        ends=new LinearLayout(c);ends.addView(hangup.view,new LayoutParams(0,-2,1));
        work=new LinearLayout(c);work.setOrientation(VERTICAL);work.setGravity(Gravity.BOTTOM);work.setClipChildren(false);
        int width=Math.min(getResources().getDisplayMetrics().widthPixels-dp(32),dp(400));
        if(compact){work.addView(panel,new LayoutParams(-1,0,1));work.addView(ends,new LayoutParams(-1,-2));work.addView(lockRing,new LayoutParams(-1,dp(barHeight)));work.addView(tapRing,new LayoutParams(-1,-2));addView(info,new LayoutParams(0,-1,1));addView(work,new LayoutParams(0,-1,1.25f));}
        else{
            work.addView(panel,new LayoutParams(-1,dp(Math.max(190,Math.min(290,heightDp*.42f)))));View space=new View(c);work.addView(space,new LayoutParams(1,dp(heightDp<600?8:22)));work.addView(ends,new LayoutParams(-1,-2));work.addView(lockRing,new LayoutParams(-1,dp(barHeight)));work.addView(tapRing,new LayoutParams(-1,-2));
            addView(info,new LayoutParams(width,0,1));addView(work,new LayoutParams(width,-2));
        }
        // Video overlay: hidden until a video call is active; fills the screen while the audio UI is hidden.
        videoLayer=new FrameLayout(c);videoLayer.setVisibility(GONE);videoLayer.setClipToPadding(false);setClipToPadding(false);videoLayer.setBackgroundColor(0xff000000);
        remoteSurface=new SurfaceView(c);videoLayer.addView(remoteSurface,new FrameLayout.LayoutParams(-1,-1));
        // Over the other side's picture while it has not opened (or has closed) its camera: each side decides
        // only about its own camera, so we may send ours while seeing nothing of theirs.
        remoteCover=text("对方没有打开视频",16,SOFT,false);remoteCover.setGravity(Gravity.CENTER);remoteCover.setBackgroundColor(0xff101218);remoteCover.setVisibility(GONE);videoLayer.addView(remoteCover,new FrameLayout.LayoutParams(-1,-1));
        remoteSurface.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder h){surfReady=true;startDecoder();}
            public void surfaceChanged(SurfaceHolder h,int f,int w,int hh){}
            public void surfaceDestroyed(SurfaceHolder h){surfReady=false;stopDecoder();}
        });
        localTexture=new TextureView(c);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(104),dp(150));lp.gravity=Gravity.TOP|Gravity.END;lp.topMargin=dp(16);lp.rightMargin=dp(16);
        localTexture.setElevation(dp(6));videoLayer.addView(localTexture,lp);
        localTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener(){
            public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st,int w,int hh){texReady=true;startEncoder();}
            public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st){texReady=false;stopEncoder();return true;}
            public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st,int w,int hh){}
            public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st){}
        });
        videoName=text("",20,Color.WHITE,true);videoName.setGravity(Gravity.CENTER);FrameLayout.LayoutParams np=new FrameLayout.LayoutParams(-1,-2);np.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;np.topMargin=dp(24);videoLayer.addView(videoName,np);
        videoHint=text("",13,SOFT,false);videoHint.setGravity(Gravity.CENTER);FrameLayout.LayoutParams hp=new FrameLayout.LayoutParams(-1,-2);hp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;hp.topMargin=dp(54);videoLayer.addView(videoHint,hp);
        int vmain=low?48:54;
        videoMute=new Round("静音",R.drawable.ic_call_mic,IDLE,vmain,()->{muted=!muted;muteTap=now();host.command("mute",muted);paint();});
        videoSpeaker=new Round("免提",R.drawable.ic_call_speaker,IDLE,vmain,()->paintSpeaker(host.toggleSpeaker()));
        videoRecord=new Round("录音",R.drawable.ic_call_record,IDLE,vmain,()->{recording=!recording;recordTap=now();host.command("record",recording);callToast(recording?"开始录音，请告知对方":"录音已停止");paint();});
        videoFlip=new Round("翻转",R.drawable.ic_call_flip,IDLE,vmain,this::flipCamera);
        videoPad=new Round("拨号键",R.drawable.ic_call_keypad,IDLE,vmain,()->showVideoKeys(true));
        videoDowngrade=new Round("切语音",R.drawable.ic_call_video,IDLE,vmain,()->{host.command("drop_video");callToast("正在切回语音…");});videoDowngrade.icon.setContentDescription("关闭视频，切回语音通话");videoDowngrade.view.setVisibility(GONE);
        videoCamera=new Round("关闭视频",R.drawable.ic_call_video,IDLE,vmain,this::toggleCamera);videoCamera.icon.setContentDescription("关闭我的视频，对方看不到我，我仍能看到对方");
        videoHangup=new Round("挂断",R.drawable.ic_call_hangup,RED,low?56:64,()->host.command("hangup"));
        videoAdd=new Round("加人",R.drawable.ic_call_add_person,IDLE,vmain,()->host.conference(false));videoAdd.icon.setContentDescription("邀请分机加入，转为多方会议");
        videoPeople=new Round("成员",R.drawable.ic_call_people,IDLE,vmain,()->host.conference(true));videoPeople.icon.setContentDescription("查看会议成员");
        // A DTMF keypad over the video, hidden until 拨号键 is tapped (e.g. navigating an IVR during a video call).
        videoKeys=new LinearLayout(c);videoKeys.setOrientation(VERTICAL);videoKeys.setBackgroundColor(0xcc000000);videoKeys.setVisibility(GONE);
        LinearLayout vtop=new LinearLayout(c);vtop.setGravity(Gravity.CENTER_VERTICAL);vdigits=text("",22,Color.WHITE,true);vdigits.setSingleLine();vdigits.setEllipsize(android.text.TextUtils.TruncateAt.START);vdigits.setGravity(Gravity.CENTER);vdigits.setPadding(dp(8),0,dp(8),0);vtop.addView(vdigits,new LayoutParams(0,-1,1));
        TextView vclose=text("收起键盘",14,Color.WHITE,true);vclose.setGravity(Gravity.CENTER);vclose.setPadding(dp(14),0,dp(14),0);vclose.setBackground(pill(IDLE));vclose.setClickable(true);vclose.setFocusable(true);vclose.setOnClickListener(v->showVideoKeys(false));vtop.addView(vclose,new LayoutParams(-2,-1));videoKeys.addView(vtop,new LayoutParams(-1,dp(44)));
        String[] vall={"1","2","3","4","5","6","7","8","9","*","0","#"};
        for(int r=0;r<4;r++){LinearLayout line=new LinearLayout(c);for(int i=0;i<3;i++){String k=vall[r*3+i];TextView b=text(k,24,Color.WHITE,true);b.setGravity(Gravity.CENTER);b.setBackground(pill(IDLE));b.setClickable(true);b.setFocusable(true);b.setSoundEffectsEnabled(false);b.setOnClickListener(v->{sent.append(k);vdigits.setText(sent);host.key(k);});LayoutParams p=new LayoutParams(0,-1,1);p.setMargins(dp(6),dp(6),dp(6),dp(6));line.addView(b,p);}videoKeys.addView(line,new LayoutParams(-1,0,1));}
        // Two rows of controls so the buttons fit a phone width, with the big hangup below.
        LinearLayout vrow1=new LinearLayout(c);vrow1.setGravity(Gravity.CENTER);for(Round r:new Round[]{videoMute,videoSpeaker,videoRecord,videoPad})vrow1.addView(r.view,marginView(dp(8)));
        LinearLayout vrow2=new LinearLayout(c);vrow2.setGravity(Gravity.CENTER);for(Round r:new Round[]{videoCamera,videoFlip,videoDowngrade,videoAdd,videoPeople})vrow2.addView(r.view,marginView(dp(8)));
        LinearLayout vbar=new LinearLayout(c);vbar.setOrientation(VERTICAL);vbar.setGravity(Gravity.CENTER_HORIZONTAL);vbar.addView(vrow1,new LayoutParams(-2,-2));View vg1=new View(c);vbar.addView(vg1,new LayoutParams(1,dp(10)));vbar.addView(vrow2,new LayoutParams(-2,-2));View vgap=new View(c);vbar.addView(vgap,new LayoutParams(1,dp(14)));vbar.addView(videoHangup.view,new LayoutParams(-2,-2));
        FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(-1,-2);bp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;bp.bottomMargin=dp(24);videoLayer.addView(vbar,bp);
        FrameLayout.LayoutParams kp=new FrameLayout.LayoutParams(-1,-1);videoLayer.addView(videoKeys,kp);
        addView(videoLayer,new LayoutParams(-1,-1));
        videoLayer.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol||b-t!=ob-ot)post(this::fitRemote);});
        digits.setText(sent);
    }
    private int insL,insT,insR,insB,padSide,padEdge;
    /** Voice: the controls sit between the system bars with a margin. Video: the picture reaches every edge of
     *  the screen (under the bars), only the buttons and names keep clear of them. */
    private void padFor(int side,int edge){
        if(videoOn){setPadding(0,0,0,0);videoLayer.setPadding(insL,insT,insR,insB);}
        else{setPadding(side+insL,edge+insT,side+insR,edge+insB);videoLayer.setPadding(0,0,0,0);}
        for(View v:new View[]{remoteSurface,remoteCover}){if(v==null)continue;FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)v.getLayoutParams();int l=videoOn?-insL:0,t=videoOn?-insT:0,r=videoOn?-insR:0,b=videoOn?-insB:0;if(p.leftMargin!=l||p.topMargin!=t||p.rightMargin!=r||p.bottomMargin!=b){p.setMargins(l,t,r,b);v.setLayoutParams(p);}}
    }
    /** In a conference the server sends one 16:9 grid (always landscape, everyone incl. ourselves, with numbers):
     *  show it whole, never cropped, and drop the self-preview (kept alive at alpha 0: it feeds the encoder). */
    private int videoW,videoH;
    /** A call's picture fills the whole screen keeping its shape (the overflow is cut off), unless that would cut
     *  off more than a quarter of it (a landscape picture on a portrait phone): then it is shown whole. */
    private void fitRemote(){
        FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)remoteSurface.getLayoutParams();int w=getWidth()>0?getWidth():videoLayer.getWidth(),h=getHeight()>0?getHeight():videoLayer.getHeight();
        int pw=-1,ph=-1;if(conferencing&&w>0&&h>0){if(w*9<=h*16){pw=w;ph=w*9/16;}else{ph=h;pw=h*16/9;}}
        else if(videoW>0&&videoH>0&&w>0&&h>0){float cover=Math.max(w/(float)videoW,h/(float)videoH),fit=Math.min(w/(float)videoW,h/(float)videoH);float kept=fit/cover;float k=kept>=0.75f?cover:fit;pw=Math.round(videoW*k);ph=Math.round(videoH*k);}
        if(p.width!=pw||p.height!=ph||p.gravity!=Gravity.CENTER){p.width=pw;p.height=ph;p.gravity=Gravity.CENTER;remoteSurface.setLayoutParams(p);}
        localTexture.setAlpha(conferencing?0f:1f);
    }
    private LayoutParams marginView(int m){LayoutParams p=new LayoutParams(-2,-2);p.setMargins(m,0,m,0);return p;}
    /** Flip front/back; the encoder restarts and emits a fresh keyframe, the preview mirrors the front lens. */
    private void flipCamera(){videoFront=!videoFront;if(encoder!=null)encoder.flip();if(localTexture!=null)localTexture.setScaleX(videoFront?-1:1);videoFlip.set(false,videoFront?"转后置":"转前置","切换前后摄像头");}
    /** 关闭视频 / 打开视频: our own camera only, told to the other side (re-INVITE). Closing ours does not stop
     *  the other side's picture; opening ours asks the other side to open its own too. */
    private void toggleCamera(){
        if(cameraOff){host.command("add_video");callToast("正在打开视频…");}
        else{host.command("drop_video");callToast("正在关闭我的视频…");}
    }
    private void paintCamera(){
        videoCamera.icon.setImageResource(cameraOff?R.drawable.ic_call_camera_off:R.drawable.ic_call_video);
        videoCamera.set(cameraOff,cameraOff?"打开视频":"关闭视频",cameraOff?"我的视频已关闭，点击打开":"关闭我的视频，对方看不到我，我仍能看到对方");
        videoFlip.enable(!cameraOff);
    }
    private TextView remoteCover;private boolean remoteOn=true;
    /** Which way pictures go now: we send (our camera on) / we receive (the other side's camera on). */
    private void applyDirections(boolean send,boolean recv,String time){
        if(!videoOn)return;
        if(cameraOff==send){cameraOff=!send;if(cameraOff){stopEncoder();if(localTexture!=null)localTexture.setVisibility(INVISIBLE);}else{if(localTexture!=null)localTexture.setVisibility(VISIBLE);startEncoder();}paintCamera();}
        if(remoteOn!=recv){remoteOn=recv;remoteCover.setVisibility(recv?GONE:VISIBLE);}
        set(videoHint,!recv?"对方没有打开视频，对方能看到你":cameraOff?"你的视频已关闭，对方看不到你":time);
    }
    private void startEncoder(){if(!videoWanted||!texReady||encoder!=null||cameraOff)return;android.graphics.SurfaceTexture st=localTexture.getSurfaceTexture();if(st==null)return;st.setDefaultBufferSize(1280,720);localTexture.setScaleX(videoFront?-1:1);encoder=new H264Encoder();encoder.open(videoFront,new Surface(st));}
    private void stopEncoder(){if(encoder!=null){encoder.release();encoder=null;}}
    private void startDecoder(){if(!videoWanted||!surfReady||decoder!=null)return;decoder=new H264Decoder(remoteSurface.getHolder().getSurface(),(w,h)->post(()->{if(w!=videoW||h!=videoH){videoW=w;videoH=h;fitRemote();}}));decoder.start();}
    private void stopDecoder(){if(decoder!=null){decoder.release();decoder=null;}}
    @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();stopEncoder();stopDecoder();}
    private String place="";
    /** Shown during an emergency call instead of other hints. */
    void place(String text){if(!text.equals(place)){place=text;avatar.setVisibility(text.isEmpty()?VISIBLE:GONE);note.setTextSize(text.isEmpty()?13:17);note.setTextColor(text.isEmpty()?SOFT:Color.WHITE);note.setMaxLines(text.isEmpty()?3:5);}}
    /** True when Back only closed the keypad. */
    boolean back(){if(videoOn&&videoKeypad){showVideoKeys(false);return true;}if(!keypad||keys.getVisibility()!=VISIBLE)return false;showKeys(false);return true;}
    void update(JSONObject s,String contact,Avatars.Face face,boolean speakerOn){
        avatar.show(face);
        String state=s.optString("state"),peer=s.optString("peer"),detail=s.optString("detail"),ended=s.optString("ended");boolean ringing=state.equals("ringing"),active=state.equals("active");
        videoOffered=s.optBoolean("video_offered");boolean nowVideo=active&&s.optBoolean("video");
        if(now()-muteTap>1200)muted=s.optBoolean("muted");if(now()-recordTap>1200)recording=s.optBoolean("recording");held=s.optBoolean("held");
        String user=shortNumber(peer);boolean hidden=Numbers.hidden(peer);set(name,contact.isEmpty()?hidden?"未知号码":user:contact);set(number,contact.isEmpty()?hidden?"对方隐藏了号码":Countries.of(user):user);number.setVisibility(number.length()==0?GONE:VISIBLE);
        JSONObject conf=s.optJSONObject("conference");boolean wasConf=conferencing;conferencing=conf!=null;
        if(conf!=null){
            String room=conf.optString("room");String title=room.isEmpty()?Lang.L("多方会议"):Lang.L("会议室")+" "+room;
            if(ringing){String who=contact.isEmpty()?user:contact;set(name,title);set(number,who+" "+Lang.L("邀请您参加会议"));}
            else{set(name,title);set(number,Conference.joined(conf)+" "+Lang.L("人在会议中"));}
            number.setVisibility(VISIBLE);
        }
        if(wasConf!=conferencing)post(this::fitRemote);
        int t=s.optInt("timer");String time=t>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",t/3600,t/60%60,t%60):String.format(Locale.ROOT,"%02d:%02d",t/60,t%60);
        set(status,ringing?(conf!=null?(videoOffered?"视频会议邀请":"会议邀请"):videoOffered?"视频来电":"来电"):active?(held?"通话保持 · ":"")+time+(recording?" · ● 录音中":""):ended.isEmpty()?"呼叫中":ended);
        set(note,!place.isEmpty()?place:active&&!detail.startsWith("已接通")?detail:"");
        boolean locked=ringing&&isLocked();panel.setVisibility(ringing?INVISIBLE:VISIBLE);lockRing.setVisibility(locked?VISIBLE:GONE);tapRing.setVisibility(ringing&&!locked?VISIBLE:GONE);ends.setVisibility(ringing?GONE:VISIBLE);mute.enable(ended.isEmpty());record.enable(ended.isEmpty());
        pad.enable(active);hold.enable(active);if(!active)keypad=false;grid.setVisibility(keypad?INVISIBLE:VISIBLE);keys.setVisibility(keypad?VISIBLE:GONE);
        // “视频” upgrade button: only while a voice call is up and the account allows extension video.
        videoAllowed=s.optBoolean("video_allowed")&&(Conference.extension(user)||conf!=null);boolean canUpgrade=active&&videoAllowed&&!nowVideo;   // not for outside numbers
        toVideo.view.setVisibility(canUpgrade?VISIBLE:GONE);toVideo.enable(canUpgrade&&ended.isEmpty());videoWaiting=s.optBoolean("video_waiting");toVideo.set(videoWaiting,videoWaiting?"取消请求":"视频",videoWaiting?"等待对方同意打开视频，点一下取消请求":"切换到视频通话（仅分机互打）");
        // 加人: the server offers conferences and this is an extension call or already a conference. Outside lines: no.
        boolean offered=s.optJSONObject("conference_caps")!=null,canAdd=active&&offered&&ended.isEmpty()&&(conf!=null||Conference.extension(user));
        addPeople.view.setVisibility(canAdd?VISIBLE:GONE);people.view.setVisibility(active&&conf!=null?VISIBLE:GONE);
        videoAdd.view.setVisibility(canAdd?VISIBLE:GONE);videoPeople.view.setVisibility(active&&conf!=null?VISIBLE:GONE);
        View vr=(View)toVideo.view.getParent();if(vr!=null)vr.setVisibility(canUpgrade||canAdd||conf!=null&&active?VISIBLE:GONE);
        paint();paintSpeaker(speakerOn);
        boolean vsend=s.optBoolean("video_send",true),vrecv=s.optBoolean("video_recv",true);
        setVideo(nowVideo,vsend,conf!=null?name.getText().toString():contact.isEmpty()?user:contact,time);
        applyDirections(vsend,vrecv||conf!=null,time);
    }
    /** Switch between the audio layout and the full-screen video layout, starting/stopping the codec. */
    private void setVideo(boolean on,boolean send,String who,String time){
        if(videoOn!=on){videoOn=on;videoWanted=on;padFor(padSide,padEdge);videoLayer.setVisibility(on?VISIBLE:GONE);info.setVisibility(on?GONE:VISIBLE);work.setVisibility(on?GONE:VISIBLE);
            // the camera opens only while we send our picture (we may only be receiving the other side's)
            if(on){cameraOff=!send;remoteOn=true;remoteCover.setVisibility(GONE);if(localTexture!=null)localTexture.setVisibility(send?VISIBLE:INVISIBLE);VideoLink.active(true);startDecoder();startEncoder();paintCamera();}else{VideoLink.active(false);stopEncoder();stopDecoder();showVideoKeys(false);}}
        if(on){set(videoName,who);videoFlip.set(false,videoFront?"转后置":"转前置","切换前后摄像头");}
    }
    private void showVideoKeys(boolean on){videoKeypad=on;videoKeys.setVisibility(on?VISIBLE:GONE);if(on)vdigits.setText(sent);}
    /** The “视频” button: upgrade a voice call to video (re-INVITE). The engine adds video within the current dialog. */
    private boolean videoWaiting;
    /** Ask the other side to turn on video; while it is being asked ("等待对方同意"), the same button withdraws the request. */
    private void askAddVideo(){if(!videoAllowed){callToast("当前通话不支持视频（需分机互打）");return;}if(videoWaiting){host.command("video_cancel");callToast("正在取消视频请求…");return;}host.command("add_video");callToast("正在请求开启视频…");}
    private boolean isLocked(){android.app.KeyguardManager k=(android.app.KeyguardManager)getContext().getSystemService(Context.KEYGUARD_SERVICE);return k!=null&&k.isKeyguardLocked();}
    private void paint(){
        mute.icon.setImageResource(muted?R.drawable.ic_call_mic_off:R.drawable.ic_call_mic);mute.set(muted,muted?"已静音":"静音",muted?"已静音，点击取消":"静音");
        record.set(recording,recording?"录音中":"录音",recording?"正在录音，点击停止":"开始录音");if(recording)record.icon.setColorFilter(RED);
        hold.set(held,held?"恢复":"保持",held?"通话已保持，点击恢复":"保持通话");
        // Mirror mute/record state onto the video controls so both layouts stay in step.
        videoMute.icon.setImageResource(muted?R.drawable.ic_call_mic_off:R.drawable.ic_call_mic);videoMute.set(muted,muted?"已静音":"静音",muted?"已静音，点击取消":"静音");
        videoRecord.set(recording,recording?"录音中":"录音",recording?"正在录音，点击停止":"开始录音");if(recording)videoRecord.icon.setColorFilter(RED);
    }
    private void paintSpeaker(boolean on){speaker.set(on,on?"免提开":"免提",on?"免提已打开，点击关闭":"打开免提");videoSpeaker.set(on,on?"免提开":"免提",on?"免提已打开，点击关闭":"打开免提");}
    private void showKeys(boolean on){keypad=on;grid.setVisibility(on?INVISIBLE:VISIBLE);keys.setVisibility(on?VISIBLE:GONE);}
    /** 1202 for sip:1202@server; other text unchanged. */
    static String shortNumber(String peer){return Numbers.user(peer);}
    private static void set(TextView t,String s){String v=Lang.L(s);if(!v.contentEquals(t.getText()))t.setText(v);}
    private LinearLayout table(Round[][] rows){LinearLayout out=new LinearLayout(getContext());out.setOrientation(VERTICAL);for(Round[] r:rows){LinearLayout line=new LinearLayout(getContext());for(Round b:r)line.addView(b.view,new LayoutParams(0,-1,1));out.addView(line,new LayoutParams(-1,0,1));}return out;}
    private void callToast(String s){if(s==null||s.trim().isEmpty())return;Toast.makeText(getContext(),Lang.L(s),Toast.LENGTH_SHORT).show();}
    private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(getContext());t.setText(Lang.L(s));t.setTextSize(size);t.setTextColor(color);t.setShadowLayer(dp(3),0,dp(1),0x99000000);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private Drawable circle(int color){GradientDrawable g=new GradientDrawable();g.setShape(GradientDrawable.OVAL);g.setColor(color);return g;}
    private Drawable pill(int color){GradientDrawable g=new GradientDrawable();g.setCornerRadius(dp(24));g.setColor(color);return g;}
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
}
