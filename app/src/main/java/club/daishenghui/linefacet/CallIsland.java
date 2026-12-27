package club.daishenghui.linefacet;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import org.json.JSONObject;
import java.util.Locale;

/** Black capsule; waveform is derived only from recent audio envelopes. */
public final class CallIsland extends View {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density,scaledDensity;
    private final float[] levels=new float[7], smooth=new float[7];
    private static final int GREEN=0xff55df81;
    private String state="",caption="",ended="";
    private int seconds;
    private long anchor;
    private boolean muted,held;
    public CallIsland(Context ctx){super(ctx);density=getResources().getDisplayMetrics().density;scaledDensity=getResources().getDisplayMetrics().scaledDensity;setFocusable(true);setClickable(true);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);}
    public static boolean visibleFor(String s){return "active".equals(s)||"dialing".equals(s)||"ringing".equals(s);}
    public void update(JSONObject snap){
        String s=snap.optString("state");int t=snap.optInt("timer");
        if(!s.equals(state)||t!=seconds){seconds=t;anchor=android.os.SystemClock.elapsedRealtime();}
        ended=snap.optString("ended");state=s;muted=snap.optBoolean("muted");held=snap.optBoolean("held");
        String desc=state.equals("ringing")?"来电":state.equals("dialing")?ended.isEmpty()?"呼叫中":ended:held?"通话保持":"通话中";
        String peer=snap.optString("peer");String next=desc+(peer.isEmpty()?"":"，"+peer)+"，点击返回电话";
        if(!next.equals(caption)){caption=next;setContentDescription(next);}
        if(!"active".equals(state))java.util.Arrays.fill(smooth,0);
        invalidate();
    }
    private String duration(){int t=seconds+(int)Math.max(0,(android.os.SystemClock.elapsedRealtime()-anchor)/1000);return t>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",t/3600,t/60%60,t%60):String.format(Locale.ROOT,"%02d:%02d",t/60,t%60);}
    @Override protected void onDraw(Canvas c){super.onDraw(c);float w=getWidth(),h=getHeight();if(w<=0||h<=0)return;
        p.setStyle(Paint.Style.FILL);p.setColor(0xff0b0b0d);c.drawRoundRect(0,0,w,h,h/2,h/2,p);
        float cy=h/2;float scale=Math.min(density,h/40f);float left=13*scale;
        // Handset symbol drawn as a small rounded arc with end caps.
        p.setColor(GREEN);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.6f*scale);p.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(left,cy-9*scale,left+17*scale,cy+8*scale,85,105,false,p);
        c.drawLine(left+1.1f*scale,cy-2*scale,left+4.1f*scale,cy-6*scale,p);c.drawLine(left+8*scale,cy+7*scale,left+12*scale,cy+4*scale,p);
        p.setStyle(Paint.Style.FILL);p.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));p.setTextSize(Math.min(13*scaledDensity,15*scale));p.setColor(GREEN);
        String label=state.equals("ringing")?"来电":state.equals("dialing")?ended.isEmpty()?"呼叫中":"未接通":held?"保持":duration();
        if(held&&"active".equals(state))label=duration()+" · 保持";
        float tx=left+22*scale;float waveWidth=35*scale;float start=w-13*scale-waveWidth;
        while(p.measureText(label)>start-tx-5*scale&&p.getTextSize()>9*scale)p.setTextSize(p.getTextSize()-scale);
        c.drawText(label,tx,cy-(p.ascent()+p.descent())/2,p);
        if("active".equals(state))VoiceLevels.sample(levels,muted,held);else java.util.Arrays.fill(levels,0);
        for(int i=0;i<levels.length;i++){
            float target=levels[i];smooth[i]+=(target-smooth[i])*(target>smooth[i]?.48f:.18f);
            float half=(1.2f+10f*smooth[i])*scale;float x=start+i*5.3f*scale;
            p.setColor(GREEN);p.setAlpha(held?110:255);c.drawRoundRect(x,cy-half,x+2.7f*scale,cy+half,1.35f*scale,1.35f*scale,p);
        }
        p.setAlpha(255);
        if(isShown()&&isAttachedToWindow()&&visibleFor(state))postInvalidateDelayed(33);
    }
}
