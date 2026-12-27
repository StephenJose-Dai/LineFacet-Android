package club.daishenghui.linefacet;
import android.app.Dialog;import android.graphics.Color;import android.graphics.drawable.ColorDrawable;import android.view.*;import android.widget.*;

/** Rounded dialog made of cards, with capsule buttons below. The content scrolls, title and buttons stay. */
final class Sheet extends Dialog {
    static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,SOFT=0xffe9eafb;
    private final MainActivity a;final LinearLayout content;private final LinearLayout buttons,panel;final ScrollView scroll;
    Sheet(MainActivity activity,String title){
        super(activity);a=activity;requestWindowFeature(Window.FEATURE_NO_TITLE);panel=a.column();panel.setBackground(a.bg(0xffeef0fc,30));panel.setPadding(a.dp(14),a.dp(12),a.dp(14),a.dp(14));panel.setClipToOutline(true);
        LinearLayout head=a.row();TextView t=a.txt(title,20,INK,true);t.setPadding(a.dp(8),0,0,0);t.setSingleLine();t.setEllipsize(android.text.TextUtils.TruncateAt.END);head.addView(t,new LinearLayout.LayoutParams(0,-2,1));TextView close=a.action("✕",SECOND,0xffe0e3f5,this::cancel);close.setMinHeight(a.dp(40));close.setContentDescription("关闭");a.add(head,close,40,40);a.add(panel,head,-1,48);a.gap(panel,6);
        content=a.column();scroll=new ScrollView(a);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);scroll.addView(content,new FrameLayout.LayoutParams(-1,-2));panel.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        buttons=a.row();buttons.setVisibility(View.GONE);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=a.dp(12);panel.addView(buttons,p);
    }
    /** Left to right; the last one is the main action. */
    Sheet button(String text,boolean main,Runnable run){
        if(buttons.getChildCount()>0)a.gap(buttons,10);buttons.setVisibility(View.VISIBLE);TextView b=a.action(text,main?Color.WHITE:ACCENT,main?ACCENT:0xffdfe0fa,run);if(main)b.setBackground(a.gradient(0xff4f6df0,0xff7a4df5,24));buttons.addView(b,new LinearLayout.LayoutParams(0,a.dp(50),1));return this;
    }
    LinearLayout card(String title){LinearLayout c=a.card();c.setElevation(0);c.setBackground(a.bg(0xffffffff,22));if(title!=null){a.add(c,a.txt(title,13,SECOND,true),-1,-2);a.gap(c,8);}LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=a.dp(10);content.addView(c,p);return c;}
    void open(){
        setContentView(panel,new ViewGroup.LayoutParams(-1,-2));Window w=getWindow();if(w!=null){w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));android.util.DisplayMetrics m=a.getResources().getDisplayMetrics();w.setLayout(Math.min(m.widthPixels-a.dp(20),a.dp(460)),-2);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);}show();
    }
}
