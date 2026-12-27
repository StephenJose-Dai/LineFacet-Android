package club.daishenghui.linefacet;
import android.content.Context;import android.graphics.Color;import android.graphics.Typeface;import android.graphics.drawable.*;import android.view.*;import android.widget.*;
import org.json.JSONObject;import java.util.*;

/** Full-screen view for a ringing, outgoing or connected call. Shows state only; actions go to the host. */
final class CallScreen extends LinearLayout {
    interface Host {void command(String name,Object... args);boolean toggleSpeaker();void key(String key);void minimize();}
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
        void set(boolean on,String text,String description){icon.setBackground(circle(on?ACTIVE:idle));icon.setColorFilter(on?DARK:Color.WHITE);label.setText(text);icon.setContentDescription(description);icon.setSelected(on);}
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
        final Disc knob;private final Runnable answer,decline;private float from,travel;private int armed;private long done;
        LockSlide(Context c,int size,Runnable answer,Runnable decline){
            super(c);this.answer=answer;this.decline=decline;setClipChildren(false);setContentDescription("来电，向右滑接听，向左滑拒接");
            GradientDrawable track=new GradientDrawable();track.setColor(0x1affffff);track.setCornerRadius(dp(50));track.setStroke(dp(1),0x33ffffff);setBackground(track);
            knob=new Disc(c){@Override public boolean onTouchEvent(MotionEvent e){return drag(e);}};knob.setImageResource(R.drawable.ic_call_answer);knob.setScaleType(ImageView.ScaleType.CENTER_INSIDE);int pad=dp(size*.24f);knob.setPadding(pad,pad,pad,pad);knob.setBackground(circle(0xffffffff));knob.setColorFilter(GREEN);knob.setElevation(dp(4));knob.setContentDescription("来电");knob.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams k=new FrameLayout.LayoutParams(dp(size),dp(size));k.gravity=Gravity.CENTER;addView(knob,k);
        }
        private boolean drag(MotionEvent e){
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN){from=e.getRawX();armed=0;travel=Math.max(1,(getWidth()-knob.getWidth())/2f-dp(6));knob.animate().cancel();}
            else if(a==MotionEvent.ACTION_MOVE){float m=Math.max(-travel,Math.min(travel,e.getRawX()-from));knob.setTranslationX(m);int now=m>=travel*.9f?1:m<=-travel*.9f?-1:0;if(now!=armed){armed=now;knob.setBackground(circle(now>0?GREEN:now<0?RED:0xffffffff));knob.setColorFilter(now==0?GREEN:Color.WHITE);if(now!=0)knob.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);}}
            else if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL){int go=a==MotionEvent.ACTION_UP?armed:0;armed=0;knob.setBackground(circle(0xffffffff));knob.setColorFilter(GREEN);knob.animate().translationX(0).setDuration(180).start();if(go!=0&&now()-done>=3000){done=now();(go>0?answer:decline).run();}}
            return true;
        }
    }
    private final Host host;private final Avatars.Badge avatar;private final TextView name,number,status,note;private final TextView digits;
    private final LinearLayout grid,keys;private final FrameLayout panel;private final Round mute,pad,speaker,record,hold,hide,hangup;private final LinearLayout ends,tapRing;private final LockSlide lockRing;
    private boolean muted,recording,held;private int barHeight;
    /** After a tap, the engine needs a moment to report the new state; do not flip the button back meanwhile. */
    private long muteTap,recordTap;
    private static long now(){return android.os.SystemClock.elapsedRealtime();}

    CallScreen(Context c,boolean compact,int heightDp,Host host){
        super(c);this.host=host;setOrientation(compact?HORIZONTAL:VERTICAL);setGravity(Gravity.CENTER);setClickable(true);
        // The photo reaches under the system bars; the controls stay between them.
        final int side=dp(16),edge=dp(compact?8:20);setPadding(side,edge,side,edge);
        setOnApplyWindowInsetsListener((v,i)->{v.setPadding(side+i.getSystemWindowInsetLeft(),edge+i.getSystemWindowInsetTop(),side+i.getSystemWindowInsetRight(),edge+i.getSystemWindowInsetBottom());return i;});
        LinearLayout info=new LinearLayout(c);info.setOrientation(VERTICAL);info.setGravity(Gravity.CENTER);
        name=text("",compact?26:32,Color.WHITE,true);name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.END);number=text("",16,SOFT,false);number.setSingleLine();number.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);status=text("",18,Color.WHITE,false);status.setPadding(0,dp(8),0,0);note=text("",13,SOFT,false);note.setPadding(0,dp(6),0,0);note.setMaxLines(3);
        int face=dp(compact?60:heightDp<600?64:104);avatar=new Avatars.Badge(c);LayoutParams ap=new LayoutParams(face,face);ap.bottomMargin=dp(compact||heightDp<600?8:16);info.addView(avatar,ap);
        for(TextView t:new TextView[]{name,number,status,note}){t.setGravity(Gravity.CENTER);info.addView(t,new LayoutParams(-1,-2));}
        int size=compact||heightDp<600?48:62;
        mute=new Round("静音",R.drawable.ic_call_mic,IDLE,size,()->{muted=!muted;muteTap=now();host.command("mute",muted);paint();});
        pad=new Round("拨号键",R.drawable.ic_call_keypad,IDLE,size,()->showKeys(true));
        speaker=new Round("免提",R.drawable.ic_call_speaker,IDLE,size,()->paintSpeaker(host.toggleSpeaker()));
        record=new Round("录音",R.drawable.ic_call_record,IDLE,size,()->{recording=!recording;recordTap=now();host.command("record",recording);Toast.makeText(getContext(),recording?"开始录音，请告知对方":"录音已停止",Toast.LENGTH_SHORT).show();paint();});
        hold=new Round("保持",R.drawable.ic_call_hold,IDLE,size,()->host.command("hold"));
        hide=new Round("收起",R.drawable.ic_call_minimize,IDLE,size,host::minimize);hide.icon.setContentDescription("收起通话界面，通话继续");
        grid=table(new Round[][]{{mute,pad,speaker},{record,hold,hide}});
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
        lockRing=new LockSlide(c,barHeight-12,()->host.command("answer"),()->host.command("hangup"));
        Round decline=new Round("拒绝",R.drawable.ic_call_hangup,RED,main,()->host.command("hangup")),pick=new Round("接听",R.drawable.ic_call_answer,GREEN,main,()->host.command("answer"));
        tapRing=new LinearLayout(c);tapRing.addView(decline.view,new LayoutParams(0,-2,1));tapRing.addView(pick.view,new LayoutParams(0,-2,1));
        ends=new LinearLayout(c);ends.addView(hangup.view,new LayoutParams(0,-2,1));
        LinearLayout work=new LinearLayout(c);work.setOrientation(VERTICAL);work.setGravity(Gravity.BOTTOM);work.setClipChildren(false);
        int width=Math.min(getResources().getDisplayMetrics().widthPixels-dp(32),dp(400));
        if(compact){work.addView(panel,new LayoutParams(-1,0,1));work.addView(ends,new LayoutParams(-1,-2));work.addView(lockRing,new LayoutParams(-1,dp(barHeight)));work.addView(tapRing,new LayoutParams(-1,-2));addView(info,new LayoutParams(0,-1,1));addView(work,new LayoutParams(0,-1,1.25f));}
        else{
            work.addView(panel,new LayoutParams(-1,dp(Math.max(190,Math.min(290,heightDp*.42f)))));View space=new View(c);work.addView(space,new LayoutParams(1,dp(heightDp<600?8:22)));work.addView(ends,new LayoutParams(-1,-2));work.addView(lockRing,new LayoutParams(-1,dp(barHeight)));work.addView(tapRing,new LayoutParams(-1,-2));
            addView(info,new LayoutParams(width,0,1));addView(work,new LayoutParams(width,-2));
        }
        digits.setText(sent);
    }
    private String place="";
    /** Shown during an emergency call instead of other hints. */
    void place(String text){if(!text.equals(place)){place=text;avatar.setVisibility(text.isEmpty()?VISIBLE:GONE);note.setTextSize(text.isEmpty()?13:17);note.setTextColor(text.isEmpty()?SOFT:Color.WHITE);note.setMaxLines(text.isEmpty()?3:5);}}
    /** True when Back only closed the keypad. */
    boolean back(){if(!keypad||keys.getVisibility()!=VISIBLE)return false;showKeys(false);return true;}
    void update(JSONObject s,String contact,Avatars.Face face,boolean speakerOn){
        avatar.show(face);
        String state=s.optString("state"),peer=s.optString("peer"),detail=s.optString("detail"),ended=s.optString("ended");boolean ringing=state.equals("ringing"),active=state.equals("active");
        if(now()-muteTap>1200)muted=s.optBoolean("muted");if(now()-recordTap>1200)recording=s.optBoolean("recording");held=s.optBoolean("held");
        String user=shortNumber(peer);boolean hidden=Numbers.hidden(peer);set(name,contact.isEmpty()?hidden?"未知号码":user:contact);set(number,contact.isEmpty()?hidden?"对方隐藏了号码":Countries.of(user):user);number.setVisibility(number.length()==0?GONE:VISIBLE);
        int t=s.optInt("timer");String time=t>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",t/3600,t/60%60,t%60):String.format(Locale.ROOT,"%02d:%02d",t/60,t%60);
        set(status,ringing?"来电":active?(held?"通话保持 · ":"")+time+(recording?" · ● 录音中":""):ended.isEmpty()?"呼叫中":ended);
        set(note,!place.isEmpty()?place:active&&!detail.startsWith("已接通")?detail:"");
        boolean locked=ringing&&isLocked();panel.setVisibility(ringing?INVISIBLE:VISIBLE);lockRing.setVisibility(locked?VISIBLE:GONE);tapRing.setVisibility(ringing&&!locked?VISIBLE:GONE);ends.setVisibility(ringing?GONE:VISIBLE);mute.enable(ended.isEmpty());record.enable(ended.isEmpty());
        pad.enable(active);hold.enable(active);if(!active)keypad=false;grid.setVisibility(keypad?INVISIBLE:VISIBLE);keys.setVisibility(keypad?VISIBLE:GONE);paint();paintSpeaker(speakerOn);
    }
    private boolean isLocked(){android.app.KeyguardManager k=(android.app.KeyguardManager)getContext().getSystemService(Context.KEYGUARD_SERVICE);return k!=null&&k.isKeyguardLocked();}
    private void paint(){
        mute.icon.setImageResource(muted?R.drawable.ic_call_mic_off:R.drawable.ic_call_mic);mute.set(muted,muted?"已静音":"静音",muted?"已静音，点击取消":"静音");
        record.set(recording,recording?"录音中":"录音",recording?"正在录音，点击停止":"开始录音");if(recording)record.icon.setColorFilter(RED);
        hold.set(held,held?"恢复":"保持",held?"通话已保持，点击恢复":"保持通话");
    }
    private void paintSpeaker(boolean on){speaker.set(on,on?"免提开":"免提",on?"免提已打开，点击关闭":"打开免提");}
    private void showKeys(boolean on){keypad=on;grid.setVisibility(on?INVISIBLE:VISIBLE);keys.setVisibility(on?VISIBLE:GONE);}
    /** 1202 for sip:1202@server; other text unchanged. */
    static String shortNumber(String peer){return Numbers.user(peer);}
    private static void set(TextView t,String s){if(!s.contentEquals(t.getText()))t.setText(s);}
    private LinearLayout table(Round[][] rows){LinearLayout out=new LinearLayout(getContext());out.setOrientation(VERTICAL);for(Round[] r:rows){LinearLayout line=new LinearLayout(getContext());for(Round b:r)line.addView(b.view,new LayoutParams(0,-1,1));out.addView(line,new LayoutParams(-1,0,1));}return out;}
    private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(getContext());t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setShadowLayer(dp(3),0,dp(1),0x99000000);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private Drawable circle(int color){GradientDrawable g=new GradientDrawable();g.setShape(GradientDrawable.OVAL);g.setColor(color);return g;}
    private Drawable pill(int color){GradientDrawable g=new GradientDrawable();g.setCornerRadius(dp(24));g.setColor(color);return g;}
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
}
