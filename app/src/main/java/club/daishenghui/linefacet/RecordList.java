package club.daishenghui.linefacet;
import android.app.AlertDialog;import android.graphics.Color;import android.text.*;import android.view.*;import android.widget.*;import org.json.JSONObject;import java.util.*;

/** Searchable list of calls, messages or contacts. Long-press or "管理" selects several entries for deletion. */
final class RecordList extends LinearLayout {
    static final int CALLS=0,MESSAGES=1,CONTACTS=2;
    interface Host {void open(JSONObject entry);}
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,RED=0xffdc465d,SOFT=0xffe9eafb;
    /** Search text and filter survive a rebuild of the page, e.g. after rotation. */
    private static final String[] query={"","",""};private static boolean onlyRecorded;
    private final MainActivity a;private final int kind;private final Host host;private final LinearLayout normalBar,selectBar;private final TextView count,empty,delete,selectAll;private final ListView list;
    private final Rows rows=new Rows();private List<JSONObject> all=new ArrayList<>(),shown=new ArrayList<>();private final Map<String,String> names=new HashMap<>();private final Map<String,Avatars.Face> faces=new HashMap<>();private final Set<String> selected=new HashSet<>();private final Map<String,Chats.Chat> chats=new HashMap<>();private final Map<String,JSONObject> found=new HashMap<>();private boolean selecting,loaded;private int loading;
    RecordList(MainActivity activity,int kind,Host host){
        super(activity);a=activity;this.kind=kind;this.host=host;setOrientation(VERTICAL);setBackground(a.bg(0xfffafaff,23));setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(6));
        normalBar=a.row();EditText search=new EditText(a);search.setSingleLine();search.setTextSize(15);search.setTextColor(INK);search.setHint(kind==CALLS?"搜索姓名、号码或日期":kind==MESSAGES?"搜索姓名、号码或内容":"搜索姓名、号码、公司或邮箱");search.setText(query[kind]);search.setInputType(InputType.TYPE_CLASS_TEXT);search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);search.setBackground(a.bg(0xfff0f1fc,18));search.setPadding(a.dp(14),0,a.dp(14),0);
        normalBar.addView(search,new LayoutParams(0,a.dp(42),1));
        if(kind==CALLS){TextView f=link("",()->{});Runnable sync=()->{f.setText(onlyRecorded?"有录音 ✓":"有录音");f.setTextColor(onlyRecorded?ACCENT:SECOND);};f.setOnClickListener(v->{onlyRecorded=!onlyRecorded;sync.run();filter();});sync.run();normalBar.addView(f);}
        normalBar.addView(link("管理",()->select(null)));addView(normalBar,new LayoutParams(-1,a.dp(46)));
        selectBar=a.row();selectBar.addView(link("取消",this::stopSelecting));count=a.txt("",15,INK,true);count.setGravity(Gravity.CENTER);selectBar.addView(count,new LayoutParams(0,-2,1));selectAll=link("",this::toggleAll);selectBar.addView(selectAll);delete=link("删除",this::confirmDelete);selectBar.addView(delete);selectBar.setVisibility(GONE);addView(selectBar,new LayoutParams(-1,a.dp(46)));
        FrameLayout box=new FrameLayout(a);list=new ListView(a);list.setAdapter(rows);list.setDivider(null);list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));list.setClipToPadding(false);box.addView(list,new FrameLayout.LayoutParams(-1,-1));empty=a.txt("",14,SECOND,false);empty.setGravity(Gravity.CENTER);box.addView(empty,new FrameLayout.LayoutParams(-1,a.dp(90)));addView(box,new LayoutParams(-1,0,1));
        list.setOnItemClickListener((p,v,i,id)->{JSONObject o=shown.get(i);if(selecting)toggle(o.optString("id"));else host.open(o);});list.setOnItemLongClickListener((p,v,i,id)->{if(selecting)toggle(shown.get(i).optString("id"));else select(shown.get(i).optString("id"));return true;});
        search.addTextChangedListener(new TextWatcher(){@Override public void beforeTextChanged(CharSequence s,int x,int y,int z){}@Override public void onTextChanged(CharSequence s,int x,int y,int z){}@Override public void afterTextChanged(Editable s){query[kind]=s.toString();filter();}});
        filter();
    }
    private TextView link(String s,Runnable run){TextView t=a.txt(s,14,ACCENT,true);t.setGravity(Gravity.CENTER);t.setPadding(a.dp(10),0,a.dp(10),0);t.setMinHeight(a.dp(44));t.setClickable(true);t.setFocusable(true);t.setOnClickListener(v->run.run());return t;}
    void reload(){
        if(kind==CONTACTS){received(Contacts.all(a));return;}final int id=++loading;Records.load(a,kind==CALLS?"call":"message",r->{if(id==loading)received(r);});
    }
    /** For messages, all holds the newest one of each conversation. */
    private void received(List<JSONObject> r){
        if(kind==MESSAGES){chats.clear();List<JSONObject> heads=new ArrayList<>();for(Chats.Chat c:Chats.group(r,Chats.read(a))){chats.put(c.last().optString("id"),c);heads.add(c.last());}r=heads;}
        loaded=true;all=r;names.clear();faces.clear();Set<String> ids=new HashSet<>();for(JSONObject o:r)ids.add(o.optString("id"));selected.retainAll(ids);filter();}
    private String name(String peer){String n=names.get(peer);if(n==null){n=Contacts.label(a,peer);names.put(peer,n);}return n;}
    private Avatars.Face face(String peer){Avatars.Face f=faces.get(peer);if(f==null){f=Avatars.of(a,peer);faces.put(peer,f);}return f;}
    private void filter(){
        List<JSONObject> out=new ArrayList<>();String q=query[kind];
        for(JSONObject o:all){
            boolean ok;if(kind==CONTACTS)ok=Records.contains(q,o.optString("name"),android.text.TextUtils.join(" ",Contacts.numbers(o)),Contacts.details(o));else{String p=Records.peer(o,kind==MESSAGES);ok=Records.contains(q,p,name(p),Records.time(o));if(kind==MESSAGES){found.remove(o.optString("id"));if(!ok)for(JSONObject m:chats.get(o.optString("id")).messages)if(Records.contains(q,m.optString("text"))){ok=true;found.put(o.optString("id"),m);break;}}}
            if(ok&&kind==CALLS&&onlyRecorded&&Recordings.find(o,Recordings.ALL)==null)ok=false;if(ok)out.add(o);
        }
        shown=out;empty.setText(!loaded?"正在读取…":all.isEmpty()?kind==CONTACTS?"还没有联系人":"暂无记录":"没有符合条件的内容");empty.setVisibility(out.isEmpty()?VISIBLE:GONE);bar();rows.notifyDataSetChanged();
    }
    boolean back(){if(!selecting)return false;stopSelecting();return true;}
    private void select(String first){if(shown.isEmpty())return;selecting=true;selected.clear();if(first!=null)selected.add(first);bar();rows.notifyDataSetChanged();}
    private void stopSelecting(){selecting=false;selected.clear();bar();rows.notifyDataSetChanged();}
    private void toggle(String id){if(!selected.remove(id))selected.add(id);bar();rows.notifyDataSetChanged();}
    private boolean allSelected(){for(JSONObject o:shown)if(!selected.contains(o.optString("id")))return false;return !shown.isEmpty();}
    private void toggleAll(){boolean clear=allSelected();for(JSONObject o:shown)if(clear)selected.remove(o.optString("id"));else selected.add(o.optString("id"));bar();rows.notifyDataSetChanged();}
    private void bar(){normalBar.setVisibility(selecting?GONE:VISIBLE);selectBar.setVisibility(selecting?VISIBLE:GONE);count.setText("已选 "+selected.size()+" 项");selectAll.setText(allSelected()?"取消全选":"全选");boolean any=!selected.isEmpty();delete.setEnabled(any);delete.setTextColor(any?RED:0xffb9bccf);}
    private void confirmDelete(){List<String> ids=new ArrayList<>(selected);if(kind==MESSAGES){ids.clear();for(String id:selected)for(JSONObject m:chats.get(id).messages)ids.add(m.optString("id"));}delete(a,kind,ids,this::stopSelecting,this::reload);}
    /** Asks first. For calls the recording can be removed on its own. */
    static void delete(MainActivity a,int kind,List<String> ids,Runnable confirmed,Runnable done){
        Records.Result<Integer> finished=n->{if(a.isDestroyed())return;Toast.makeText(a,"已删除 "+n+" 项",Toast.LENGTH_SHORT).show();done.run();};
        AlertDialog.Builder b=new AlertDialog.Builder(a).setNegativeButton("取消",null);String only="只删除这台手机上的内容，服务端不受影响。删除后无法恢复。";
        if(kind==CALLS)b.setTitle("删除 "+ids.size()+" 条通话记录？").setMessage(only+"\n\n“只删录音”会保留通话记录。").setNeutralButton("只删录音",(d,w)->{confirmed.run();Records.delete(a,ids,true,finished);}).setPositiveButton("全部删除",(d,w)->{confirmed.run();Records.delete(a,ids,false,finished);});
        else b.setTitle("删除 "+ids.size()+(kind==MESSAGES?" 条短信？":" 个联系人？")).setMessage(only).setPositiveButton("删除",(d,w)->{confirmed.run();if(kind==MESSAGES)Records.delete(a,ids,false,finished);else finished.done(Contacts.delete(a,ids));});
        b.show();
    }
    private final class Rows extends BaseAdapter {
        @Override public int getCount(){return shown.size();}
        @Override public Object getItem(int i){return shown.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public View getView(int i,View old,ViewGroup parent){
            Row r=old==null?new Row():(Row)old.getTag();JSONObject o=shown.get(i);boolean on=selected.contains(o.optString("id"));r.check.setVisibility(selecting?VISIBLE:GONE);r.check.setText(on?"●":"○");r.check.setTextColor(on?ACCENT:SECOND);r.body.setBackground(a.bg(on?0xffe4e0ff:0xfff0f1fc,15));
            if(kind==CONTACTS){r.avatar.show(Avatars.of(a,o));r.title.setText(o.optString("name"));String work=Contacts.work(o);r.text.setText(work);r.text.setTextSize(13);r.text.setTextColor(SECOND);r.text.setVisibility(work.isEmpty()?GONE:VISIBLE);String all=TextUtils.join("  ·  ",Contacts.numbers(o));r.detail.setText(all);r.view.setContentDescription(o.optString("name")+"，"+(work.isEmpty()?"":work+"，")+all+(on?"，已选中":""));return r.view;}
            boolean message=kind==MESSAGES;String peer=Records.peer(o,message),n=name(peer),number=CallScreen.shortNumber(peer),who=n.isEmpty()?number:n;boolean in=Records.incoming(o);r.avatar.show(face(peer));
            if(Numbers.hidden(peer))who="未知号码";
            if(message){
                Chats.Chat c=chats.get(o.optString("id"));JSONObject show=found.containsKey(o.optString("id"))?found.get(o.optString("id")):o;boolean failed=!in&&!Chats.sent(o)&&!Chats.sending(o);r.title.setText(who);r.title.setTextSize(17);r.text.setText((failed?"[未送达] ":"")+show.optString("text"));r.text.setTextSize(14);r.text.setTextColor(failed?RED:SECOND);r.text.setMaxLines(2);r.text.setEllipsize(TextUtils.TruncateAt.END);r.text.setVisibility(VISIBLE);
                r.detail.setVisibility(GONE);r.time.setText(Chats.when(o,false));r.time.setVisibility(VISIBLE);r.badge.setText(c.unread>99?"99+":""+c.unread);r.badge.setVisibility(c.unread>0?VISIBLE:GONE);r.view.setContentDescription(who+"，"+(c.unread>0?c.unread+" 条未读，":"")+r.text.getText()+"，"+r.time.getText()+(on?"，已选中":""));return r.view;
            }
            // The number has its own line, so a long name cannot push it out.
            r.title.setText((in?"↙ ":"↗ ")+who);r.text.setText(number);r.text.setVisibility(n.isEmpty()?GONE:VISIBLE);r.text.setTextSize(14);r.text.setTextColor(SECOND);
            String state=o.optString("state").replace("（非送达证明）","");int t=o.optInt("duration");r.detail.setText(Records.time(o)+" · "+state+(t>0?" · "+t/60+" 分 "+t%60+" 秒":"")+(Recordings.find(o,Recordings.ALL)!=null?" · 有录音":""));
            r.view.setContentDescription((in?"呼入，":"呼出，")+r.title.getText().subSequence(2,r.title.length())+"，"+r.detail.getText()+(on?"，已选中":""));return r.view;
        }
    }
    private final class Row {
        final LinearLayout view,body;final Avatars.Badge avatar;final TextView check,title,text,detail,time,badge;
        Row(){
            view=a.row();view.setPadding(0,a.dp(3),0,a.dp(3));check=a.txt("",20,SECOND,true);check.setGravity(Gravity.CENTER);view.addView(check,new LayoutParams(a.dp(34),-2));body=a.row();body.setPadding(a.dp(12),a.dp(10),a.dp(12),a.dp(10));avatar=new Avatars.Badge(a);LayoutParams p=new LayoutParams(a.dp(46),a.dp(46));p.rightMargin=a.dp(12);if(kind==MESSAGES)p.gravity=Gravity.TOP;body.addView(avatar,p);LinearLayout words=a.column();body.addView(words,new LayoutParams(0,-2,1));title=a.txt("",16,INK,true);title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);text=a.txt("",15,INK,false);text.setPadding(0,a.dp(3),0,a.dp(3));detail=a.txt("",kind==CONTACTS?14:12,SECOND,false);time=a.txt("",12,SECOND,false);time.setVisibility(GONE);badge=a.txt("",11,Color.WHITE,true);badge.setGravity(Gravity.CENTER);badge.setBackground(a.bg(RED,9));badge.setMinWidth(a.dp(18));badge.setPadding(a.dp(5),0,a.dp(5),0);badge.setVisibility(GONE);LinearLayout top=a.row();top.addView(title,new LayoutParams(0,-2,1));LayoutParams tp=new LayoutParams(-2,-2);tp.leftMargin=a.dp(8);top.addView(time,tp);LayoutParams bp=new LayoutParams(-2,a.dp(18));bp.leftMargin=a.dp(6);top.addView(badge,bp);words.addView(top,new LayoutParams(-1,-2));words.addView(text);words.addView(detail);view.addView(body,new LayoutParams(0,-2,1));view.setLayoutParams(new AbsListView.LayoutParams(-1,-2));view.setTag(this);
        }
    }
}
