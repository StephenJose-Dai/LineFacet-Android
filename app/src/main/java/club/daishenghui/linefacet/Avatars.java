package club.daishenghui.linefacet;
import android.content.*;import android.graphics.*;import android.net.Uri;import android.view.View;import org.json.JSONObject;import java.io.*;import java.util.*;

/** Pictures beside contacts, calls and messages. People are round; institutions are rounded squares. */
final class Avatars {
    private static final int SIZE=384;private static final int[] COLORS={0xff5b7cf0,0xff8a63e8,0xff2fa58c,0xffd9822b,0xffcf5a86,0xff3c97c9,0xff6b9b37,0xffb5654a};
    /** What to draw: a picture, otherwise a letter, otherwise the outline of a person. */
    static final class Face {final Bitmap image;final String text;final int color;final boolean square;Face(Bitmap image,String text,int color,boolean square){this.image=image;this.text=text;this.color=color;this.square=square;}}
    private static final android.util.LruCache<String,Bitmap> cache=new android.util.LruCache<String,Bitmap>(16<<20){@Override protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
    private Avatars(){}
    /** The contact's picture first, then the institution's logo, then the first letter of the name. */
    static Face of(Context c,String peer){if(Groups.is(peer))return Groups.face();JSONObject o=Contacts.find(c,peer);if(o!=null)return of(c,o);Brands.Brand b=Brands.find(CallScreen.shortNumber(peer));return b!=null?brand(c,b):new Face(null,"",0xff9a9fba,false);}
    static Face of(Context c,JSONObject contact){
        Bitmap b=load(c,contact.optString("avatar"));if(b!=null)return new Face(b,"",0,false);
        for(String n:Contacts.numbers(contact)){Brands.Brand x=Brands.find(CallScreen.shortNumber(n));if(x!=null)return brand(c,x);}return letter(contact.optString("name"));
    }
    static Face letter(String name){String n=name.trim();if(n.isEmpty())return new Face(null,"",0xff9a9fba,false);return new Face(null,n.substring(0,n.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT),COLORS[(n.hashCode()&0x7fffffff)%COLORS.length],false);}
    static Face picture(Bitmap b){return new Face(b,"",0,false);}
    private static Face brand(Context c,Brands.Brand b){return new Face(BrandIcons.get(c,b),b.text,b.color,true);}

    private static File directory(Context c){File d=new File(c.getFilesDir(),"avatars");d.mkdirs();return d;}
    static Bitmap load(Context c,String name){
        if(!name.matches("[0-9a-f-]{36}\\.jpg"))return null;Bitmap b=cache.get(name);if(b!=null)return b;File f=new File(directory(c),name);if(!f.isFile())return null;b=BitmapFactory.decodeFile(f.getPath());if(b!=null)cache.put(name,b);return b;
    }
    /** Returns the file name to keep in the contact. */
    static String save(Context c,Bitmap b)throws IOException{
        String name=UUID.randomUUID()+".jpg";File f=new File(directory(c),name);try(FileOutputStream out=new FileOutputStream(f)){if(!b.compress(Bitmap.CompressFormat.JPEG,90,out))throw new IOException("无法保存头像");}catch(IOException e){f.delete();throw e;}cache.put(name,b);return name;
    }
    /** Removes pictures that no contact uses any more. */
    static void prune(Context c,Collection<JSONObject> contacts){Set<String> used=new HashSet<>();for(JSONObject o:contacts)used.add(o.optString("avatar"));File[] all=directory(c).listFiles();if(all!=null)for(File f:all)if(!used.contains(f.getName()))f.delete();}
    /** A chosen photo, upright and small enough to show for cropping. Call from a background thread. */
    static Bitmap open(Context c,Uri uri)throws IOException{
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;try(InputStream in=stream(c,uri)){BitmapFactory.decodeStream(in,null,o);}if(o.outWidth<=0||o.outHeight<=0)throw new IOException("无法识别这张图片");
        o.inJustDecodeBounds=false;o.inSampleSize=1;while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>2048)o.inSampleSize*=2;Bitmap b;try(InputStream in=stream(c,uri)){b=BitmapFactory.decodeStream(in,null,o);}if(b==null)throw new IOException("无法打开这张图片");
        int turn=0;try(InputStream in=stream(c,uri)){int e=new android.media.ExifInterface(in).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1);turn=e==6?90:e==3?180:e==8?270:0;}catch(IOException|RuntimeException ignored){}
        if(turn==0)return b;Matrix m=new Matrix();m.postRotate(turn);return Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
    }
    private static InputStream stream(Context c,Uri uri)throws IOException{InputStream in=c.getContentResolver().openInputStream(uri);if(in==null)throw new IOException("无法读取图片");return in;}

    static void draw(Canvas c,Face f,float size){
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);RectF box=new RectF(0,0,size,size);float round=f.square?size*.24f:size/2;
        if(f.image!=null){
            int w=f.image.getWidth(),h=f.image.getHeight();float scale=size/Math.min(w,h);Matrix m=new Matrix();m.setScale(scale,scale);m.postTranslate((size-w*scale)/2,(size-h*scale)/2);
            BitmapShader s=new BitmapShader(f.image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);s.setLocalMatrix(m);p.setShader(s);c.drawRoundRect(box,round,round,p);
            p.setShader(null);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(Math.max(1,size*.012f));p.setColor(0x22000000);float in=p.getStrokeWidth()/2;c.drawRoundRect(new RectF(in,in,size-in,size-in),round-in,round-in,p);return;
        }
        p.setColor(f.color);c.drawRoundRect(box,round,round,p);p.setColor(Color.WHITE);
        if(f.text.isEmpty()){c.drawCircle(size/2,size*.39f,size*.155f,p);c.save();c.clipRect(0,0,size,size*.8f);c.drawOval(new RectF(size*.23f,size*.59f,size*.77f,size*1.13f),p);c.restore();return;}
        p.setTextAlign(Paint.Align.CENTER);p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextSize(size*.46f);Paint.FontMetrics m=p.getFontMetrics();c.drawText(f.text,size/2,size/2-(m.ascent+m.descent)/2,p);
    }
    /** For notifications. */
    static Bitmap icon(Context c,String peer){int size=(int)(48*c.getResources().getDisplayMetrics().density+.5f);Bitmap b=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);draw(new Canvas(b),of(c,peer),size);return b;}

    static final class Badge extends View {
        private Face face=new Face(null,"",0xff9a9fba,false);
        Badge(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void show(Face f){if(f.image==face.image&&f.text.equals(face.text)&&f.color==face.color&&f.square==face.square)return;face=f;invalidate();}
        @Override protected void onDraw(Canvas c){float s=Math.min(getWidth(),getHeight());c.save();c.translate((getWidth()-s)/2,(getHeight()-s)/2);Avatars.draw(c,face,s);c.restore();}
    }

    /** Drag and pinch a photo behind a round window. */
    static final class Crop extends View {
        private final Bitmap photo;private final android.view.ScaleGestureDetector pinch;private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG|Paint.ANTI_ALIAS_FLAG),shade=new Paint(Paint.ANTI_ALIAS_FLAG);
        private float zoom=1,x,y,lastX,lastY;private boolean placed;private int fingers;
        Crop(Context c,Bitmap photo){
            super(c);this.photo=photo;shade.setColor(0xaa14122a);setContentDescription("拖动和双指缩放来调整头像");
            pinch=new android.view.ScaleGestureDetector(c,new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){@Override public boolean onScale(android.view.ScaleGestureDetector d){float before=scale(),fx=d.getFocusX(),fy=d.getFocusY();zoom=Math.max(1,Math.min(6,zoom*d.getScaleFactor()));float k=scale()/before;x=fx-(fx-x)*k;y=fy-(fy-y)*k;keep();return true;}});
        }
        private float side(){return Math.min(getWidth(),getHeight());}
        private float scale(){return zoom*side()/Math.min(photo.getWidth(),photo.getHeight());}
        /** The window is always covered. */
        private void keep(){float s=side(),l=(getWidth()-s)/2,t=(getHeight()-s)/2,w=photo.getWidth()*scale(),h=photo.getHeight()*scale();x=Math.min(l,Math.max(l+s-w,x));y=Math.min(t,Math.max(t+s-h,y));invalidate();}
        @Override protected void onMeasure(int w,int h){int s=MeasureSpec.getSize(w);if(MeasureSpec.getMode(h)!=MeasureSpec.UNSPECIFIED)s=Math.min(s,MeasureSpec.getSize(h));setMeasuredDimension(MeasureSpec.getSize(w),s);}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){if(!placed&&w>0&&h>0){placed=true;x=(w-photo.getWidth()*scale())/2;y=(h-photo.getHeight()*scale())/2;}keep();}
        @Override public boolean onTouchEvent(android.view.MotionEvent e){
            pinch.onTouchEvent(e);int n=e.getPointerCount()-(e.getActionMasked()==android.view.MotionEvent.ACTION_POINTER_UP?1:0);float cx=0,cy=0;for(int i=0;i<e.getPointerCount();i++)if(e.getActionMasked()!=android.view.MotionEvent.ACTION_POINTER_UP||i!=e.getActionIndex()){cx+=e.getX(i)/n;cy+=e.getY(i)/n;}
            if(e.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)getParent().requestDisallowInterceptTouchEvent(true);else if(n==fingers&&!pinch.isInProgress()){x+=cx-lastX;y+=cy-lastY;keep();}fingers=n;lastX=cx;lastY=cy;return true;
        }
        @Override protected void onDraw(Canvas c){
            Matrix m=new Matrix();m.setScale(scale(),scale());m.postTranslate(x,y);c.drawColor(0xff14122a);c.drawBitmap(photo,m,paint);float s=side();Path hole=new Path();hole.setFillType(Path.FillType.EVEN_ODD);hole.addRect(0,0,getWidth(),getHeight(),Path.Direction.CW);hole.addCircle(getWidth()/2f,getHeight()/2f,s/2,Path.Direction.CW);c.drawPath(hole,shade);
        }
        Bitmap result(){float s=side(),k=SIZE/s;Bitmap out=Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(out);c.drawColor(Color.WHITE);Matrix m=new Matrix();m.setScale(scale(),scale());m.postTranslate(x-(getWidth()-s)/2,y-(getHeight()-s)/2);m.postScale(k,k);c.drawBitmap(photo,m,paint);return out;}
    }
}
