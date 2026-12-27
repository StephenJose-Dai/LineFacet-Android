package club.daishenghui.linefacet;
import android.app.*;import android.content.*;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.net.Uri;import android.view.*;import android.widget.*;
import java.util.Calendar;

/** Content of the About page. Uses the shared building blocks of MainActivity. */
final class AboutPage {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,SOFT=0xffe9eafb;private static final int MATCH=-1,WRAP=-2;
    private final MainActivity a;final TextView updateButton;final LinearLayout logs,view;private final LinearLayout logBox;
    /** Open state of the log survives a rebuild of the page. */
    private static boolean logsOpen;
    AboutPage(MainActivity activity,Runnable back,Runnable update){
        a=activity;view=a.column();
        LinearLayout head=a.row();TextView close=a.action("‹  设置",ACCENT,SOFT,back);close.setContentDescription("返回设置");a.add(head,close,92,44);a.add(view,head,MATCH,WRAP);a.gap(view,8);

        LinearLayout hero=a.column();hero.setGravity(Gravity.CENTER_HORIZONTAL);hero.setPadding(a.dp(16),a.dp(22),a.dp(16),a.dp(18));hero.setBackground(a.gradient(0xff376de9,0xff8051f6,23));hero.setElevation(a.dp(2));
        ImageView logo=new ImageView(a);logo.setImageResource(R.drawable.ic_linefacet);a.add(hero,logo,76,76);a.gap(hero,10);
        TextView name=a.txt("LineFacet",26,Color.WHITE,true);name.setGravity(Gravity.CENTER);a.add(hero,name,MATCH,WRAP);
        TextView version=a.txt("版本 "+BuildConfig.VERSION_NAME,14,0xffe4e2ff,false);version.setGravity(Gravity.CENTER);a.add(hero,version,MATCH,WRAP);a.gap(hero,14);
        updateButton=a.action(UpdateDialogs.label(),ACCENT,Color.WHITE,update);a.add(hero,updateButton,200,46);a.add(view,hero,MATCH,WRAP);a.gap(view,10);

        LinearLayout links=section("作者平台");
        link(links,R.drawable.ic_link_project,0xff634af1,"项目主页","LineFacet-Android","https://github.com/StephenJose-Dai/LineFacet-Android");
        link(links,R.drawable.ic_link_github,0xff24292f,"GitHub","StephenJose-Dai","https://github.com/StephenJose-Dai");
        link(links,R.drawable.ic_link_blog,0xff19a05b,"个人博客","daishenghui.club","https://daishenghui.club");
        link(links,R.drawable.ic_link_guide,0xffe8872c,"网址导航","dh.daishenghui.club","https://dh.daishenghui.club");

        LinearLayout terms=section("条款与隐私");LinearLayout open=a.row();open.setMinimumHeight(a.dp(48));open.addView(a.txt("使用条款与隐私说明",15,INK,false),new LinearLayout.LayoutParams(0,WRAP,1));a.add(open,a.txt("›",22,SECOND,false),WRAP,WRAP);open.setClickable(true);open.setFocusable(true);open.setOnClickListener(v->a.startActivity(new Intent(a,TermsActivity.class).putExtra("read",true)));a.add(terms,open,MATCH,WRAP);

        LinearLayout codes=section("扫码关注");LinearLayout line=a.row();line.setGravity(Gravity.TOP);code(line,R.drawable.qr_wechat,"微信公众号");a.gap(line,8);code(line,R.drawable.qr_douyin,"抖音");a.gap(line,8);code(line,R.drawable.qr_xiaohongshu,"小红书");a.add(codes,line,MATCH,WRAP);

        DeviceInfo d=new DeviceInfo(a);LinearLayout device=section("本机信息");
        fact(device,"品牌",d.brand);fact(device,"型号",d.model);fact(device,"处理器",d.cpu);fact(device,"系统",d.system);fact(device,"系统版本",d.version);fact(device,"设备编号",DeviceReport.id(a));String imei=DeviceReport.imei(a),mac=DeviceReport.mac(a);if(!imei.isEmpty())fact(device,"IMEI",imei);if(!mac.isEmpty())fact(device,"MAC",mac);if(Admin.owner(a)){a.gap(device,8);a.add(device,a.action("解除设备管理",0xffdc465d,0xffffe9ed,()->new AlertDialog.Builder(a).setTitle("解除设备管理？").setMessage("解除后才能卸载 LineFacet。解除后不能再自动读取 MAC 地址。").setNegativeButton("取消",null).setPositiveButton("解除",(x,w)->Admin.release(a)).show()),MATCH,46);}
        meter(device,"运行内存 RAM",d.ramUsed,d.ramTotal,false);meter(device,"存储空间 ROM",d.romUsed,d.romTotal,true);

        LinearLayout log=section("运行日志"),levels=a.row();levels.setBackground(a.bg(0xfff0f1fc,22));levels.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4));TextView[] level=new TextView[AppLog.LEVELS.length];Runnable mark=()->{for(int i=0;i<level.length;i++){boolean on=i==AppLog.level();level[i].setBackground(a.bg(on?ACCENT:Color.TRANSPARENT,18));level[i].setTextColor(on?Color.WHITE:SECOND);level[i].setSelected(on);}};
        for(int i=0;i<level.length;i++){int l=i;level[i]=a.action(AppLog.LEVELS[i],SECOND,Color.TRANSPARENT,()->{if(l!=AppLog.level())AppLog.level(l);mark.run();});level[i].setTextSize(13);level[i].setMinHeight(a.dp(36));levels.addView(level[i],new LinearLayout.LayoutParams(0,a.dp(36),1));}mark.run();a.add(log,levels,MATCH,WRAP);a.gap(log,8);
        LinearLayout buttons=a.row();TextView toggle=a.action("",ACCENT,SOFT,()->{});buttons.addView(toggle,new LinearLayout.LayoutParams(0,a.dp(44),1));a.gap(buttons,8);
        logs=a.column();buttons.addView(a.action("导出",ACCENT,SOFT,a::exportLogs),new LinearLayout.LayoutParams(0,a.dp(44),1));a.add(log,buttons,MATCH,WRAP);logBox=a.column();logBox.setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(8));logBox.setBackground(a.bg(0xfff0f1fc,14));logBox.addView(logs,new LinearLayout.LayoutParams(MATCH,WRAP));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MATCH,WRAP);p.topMargin=a.dp(8);log.addView(logBox,p);
        Runnable sync=()->{toggle.setText(logsOpen?"收起":"查看");logBox.setVisibility(logsOpen?View.VISIBLE:View.GONE);};toggle.setOnClickListener(v->{logsOpen=!logsOpen;sync.run();});sync.run();

        TextView legal=a.txt("本软件由戴戴的Linux强力驱动\n版权和最终解释权归戴戴的Linux所有\n"+years(Calendar.getInstance().get(Calendar.YEAR)),13,SECOND,false);legal.setGravity(Gravity.CENTER);legal.setLineSpacing(a.dp(3),1);legal.setPadding(0,a.dp(8),0,a.dp(18));a.add(view,legal,MATCH,WRAP);
    }
    /** ©2026 in the first year, then ©2026-2027, ©2026-2028 and so on. */
    static String years(int now){return "©2026"+(now>2026?"-"+now:"");}
    private LinearLayout section(String title){LinearLayout c=a.card();a.add(c,a.txt(title,18,INK,true),MATCH,WRAP);a.gap(c,8);a.add(view,c,MATCH,WRAP);a.gap(view,10);return c;}
    private void link(LinearLayout to,int icon,int color,String title,String detail,String url){
        LinearLayout r=a.row();r.setPadding(a.dp(4),a.dp(7),a.dp(4),a.dp(7));ImageView i=new ImageView(a);i.setImageResource(icon);int p=a.dp(9);i.setPadding(p,p,p,p);i.setBackground(a.bg(color,12));a.add(r,i,40,40);a.gap(r,12);
        LinearLayout t=a.column();a.add(t,a.txt(title,16,INK,true),MATCH,WRAP);a.add(t,a.txt(detail,13,SECOND,false),MATCH,WRAP);r.addView(t,new LinearLayout.LayoutParams(0,WRAP,1));a.add(r,a.txt("›",22,SECOND,false),WRAP,WRAP);
        r.setClickable(true);r.setFocusable(true);r.setContentDescription(title+"，"+detail);r.setOnClickListener(v->{try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(ActivityNotFoundException e){Toast.makeText(a,"没有可用的浏览器："+url,Toast.LENGTH_LONG).show();}});a.add(to,r,MATCH,WRAP);
    }
    private void code(LinearLayout to,int image,String title){
        LinearLayout c=a.column();c.setGravity(Gravity.CENTER_HORIZONTAL);ImageView i=picture(image);c.addView(i,new LinearLayout.LayoutParams(MATCH,WRAP));TextView t=a.txt(title,13,INK,false);t.setGravity(Gravity.CENTER);t.setPadding(0,a.dp(6),0,0);a.add(c,t,MATCH,WRAP);
        c.setContentDescription(title+"二维码");
        to.addView(c,new LinearLayout.LayoutParams(0,WRAP,1));
    }
    private ImageView picture(int image){ImageView i=new ImageView(a);i.setImageResource(image);i.setAdjustViewBounds(true);i.setScaleType(ImageView.ScaleType.FIT_CENTER);i.setBackground(a.bg(Color.WHITE,12));i.setClipToOutline(true);return i;}
    private void fact(LinearLayout to,String label,String value){LinearLayout r=a.row();r.setGravity(Gravity.TOP);r.setPadding(0,a.dp(5),0,a.dp(5));a.add(r,a.txt(label,14,SECOND,false),84,WRAP);TextView v=a.txt(value,14,INK,true);v.setTextIsSelectable(true);r.addView(v,new LinearLayout.LayoutParams(0,WRAP,1));a.add(to,r,MATCH,WRAP);}
    private void meter(LinearLayout to,String label,long used,long total,boolean storage){
        a.gap(to,8);int percent=total<=0?0:(int)(used*100/total);LinearLayout r=a.row();r.addView(a.txt(label,14,SECOND,false),new LinearLayout.LayoutParams(0,WRAP,1));a.add(r,a.txt("已用 "+DeviceInfo.size(used,storage)+" / 共 "+DeviceInfo.size(total,storage),14,INK,true),WRAP,WRAP);a.add(to,r,MATCH,WRAP);a.gap(to,5);
        LinearLayout track=a.row();track.setBackground(a.bg(0xffe4e5f5,5));View fill=new View(a);fill.setBackground(a.bg(percent>=90?0xffdc465d:ACCENT,5));track.addView(fill,new LinearLayout.LayoutParams(0,MATCH,Math.max(1,percent)));track.addView(new View(a),new LinearLayout.LayoutParams(0,MATCH,Math.max(0,100-percent)));track.setContentDescription(label+"已用 "+percent+"%");a.add(to,track,MATCH,10);
    }
}
