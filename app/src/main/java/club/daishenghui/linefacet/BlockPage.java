package club.daishenghui.linefacet;
import android.text.InputType;import android.view.*;import android.widget.*;import org.json.JSONObject;import java.util.*;

/** Settings page for unwanted calls and messages: switches, number rules, words and what has been stopped. */
final class BlockPage {
    private static final int INK=Sheet.INK,SECOND=Sheet.SECOND,ACCENT=Sheet.ACCENT,SOFT=Sheet.SOFT,RED=0xffdc465d,MATCH=-1,WRAP=-2;
    private final MainActivity a;final LinearLayout view;private final LinearLayout options,numbers,words,stopped;private static boolean messages;
    BlockPage(MainActivity activity,Runnable back){
        a=activity;view=a.column();LinearLayout head=a.row();TextView close=a.action("‹  设置",ACCENT,SOFT,back);close.setContentDescription("返回设置");a.add(head,close,92,44);TextView title=a.txt("骚扰拦截",19,INK,true);title.setPadding(a.dp(14),0,0,0);a.add(head,title,WRAP,WRAP);a.add(view,head,MATCH,WRAP);a.gap(view,8);
        LinearLayout c=section(null);options=a.column();toggle(c,"开启骚扰拦截","只对这台手机生效，和服务端的拦截同时起作用",Blocker.ON);a.add(c,options,MATCH,WRAP);
        toggle(options,"拦截电话","自动拒接，不响铃、不震动",Blocker.CALLS);toggle(options,"拦截短信","不提醒，保存在下面的拦截记录里",Blocker.SMS);toggle(options,"拦截隐藏号码","对方没有显示号码时拒接",Blocker.HIDDEN);toggle(options,"只接联系人来电","其他号码一律拒接，快递、外卖也打不进来",Blocker.STRANGERS);paint();
        LinearLayout n=section("号码黑名单");a.add(n,a.txt("可以填完整号码，也可以用 * 代表任意数字，例如 400* 拦截所有 400 开头的号码。黑名单对联系人同样有效。",12,SECOND,false),MATCH,WRAP);a.gap(n,8);numbers=a.column();a.add(n,numbers,MATCH,WRAP);a.add(n,a.action("＋ 添加号码",ACCENT,SOFT,()->edit(Blocker.NUMBERS)),MATCH,46);
        LinearLayout w=section("短信关键词");a.add(w,a.txt("短信里出现这些字词就拦截，例如“贷款”“中奖”。不影响联系人发来的短信。",12,SECOND,false),MATCH,WRAP);a.gap(w,8);words=a.column();a.add(w,words,MATCH,WRAP);a.add(w,a.action("＋ 添加关键词",ACCENT,SOFT,()->edit(Blocker.WORDS)),MATCH,46);
        LinearLayout s=section("拦截记录");LinearLayout tabs=a.row();tabs.setBackground(a.bg(SOFT,22));TextView calls=a.action("电话",ACCENT,0,()->{}),texts=a.action("短信",ACCENT,0,()->{});Runnable mark=()->{for(TextView t:new TextView[]{calls,texts}){boolean on=(t==texts)==messages;t.setBackground(a.bg(on?ACCENT:0,20));t.setTextColor(on?0xffffffff:SECOND);t.setMinHeight(a.dp(38));}};
        for(TextView t:new TextView[]{calls,texts}){t.setOnClickListener(v->{messages=t==texts;mark.run();load();});tabs.addView(t,new LinearLayout.LayoutParams(0,a.dp(38),1));}mark.run();tabs.setPadding(a.dp(3),a.dp(3),a.dp(3),a.dp(3));a.add(s,tabs,MATCH,WRAP);a.gap(s,8);stopped=a.column();a.add(s,stopped,MATCH,WRAP);
        chips(numbers,Blocker.NUMBERS);chips(words,Blocker.WORDS);load();
    }
    private LinearLayout section(String title){LinearLayout c=a.card();if(title!=null){a.add(c,a.txt(title,18,INK,true),MATCH,WRAP);a.gap(c,4);}a.add(view,c,MATCH,WRAP);a.gap(view,10);return c;}
    private void toggle(LinearLayout to,String title,String detail,String key){
        LinearLayout r=a.row(),t=a.column();r.setPadding(0,a.dp(7),0,a.dp(7));a.add(t,a.txt(title,16,INK,key.equals(Blocker.ON)),MATCH,WRAP);a.add(t,a.txt(detail,12,SECOND,false),MATCH,WRAP);r.addView(t,new LinearLayout.LayoutParams(0,WRAP,1));Switch s=new Switch(a);s.setChecked(Blocker.is(a,key));s.setContentDescription(title);s.setOnCheckedChangeListener((b,on)->{Blocker.set(a,key,on);paint();});r.addView(s);a.add(to,r,MATCH,WRAP);
    }
    private void paint(){options.setVisibility(Blocker.is(a,Blocker.ON)?View.VISIBLE:View.GONE);}
    /** Capsules that wrap to the next line; a tap removes one. */
    private void chips(LinearLayout box,String key){
        box.removeAllViews();LinearLayout line=null;int used=0,width=a.getResources().getDisplayMetrics().widthPixels-a.dp(a.sideWidth()+64);
        for(String x:Blocker.list(a,key)){
            TextView t=a.txt(x+"  ✕",14,ACCENT,true);t.setSingleLine();t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);t.setGravity(Gravity.CENTER);t.setPadding(a.dp(14),0,a.dp(14),0);t.setBackground(a.bg(SOFT,19));t.setContentDescription("移除 "+x);t.setClickable(true);t.setFocusable(true);
            t.setOnClickListener(v->{Blocker.remove(a,key,x);chips(box,key);a.toast("已移除 "+x);});int w=Math.min(width,(int)t.getPaint().measureText(t.getText().toString())+a.dp(30));
            if(line==null||used+w>width){line=a.row();a.add(box,line,MATCH,WRAP);a.gap(box,7);used=0;}LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w,a.dp(40));p.rightMargin=a.dp(7);line.addView(t,p);used+=w+a.dp(7);
        }
    }
    private void edit(String key){
        boolean number=key.equals(Blocker.NUMBERS);Sheet d=new Sheet(a,number?"添加黑名单号码":"添加短信关键词");LinearLayout c=d.card(number?"号码，可用 * 代表任意数字":"关键词");EditText e=a.capsule(number?"例如 400 开头填 400*":"例如 贷款","");if(number)e.setInputType(InputType.TYPE_CLASS_PHONE);a.add(c,e,MATCH,WRAP);
        d.button("取消",false,d::dismiss).button("添加",true,()->{String x=number?Blocker.rule(e.getText().toString()):e.getText().toString().trim();if(x==null||x.isEmpty()){a.toast(number?"请输入号码，不能只填 *":"请输入关键词");return;}a.toast(Blocker.add(a,key,x)?"已添加":"已经在列表里了");d.dismiss();chips(number?numbers:words,key);});d.open();e.requestFocus();
    }
    private void load(){
        boolean sms=messages;Records.load(a,sms?"blocked_message":"blocked_call",rows->{
            if(a.isDestroyed()||sms!=messages)return;stopped.removeAllViews();if(rows.isEmpty()){TextView t=a.txt("没有拦截过"+(sms?"短信":"电话"),14,SECOND,false);t.setGravity(Gravity.CENTER);a.add(stopped,t,MATCH,56);return;}
            for(JSONObject o:rows.subList(0,Math.min(30,rows.size())))row(o,sms);if(rows.size()>30)a.add(stopped,a.txt("只显示最近 30 条，共 "+rows.size()+" 条",12,SECOND,false),MATCH,WRAP);
            a.gap(stopped,6);a.add(stopped,a.action("清空"+(sms?"短信":"电话")+"拦截记录",RED,0xffffe6ec,()->{List<String> ids=new ArrayList<>();for(JSONObject o:rows)ids.add(o.optString("id"));Records.delete(a,ids,false,n->{if(!a.isDestroyed()){a.toast("已清空");load();}});}),MATCH,46);
        });
    }
    private void row(JSONObject o,boolean sms){
        String peer=sms?o.optString("source"):o.optString("target"),number=Numbers.user(peer),name=Contacts.label(a,peer);LinearLayout r=a.column();r.setPadding(a.dp(12),a.dp(9),a.dp(12),a.dp(9));r.setBackground(a.bg(0xfff0f1fc,16));
        a.add(r,a.txt((name.isEmpty()?"":name+"  ")+(Numbers.hidden(peer)?"隐藏号码":number),16,INK,true),MATCH,WRAP);if(sms)a.add(r,a.txt(o.optString("text"),14,INK,false),MATCH,WRAP);a.add(r,a.txt(Records.time(o)+" · "+o.optString("reason"),12,SECOND,false),MATCH,WRAP);
        r.setClickable(true);r.setFocusable(true);r.setOnClickListener(v->a.blockedOptions(o,peer,()->{chips(numbers,Blocker.NUMBERS);load();}));a.add(stopped,r,MATCH,WRAP);a.gap(stopped,6);
    }
}
