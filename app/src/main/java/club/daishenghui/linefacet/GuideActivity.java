package club.daishenghui.linefacet;
import android.app.Activity;import android.content.res.Configuration;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.os.*;import android.view.*;import android.widget.*;

/** Introduction after the first sign-in: one page for each main function. Shown again after an update. */
public final class GuideActivity extends Activity {
    static final String[][] PAGES={
        {"登录成功，欢迎使用","右上角显示“已注册”就可以打电话、收发短信了。断网或切换网络后会自动重新连接，不用再登录。"},
        {"输入数字就能找到人","在拨号页按姓名首字母对应的数字键，例如张三是 Z、S，按 97 就会出现。点一下名字直接呼出。"},
        {"拨打国外号码","长按 0 输入 +，再输入国家码和号码，例如日本是 +81。也可以点“拨打国外号码”选择国家。需要线路已开通国际长途。"},
        {"给联系人换上头像和铃声","每个联系人都可以设置头像、来电铃声和等待音，不看手机也知道是谁打来的。"},
        {"短信和通话录音","同一个号码的短信归在一起，点右下角的＋可以发给多个人。通话时点“录音”，或在设置里打开自动录音，在通话记录里播放和导出。录音前请告知对方。"},
        {"自己决定拦截谁","在“设置 > 骚扰拦截”添加号码、号段或短信关键词。点开通话或短信记录，也能直接加入黑名单。"},
        {"最后一步，不漏接电话","请允许 LineFacet 在后台运行，锁屏时才能及时收到来电。小米、华为、OPPO、vivo 手机还要打开自启动。\n从最近任务中划掉 LineFacet 就会退出，退出后收不到来电。"}};
    private static final int[][] COLORS={{0xff376de9,0xff8051f6},{0xff5a5cf0,0xffa04fe8},{0xff1e7fd6,0xff4a5ff0},{0xffd9578f,0xff8a4ff0},{0xff3a6be8,0xff19a5a0},{0xff4b3fc4,0xffb0489f},{0xff2b3a8f,0xff6a45d8}};
    private int page;private LinearLayout root,moving;private Art art;private TextView title,text,back,next,skip,allow;private LinearLayout dots;private float downX,downY;private final Handler ui=new Handler(Looper.getMainLooper());
    /** A call has to be answered on the main page behind this one. */
    private final Runnable watch=new Runnable(){public void run(){if(CallIsland.visibleFor(PhoneService.snapshot.optString("state"))){finish();return;}ui.postDelayed(this,400);}};
    /** Shown once after installing and once after every update. */
    static boolean seen(android.content.Context c){return BuildConfig.VERSION_NAME.equals(c.getSharedPreferences("linefacet",MODE_PRIVATE).getString("guide_version",""));}
    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);if(saved!=null)page=saved.getInt("page");getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.TRANSPARENT);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);setContentView(build());show(0);
    }
    LinearLayout build(){
        Configuration c=getResources().getConfiguration();boolean wide=c.screenWidthDp>c.screenHeightDp&&c.screenHeightDp<600;root=column();int side=dp(24),edge=dp(14);root.setPadding(side,edge,side,edge);root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(side+i.getSystemWindowInsetLeft(),edge+i.getSystemWindowInsetTop(),side+i.getSystemWindowInsetRight(),edge+i.getSystemWindowInsetBottom());return i;});
        skip=label("跳过",15,Color.WHITE,true);skip.setGravity(Gravity.CENTER);skip.setBackground(pill(0x30ffffff,18));skip.setOnClickListener(v->done());LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(dp(68),dp(36));sp.gravity=Gravity.END;root.addView(skip,sp);
        moving=new LinearLayout(this);moving.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);moving.setGravity(Gravity.CENTER);root.addView(moving,new LinearLayout.LayoutParams(-1,0,1));art=new Art(this);moving.addView(art,wide?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout words=column();words.setGravity(Gravity.CENTER);title=label("",wide?22:26,Color.WHITE,true);title.setGravity(Gravity.CENTER);text=label("",15,0xffe6e4ff,false);text.setGravity(Gravity.CENTER_HORIZONTAL);text.setLineSpacing(dp(4),1);text.setPadding(0,dp(12),0,0);text.setMinLines(wide?2:4);words.addView(title,new LinearLayout.LayoutParams(-1,-2));words.addView(text,new LinearLayout.LayoutParams(-1,-2));
        allow=label("允许后台运行",15,Color.WHITE,true);allow.setGravity(Gravity.CENTER);allow.setBackground(pill(0x40ffffff,22));allow.setOnClickListener(v->KeepAlive.askUnrestricted(this));LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(dp(170),dp(44));ap.gravity=Gravity.CENTER_HORIZONTAL;ap.topMargin=dp(6);words.addView(allow,ap);moving.addView(words,wide?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,-2));
        dots=new LinearLayout(this);dots.setGravity(Gravity.CENTER);root.addView(dots,new LinearLayout.LayoutParams(-1,dp(wide?24:44)));
        LinearLayout line=new LinearLayout(this);back=label("上一步",16,Color.WHITE,true);back.setGravity(Gravity.CENTER);back.setBackground(pill(0x30ffffff,26));back.setOnClickListener(v->go(-1));next=label("",16,0xff4a3fc9,true);next.setGravity(Gravity.CENTER);next.setBackground(pill(Color.WHITE,26));next.setOnClickListener(v->go(1));
        line.addView(back,new LinearLayout.LayoutParams(0,dp(52),1));LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(0,dp(52),1.6f);np.leftMargin=dp(12);line.addView(next,np);root.addView(line,new LinearLayout.LayoutParams(-1,-2));return root;
    }
    void page(int p){page=p;show(0);}
    /** direction: 1 comes from the right, -1 from the left, 0 without movement. */
    private void show(int direction){
        boolean last=page==PAGES.length-1;GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,COLORS[page]);root.setBackground(g);title.setText(PAGES[page][0]);text.setText(PAGES[page][1]);art.page=page;art.invalidate();
        back.setVisibility(page==0?View.GONE:View.VISIBLE);next.setText(last?"开始使用":"下一步");skip.setVisibility(last?View.INVISIBLE:View.VISIBLE);allow.setVisibility(last?View.VISIBLE:View.GONE);allowed();
        dots.removeAllViews();for(int i=0;i<PAGES.length;i++){View d=new View(this);d.setBackground(pill(i==page?Color.WHITE:0x55ffffff,4));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(i==page?24:8),dp(8));p.leftMargin=p.rightMargin=dp(4);dots.addView(d,p);}dots.setContentDescription("第 "+(page+1)+" 页，共 "+PAGES.length+" 页");
        if(direction!=0){moving.setTranslationX(dp(70)*direction);moving.setAlpha(0);moving.animate().translationX(0).alpha(1).setDuration(260).start();}
    }
    private void allowed(){boolean ok=KeepAlive.unrestricted(this);allow.setText(ok?"✓ 已允许":"允许后台运行");allow.setEnabled(!ok);allow.setAlpha(ok?.7f:1);}
    private void go(int by){int to=page+by;if(to>=PAGES.length){done();return;}if(to<0)return;page=to;show(by);}
    private void done(){getSharedPreferences("linefacet",MODE_PRIVATE).edit().putString("guide_version",BuildConfig.VERSION_NAME).apply();finish();}
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){downX=e.getX();downY=e.getY();}
        else if(e.getActionMasked()==MotionEvent.ACTION_UP){float x=e.getX()-downX,y=e.getY()-downY;if(Math.abs(x)>dp(60)&&Math.abs(x)>2*Math.abs(y)){if(x>0||page<PAGES.length-1)go(x<0?1:-1);e.setAction(MotionEvent.ACTION_CANCEL);}}
        return super.dispatchTouchEvent(e);
    }
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putInt("page",page);}
    @Override protected void onResume(){super.onResume();if(allow!=null)allowed();}
    @Override protected void onStart(){super.onStart();PhoneService.activityStarted();ui.post(watch);}
    @Override protected void onStop(){ui.removeCallbacks(watch);PhoneService.activityStopped();super.onStop();}
    @Override public void onBackPressed(){if(page>0)go(-1);else done();}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private TextView label(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private GradientDrawable pill(int color,float radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}

    /** Drawn illustrations on a field of 320 x 300 units. */
    static final class Art extends View {
        int page;private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);private Canvas c;
        private static final int INK=0xff2a2f55,GRAY=0xff8b90b0,PALE=0xffeef0fc,ACCENT=0xff634af1,GREEN=0xff19b967,RED=0xffe5484d;
        Art(android.content.Context x){super(x);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onDraw(Canvas canvas){
            c=canvas;float s=Math.min(getWidth()/320f,getHeight()/300f);if(s<=0)return;c.save();c.translate((getWidth()-320*s)/2,(getHeight()-300*s)/2);c.scale(s,s);
            circle(160,150,138,0x18ffffff);circle(160,150,108,0x1cffffff);
            switch(page){case 0:welcome();break;case 1:dial();break;case 2:world();break;case 3:contact();break;case 4:messages();break;case 5:shield();break;default:night();}c.restore();
        }
        private void welcome(){
            phone(96,14,128,262);box(106,34,108,34,14,0xff6a55f2);text("LineFacet",116,56,12,Color.WHITE,true,-1);box(172,43,34,16,8,0x44ffffff);text("已注册",189,54.5f,8,Color.WHITE,true,0);
            int[] fill={0xffe4e0ff,0xffdff5ea,0xffffe9dc,0xffe0ecff};String[] name={"电话","短信","录音","联系人"};int[] tint={ACCENT,GREEN,0xffe8872c,0xff376de9};
            for(int i=0;i<4;i++){float x=108+i%2*54,y=82+i/2*62;box(x,y,50,54,14,fill[i]);if(i==0)handset(x+25,y+21,10,tint[i],0);else if(i==1)bubble(x+13,y+11,24,18,tint[i]);else if(i==2)mic(x+25,y+21,tint[i]);else person(x+25,y+21,10,tint[i]);text(name[i],x+25,y+46,9,INK,true,0);}
            box(108,212,104,30,15,GREEN);handset(142,227,6,Color.WHITE,0);text("拨打",166,231.5f,12,Color.WHITE,true,0);
            circle(230,238,27,Color.WHITE);circle(230,238,22,GREEN);line(220,238,227,246,4.5f,Color.WHITE);line(227,246,241,230,4.5f,Color.WHITE);
        }
        private void dial(){
            box(44,18,232,62,22,Color.WHITE);circle(76,49,19,0xff8a63e8);text("张",76,56,18,Color.WHITE,true,0);text("张三",104,45,17,INK,true,-1);text("138 0013 8000",104,64,12,GRAY,false,-1);circle(246,49,17,GREEN);handset(246,49,8,Color.WHITE,0);
            box(44,92,232,194,26,0xf5ffffff);text("97",160,127,27,ACCENT,true,0);String[] n={"1","2","3","4","5","6","7","8","9"},l={"","ABC","DEF","GHI","JKL","MNO","PQRS","TUV","WXYZ"};
            for(int i=0;i<9;i++){float x=60+i%3*68,y=140+i/3*46;boolean on=i==8||i==6;box(x,y,62,40,20,on?ACCENT:PALE);text(n[i],x+31,y+(i==0?27:22),18,on?Color.WHITE:INK,true,0);text(l[i],x+31,y+34,8.5f,on?0xffdcd6ff:GRAY,true,0);}
            box(243,214,30,20,10,0xffffc24b);text("Z",258,229,13,INK,true,0);box(47,214,30,20,10,0xffffc24b);text("S",62,229,13,INK,true,0);
        }
        private void world(){
            circle(160,132,88,Color.WHITE);circle(160,132,80,0xff4aa3f5);c.save();Path globe=new Path();globe.addCircle(160,132,80,Path.Direction.CW);c.clipPath(globe);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.4f);p.setColor(0x88ffffff);c.drawOval(new RectF(122,52,198,212),p);c.drawLine(160,52,160,212,p);c.drawLine(80,132,240,132,p);c.drawArc(new RectF(70,40,250,112),25,130,false,p);c.drawArc(new RectF(70,152,250,224),205,130,false,p);p.setStyle(Paint.Style.FILL);c.restore();
            pin(112,112,RED);pin(206,98,0xffffc24b);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);p.setColor(Color.WHITE);p.setPathEffect(new DashPathEffect(new float[]{7,6},0));Path arc=new Path();arc.moveTo(112,110);arc.quadTo(160,48,206,96);c.drawPath(arc,p);p.setPathEffect(null);p.setStyle(Paint.Style.FILL);
            box(52,226,216,56,28,Color.WHITE);circle(82,254,20,ACCENT);text("0",82,257,17,Color.WHITE,true,0);text("+",82,269,11,0xffdcd6ff,true,0);text("+81",112,261,20,ACCENT,true,-1);text("90 1234 5678",152,261,16,INK,true,-1);
        }
        private void contact(){
            box(58,20,204,258,30,Color.WHITE);p.setShader(new LinearGradient(58,20,262,120,0xff5a7cf0,0xffa45cf0,Shader.TileMode.CLAMP));Path top=new Path();top.addRoundRect(new RectF(58,20,262,112),new float[]{30,30,30,30,0,0,0,0},Path.Direction.CW);c.drawPath(top,p);p.setShader(null);
            circle(160,104,41,Color.WHITE);circle(160,104,36,0xffffd9c2);c.save();Path in=new Path();in.addCircle(160,104,36,Path.Direction.CW);c.clipPath(in);circle(160,146,27,0xff634af1);circle(160,102,17,0xffffb68f);p.setColor(0xff3b2b4f);c.drawArc(new RectF(141,79,179,117),180,180,true,p);c.restore();circle(190,130,13,GREEN);line(184,130,196,130,3,Color.WHITE);line(190,124,190,136,3,Color.WHITE);
            text("李小美",160,168,18,INK,true,0);box(76,182,168,36,18,PALE);note(96,201,ACCENT);text("来电铃声",110,205,12,INK,false,-1);text("八音盒",232,205,12,ACCENT,true,1);box(76,226,168,36,18,PALE);wave(90,244,0xffd9578f);text("等待音",110,249,12,INK,false,-1);text("吉他拨弦",232,249,12,0xffd9578f,true,1);
        }
        private void messages(){
            box(40,26,168,52,24,Color.WHITE);text("晚上七点老地方见？",58,57,14,INK,false,-1);box(126,90,154,46,23,0xff2fd07f);text("好的，不见不散",146,118,14,Color.WHITE,true,-1);
            box(40,156,240,116,28,Color.WHITE);circle(72,190,18,0xffffe3e5);circle(72,190,8,RED);text("通话录音",100,187,15,INK,true,-1);text("2026-12-27 10:06:32",100,205,11,GRAY,false,-1);text("03:25",262,195,13,INK,true,1);
            float[] h={6,14,9,20,28,16,10,24,34,22,12,8,18,30,24,14,8,20,26,12,18,9,14,6};for(int i=0;i<h.length;i++)box(58+i*8.7f,240-h[i]/2,4.4f,h[i],2.2f,i<14?ACCENT:0xffd5d2f7);
        }
        private void shield(){
            Path s=new Path();s.moveTo(160,24);s.cubicTo(188,46,216,52,244,52);s.cubicTo(246,130,222,184,160,214);s.cubicTo(98,184,74,130,76,52);s.cubicTo(104,52,132,46,160,24);p.setColor(Color.WHITE);c.drawPath(s,p);c.save();c.translate(160,120);c.scale(.87f,.87f);c.translate(-160,-120);p.setShader(new LinearGradient(90,30,230,210,0xff6f7cf7,0xffa64fd8,Shader.TileMode.CLAMP));c.drawPath(s,p);p.setShader(null);c.restore();
            handset(160,112,30,Color.WHITE,45);circle(204,166,25,Color.WHITE);circle(204,166,20,RED);line(196,158,212,174,4.5f,Color.WHITE);line(212,158,196,174,4.5f,Color.WHITE);
            chip(24,234,82,"400*");chip(114,234,92,"贷款");chip(214,234,82,"170*");
        }
        private void night(){
            phone(92,14,136,262);p.setShader(new LinearGradient(100,24,220,266,0xff20265c,0xff5a3fb0,Shader.TileMode.CLAMP));c.drawRoundRect(new RectF(99,21,221,269),17,17,p);p.setShader(null);circle(196,52,13,0xffffe08a);circle(190,48,11,0xff272b63);for(float[] q:new float[][]{{116,42},{134,58},{160,40},{176,74},{120,80}})circle(q[0],q[1],1.6f,Color.WHITE);
            text("22:48",160,112,28,Color.WHITE,true,0);box(107,130,106,56,16,0xf2ffffff);circle(127,158,12,0xff8a63e8);text("李",127,162.5f,12,Color.WHITE,true,0);text("李小美",145,154,11,INK,true,-1);text("来电…",145,169,9.5f,GRAY,false,-1);circle(132,226,17,RED);handset(132,226,8,Color.WHITE,45);circle(188,226,17,GREEN);handset(188,226,8,Color.WHITE,0);
            for(int i=0;i<3;i++){p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(4);p.setStrokeCap(Paint.Cap.ROUND);p.setColor(Color.argb(220-i*60,255,255,255));float r=16+i*13;c.drawArc(new RectF(236-r,146-r,236+r,146+r),-45,90,false,p);c.drawArc(new RectF(84-r,146-r,84+r,146+r),135,90,false,p);p.setStyle(Paint.Style.FILL);}
        }
        private void phone(float x,float y,float w,float h){box(x-2,y+6,w+4,h,26,0x26000000);box(x,y,w,h,24,0xff1d2147);box(x+7,y+7,w-14,h-14,18,0xfff7f7ff);}
        private void chip(float x,float y,float w,String s){box(x,y,w,36,18,Color.WHITE);text(s,x+w/2-9,y+23,14,INK,true,0);line(x+w-22,y+14,x+w-14,y+22,2.4f,RED);line(x+w-14,y+14,x+w-22,y+22,2.4f,RED);}
        private void pin(float x,float y,int color){Path t=new Path();t.moveTo(x-11,y-22);t.lineTo(x,y);t.lineTo(x+11,y-22);t.close();p.setColor(color);c.drawPath(t,p);circle(x,y-25,13,color);circle(x,y-25,5,Color.WHITE);}
        private void bubble(float x,float y,float w,float h,int color){box(x,y,w,h,6,color);Path t=new Path();t.moveTo(x+5,y+h-3);t.lineTo(x+5,y+h+5);t.lineTo(x+13,y+h-1);t.close();p.setColor(color);c.drawPath(t,p);for(int i=0;i<3;i++)circle(x+w/2-6+i*6,y+h/2,1.6f,Color.WHITE);}
        private void mic(float x,float y,int color){box(x-4,y-11,8,15,4,color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);p.setColor(color);c.drawArc(new RectF(x-8,y-7,x+8,y+8),0,180,false,p);c.drawLine(x,y+8,x,y+12,p);p.setStyle(Paint.Style.FILL);}
        private void person(float x,float y,float r,int color){circle(x,y-r*.45f,r*.5f,color);p.setColor(color);c.drawArc(new RectF(x-r,y+r*.2f,x+r,y+r*2),180,180,true,p);}
        private void note(float x,float y,int color){circle(x-3,y+4,3.6f,color);line(x,y+4,x,y-7,2,color);line(x,y-7,x+5,y-4,2.4f,color);}
        private void wave(float x,float y,int color){float[] h={6,12,8,14};for(int i=0;i<4;i++)box(x+i*4,y-h[i]/2,2.4f,h[i],1.2f,color);}
        /** Classic receiver, size r, turned clockwise by angle. */
        private void handset(float x,float y,float r,int color,float angle){
            c.save();c.translate(x,y);c.rotate(angle-45);p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.BUTT);p.setStrokeWidth(r*.48f);c.drawArc(new RectF(-r*.95f,-r*.42f,r*.95f,r*1.48f),190,160,false,p);p.setStyle(Paint.Style.FILL);
            c.drawRoundRect(new RectF(-r*1.22f,-r*.02f,-r*.5f,r*.66f),r*.2f,r*.2f,p);c.drawRoundRect(new RectF(r*.5f,-r*.02f,r*1.22f,r*.66f),r*.2f,r*.2f,p);c.restore();
        }
        private void circle(float x,float y,float r,int color){p.setColor(color);c.drawCircle(x,y,r,p);}
        private void box(float x,float y,float w,float h,float r,int color){p.setColor(color);c.drawRoundRect(new RectF(x,y,x+w,y+h),r,r,p);}
        private void line(float x,float y,float x2,float y2,float w,int color){p.setColor(color);p.setStrokeWidth(w);p.setStrokeCap(Paint.Cap.ROUND);c.drawLine(x,y,x2,y2,p);}
        /** align: -1 starts at x, 0 centred, 1 ends at x. */
        private void text(String s,float x,float y,float size,int color,boolean bold,int align){p.setColor(color);p.setTextSize(size);p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextAlign(align<0?Paint.Align.LEFT:align>0?Paint.Align.RIGHT:Paint.Align.CENTER);c.drawText(s,x,y,p);}
    }
}
