package club.daishenghui.linefacet;
import android.content.Context;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.view.*;import android.view.animation.LinearInterpolator;import android.widget.*;
import java.io.File;import java.util.*;

/** Photo behind the call screen: still, or slowly moving with fades between photos. Falls back to a plain gradient. */
final class BackdropView extends FrameLayout {
    private static final int STAY=14000,FADE=1400;
    private final ImageView[] layers=new ImageView[2];private final View shade;private final TextView credit;private final List<Bitmap> photos=new ArrayList<>();
    private Backdrops.Choice choice;private int front,index,generation;private boolean moving,running;
    private final Runnable step=this::advance;
    BackdropView(Context c){
        super(c);setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xff3b2d86,0xff17123a}));
        for(int i=0;i<2;i++){layers[i]=new ImageView(c);layers[i].setScaleType(ImageView.ScaleType.CENTER_CROP);layers[i].setAlpha(0f);addView(layers[i],new LayoutParams(-1,-1));}
        // Darkens the photo enough for white text and buttons on any motif.
        shade=new View(c);shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xa6000000,0x59000000,0xbf000000}));addView(shade,new LayoutParams(-1,-1));
        credit=new TextView(c);credit.setTextSize(9);credit.setTextColor(0xa6ffffff);credit.setSingleLine();credit.setEllipsize(android.text.TextUtils.TruncateAt.END);credit.setGravity(Gravity.CENTER);LayoutParams p=new LayoutParams(-1,-2,Gravity.BOTTOM);int d=(int)(8*getResources().getDisplayMetrics().density);p.setMargins(2*d,0,2*d,d/3);addView(credit,p);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setOnApplyWindowInsetsListener((v,i)->{p.bottomMargin=d/3+i.getSystemWindowInsetBottom();credit.setLayoutParams(p);return i;});
    }
    boolean empty(){return choice==null;}
    void set(Backdrops.Choice next){
        if(next==choice)return;stop();choice=next;photos.clear();index=0;final int id=++generation;for(ImageView v:layers){v.setImageDrawable(null);v.setAlpha(0f);}credit.setText("");if(next==null)return;
        Size target=new Size(getResources().getDisplayMetrics().widthPixels,getResources().getDisplayMetrics().heightPixels);
        Thread t=new Thread(()->{for(File f:next.files){Bitmap b=decode(f,target);if(b!=null)post(()->{if(id==generation)loaded(b,next);});}},"linefacet-photo");t.setDaemon(true);t.start();
    }
    private static final class Size {final int w,h;Size(int w,int h){this.w=w;this.h=h;}}
    private static Bitmap decode(File f,Size t){
        try{BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeFile(f.getPath(),o);int s=1;while(o.outWidth/(s*2)>=t.w&&o.outHeight/(s*2)>=t.h)s*=2;o.inJustDecodeBounds=false;o.inSampleSize=s;return BitmapFactory.decodeFile(f.getPath(),o);}catch(OutOfMemoryError e){return null;}
    }
    private void loaded(Bitmap b,Backdrops.Choice from){
        photos.add(b);if(photos.size()>1)return;moving=from.moving;credit.setText(from.credit);front=0;ImageView v=layers[0];v.setImageBitmap(b);v.animate().alpha(1).setDuration(500).start();if(isShown())start();
    }
    /** Runs only while visible; a hidden call screen costs nothing. */
    @Override protected void onVisibilityChanged(View v,int visibility){super.onVisibilityChanged(v,visibility);if(isShown())start();else stop();}
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}
    private void start(){if(running||!moving||photos.isEmpty())return;running=true;layers[front].setAlpha(1f);drift(layers[front],index);postDelayed(step,STAY);}
    private void stop(){running=false;removeCallbacks(step);for(ImageView v:layers){v.animate().cancel();v.setScaleX(1);v.setScaleY(1);v.setTranslationX(0);v.setTranslationY(0);}if(!photos.isEmpty()){layers[front].setAlpha(1f);layers[1-front].setAlpha(0f);}}
    private void advance(){
        if(!running)return;index++;front=1-front;ImageView now=layers[front];now.setImageBitmap(photos.get(index%photos.size()));now.setAlpha(0f);now.bringToFront();shade.bringToFront();credit.bringToFront();
        drift(now,index);postDelayed(step,STAY);
    }
    private void drift(ImageView v,int n){
        float far=1.22f,near=1.08f;boolean in=n%2==0;float side=(n/2%2==0?1:-1)*.035f*Math.max(1,getWidth()),rise=.025f*Math.max(1,getHeight());
        v.setScaleX(in?near:far);v.setScaleY(in?near:far);v.setTranslationX(in?-side:side);v.setTranslationY(in?rise:-rise);
        v.animate().scaleX(in?far:near).scaleY(in?far:near).translationX(in?side:-side).translationY(in?-rise:rise).setInterpolator(new LinearInterpolator()).setDuration(STAY+FADE).start();
        if(v.getAlpha()<1){android.animation.ObjectAnimator a=android.animation.ObjectAnimator.ofFloat(v,View.ALPHA,0f,1f);a.setDuration(FADE);a.start();}
    }
}
