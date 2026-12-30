package club.daishenghui.linefacet;
import android.graphics.Color;import android.text.*;import android.view.*;import android.view.inputmethod.EditorInfo;import android.widget.*;import org.json.JSONObject;import java.util.*;

/** One conversation, and the page for a new message. Each fills the whole screen. */
final class SmsPages {
    private static final int INK=0xff202445,SECOND=0xff666b8c,ACCENT=0xff634af1,RED=0xffdc465d,MINE=0xffdcd8ff;
    private SmsPages(){}
    interface Send {void to(String text);}
    static String human(long n){return n>=1048576?String.format(java.util.Locale.US,"%.1f MB",n/1048576.0):n>=1024?(n/1024)+" KB":n+" B";}
    private static LinearLayout head(MainActivity a,Runnable back){LinearLayout h=a.row();h.setPadding(a.dp(6),a.dp(6),a.dp(10),a.dp(6));h.setBackground(a.gradient(0xff376de9,0xff8051f6,0));TextView b=a.action("←",Color.WHITE,Color.TRANSPARENT,back);b.setTextSize(24);b.setContentDescription("返回");a.add(h,b,48,48);return h;}

    /** Text field with counter and send button at the bottom. The draft is kept while other pages are open. */
    static final class Composer extends LinearLayout {
        // A compact, frequently used emoji set. Emoji are plain Unicode text per the server spec,
        // so they ride in the normal message body with no special content-type.
        static final String[] EMOJI={"😀","😁","😂","🤣","😊","😍","😘","😎","🤔","😅","😳","😭","😢","😡","👍","👎","👌","🙏","👏","💪","🎉","🔥","❤️","💔","✨","⭐","🌟","💯","☀️","🌙","☕","🍺","🎂","🌹","🐶","🐱"};
        final EditText text;private final TextView send,count;private final MainActivity a;private final LinearLayout panel,stickers;private final java.util.function.Consumer<String> onSticker;
        Composer(MainActivity a,String draft,Send run){this(a,draft,run,false,null,null);}
        Composer(MainActivity a,String draft,Send run,boolean rich,Runnable onAttach,java.util.function.Consumer<String> onSticker){
            super(a);this.a=a;this.onSticker=onSticker;setOrientation(VERTICAL);setBackground(a.bg(0xfffafaff,0));setPadding(a.dp(10),a.dp(6),a.dp(10),a.dp(8));count=a.txt("",12,SECOND,false);count.setGravity(Gravity.END);count.setPadding(0,0,a.dp(58),a.dp(4));a.add(this,count,-1,-2);
            // Emoji + sticker strips — hidden until their button is tapped. Only built for rich (extension-to-extension) chats.
            stickers=rich&&onSticker!=null?a.column():null;if(stickers!=null){stickers.setVisibility(GONE);a.add(this,stickers,-1,-2);}
            panel=rich?emojiPanel(a):null;if(panel!=null){panel.setVisibility(GONE);a.add(this,panel,-1,-2);}
            LinearLayout line=a.row();line.setGravity(Gravity.BOTTOM);
            if(rich){TextView emo=a.action("😊",INK,0x14000000,()->{if(panel!=null)panel.setVisibility(panel.getVisibility()==GONE?VISIBLE:GONE);});emo.setTextSize(20);emo.setContentDescription("表情");a.add(line,emo,44,48);a.gap(line,6);}
            if(stickers!=null){TextView star=a.action("⭐",INK,0x14000000,()->{boolean show=stickers.getVisibility()==GONE;if(show)fillStickers();stickers.setVisibility(show?VISIBLE:GONE);});star.setTextSize(19);star.setContentDescription("收藏的表情");a.add(line,star,44,48);a.gap(line,6);}
            text=a.capsule("短信",a.draft(draft));text.setSingleLine(false);text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);text.setMaxLines(6);text.setVerticalScrollBarEnabled(true);text.setPadding(a.dp(18),a.dp(12),a.dp(18),a.dp(12));line.addView(text,new LayoutParams(0,-2,1));a.gap(line,8);
            if(rich&&onAttach!=null){TextView clip=a.action("📎",INK,0x14000000,onAttach);clip.setTextSize(19);clip.setContentDescription("发送图片、录音、视频等文件");a.add(line,clip,44,48);a.gap(line,8);}
            send=a.action("↑",Color.WHITE,ACCENT,()->{String s=text.getText().toString();if(s.trim().isEmpty())return;if(s.length()>Chats.LIMIT){a.toast("最多 "+Chats.LIMIT+" 字，已超出 "+(s.length()-Chats.LIMIT)+" 字");return;}run.to(s);});send.setTextSize(22);send.setBackground(a.oval(ACCENT));send.setContentDescription("发送");a.add(line,send,48,48);a.add(this,line,-1,-2);
            text.addTextChangedListener(new Watch(()->{a.draft(draft,text.getText().toString());sync();}));sync();
        }
        private LinearLayout emojiPanel(MainActivity a){
            HorizontalScrollView sv=new HorizontalScrollView(a);sv.setHorizontalScrollBarEnabled(false);LinearLayout row=a.row();row.setPadding(a.dp(2),a.dp(4),a.dp(2),a.dp(4));
            for(String e:EMOJI){TextView t=a.action(e,INK,0,()->insert(e));t.setTextSize(22);LayoutParams lp=new LayoutParams(a.dp(42),a.dp(42));lp.rightMargin=a.dp(2);row.addView(t,lp);}
            sv.addView(row,new FrameLayout.LayoutParams(-2,-2));LinearLayout wrap=a.column();a.add(wrap,sv,-1,a.dp(52));return wrap;
        }
        private void insert(String e){int st=Math.max(0,text.getSelectionStart()),en=Math.max(st,text.getSelectionEnd());text.getText().replace(st,en,e);text.setSelection(st+e.length());}
        private void fillStickers(){
            stickers.removeAllViews();org.json.JSONArray favs=a.stickerList();
            if(favs.length()==0){a.add(stickers,a.txt("长按收到的图片即可收藏为表情",12,SECOND,false),-1,-2);return;}
            HorizontalScrollView sv=new HorizontalScrollView(a);sv.setHorizontalScrollBarEnabled(false);LinearLayout row=a.row();row.setPadding(a.dp(2),a.dp(4),a.dp(2),a.dp(4));
            for(int i=0;i<favs.length();i++){org.json.JSONObject o=favs.optJSONObject(i);if(o==null)continue;final String id=o.optString("id");if(!id.matches("[0-9a-f]{32}"))continue;
                android.widget.ImageView iv=new android.widget.ImageView(a);iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);iv.setBackground(a.bg(0xffeeeeee,12));
                try{android.graphics.BitmapFactory.Options op=new android.graphics.BitmapFactory.Options();op.inSampleSize=4;android.graphics.Bitmap bm=android.graphics.BitmapFactory.decodeFile(a.stickerBytes(id).getAbsolutePath(),op);if(bm!=null)iv.setImageBitmap(bm);}catch(Throwable ignore){}
                iv.setOnClickListener(v->{if(onSticker!=null)onSticker.accept(id);stickers.setVisibility(GONE);});
                iv.setOnLongClickListener(v->{new android.app.AlertDialog.Builder(a).setMessage("移除这个收藏的表情？").setNegativeButton("取消",null).setPositiveButton("移除",(d,w)->{Stickers.remove(a,id);fillStickers();}).show();return true;});
                LayoutParams lp=new LayoutParams(a.dp(58),a.dp(58));lp.rightMargin=a.dp(6);row.addView(iv,lp);}
            sv.addView(row,new FrameLayout.LayoutParams(-2,-2));a.add(stickers,sv,-1,a.dp(66));
        }
        void sync(){
            String s=text.getText().toString();int n=s.length(),parts=Chats.parts(s);boolean busy=a.sendingSms();String progress=a.smsProgress();
            count.setText(busy?progress:n>Chats.LIMIT?n+" / "+Chats.LIMIT+" 字":n>60?n+" 字 · 按 "+parts+" 条计费":"");count.setTextColor(n>Chats.LIMIT?RED:SECOND);count.setVisibility(count.length()==0?GONE:VISIBLE);boolean on=!busy&&!s.trim().isEmpty();send.setEnabled(on);send.setAlpha(on?1:.4f);
        }
    }
    private static final class Watch implements TextWatcher {
        final Runnable run;Watch(Runnable run){this.run=run;}
        @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){}@Override public void onTextChanged(CharSequence s,int a,int b,int c){}@Override public void afterTextChanged(Editable s){run.run();}
    }

    static final class Conversation extends LinearLayout {
        final Composer composer;private final MainActivity a;private final String peer,key;private final Bubbles bubbles=new Bubbles();private final TextView empty;private List<JSONObject> shown=new ArrayList<>();private int loading;
        Conversation(MainActivity a,String peer){
            super(a);this.a=a;this.peer=peer;key=Chats.key(peer);setOrientation(VERTICAL);boolean system=Numbers.system(peer),hidden=Numbers.hidden(peer),noReply=hidden||system;String number=CallScreen.shortNumber(peer),name=Contacts.label(a,peer);
            LinearLayout h=head(a,a::onBackPressed);Avatars.Badge face=new Avatars.Badge(a);face.show(Avatars.of(a,peer));a.add(h,face,40,40);a.gap(h,10);LinearLayout words=a.column();TextView title=a.txt(system?"未接来电":hidden?"未知号码":name.isEmpty()?number:name,18,Color.WHITE,true),sub=a.txt(name.isEmpty()||hidden||system?"":number,13,0xffe4e2ff,false);for(TextView t:new TextView[]{title,sub}){t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);a.add(words,t,-1,-2);}sub.setVisibility(sub.length()==0?GONE:VISIBLE);h.addView(words,new LayoutParams(0,-2,1));
            if(!noReply){TextView call=a.action("☎",Color.WHITE,0x30ffffff,()->a.callTo(peer));call.setTextSize(19);call.setContentDescription("拨打");a.add(h,call,44,44);a.gap(h,8);}TextView more=a.action("⋮",Color.WHITE,0x30ffffff,()->a.chatMenu(peer,shown));more.setTextSize(20);more.setContentDescription("更多");a.add(h,more,44,44);a.add(this,h,-1,60);
            FrameLayout box=new FrameLayout(a);ListView list=new ListView(a);list.setAdapter(bubbles);list.setDivider(null);list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));list.setStackFromBottom(true);list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);list.setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(8));list.setClipToPadding(false);list.setOnItemClickListener((p,v,i,id)->a.messageOptions(shown.get(i)));box.addView(list,new FrameLayout.LayoutParams(-1,-1));
            empty=a.txt("",14,SECOND,false);empty.setGravity(Gravity.CENTER);box.addView(empty,new FrameLayout.LayoutParams(-1,a.dp(120)));addView(box,new LayoutParams(-1,0,1));boolean rich=!noReply&&a.fileSmsEnabled(peer);composer=noReply?null:new Composer(a,key,s->a.sendSms(Collections.singletonList(peer),s),rich,rich?()->a.sendFile(peer):null,rich?id->a.sendSticker(peer,id):null);if(composer!=null)a.add(this,composer,-1,-2);
        }
        void reload(){final int id=++loading;Records.load(a,"message",r->{if(id==loading)received(r);});}
        void received(List<JSONObject> r){
            List<JSONObject> out=new ArrayList<>();for(Chats.Chat c:Chats.group(r,Chats.read(a)))if(c.key.equals(key)){out.addAll(c.messages);if(a.reading())Chats.markRead(a,c);}
            Collections.reverse(out);shown=out;empty.setText(out.isEmpty()?"还没有短信":"");bubbles.notifyDataSetChanged();
        }
        private final class Bubbles extends BaseAdapter {
            @Override public int getCount(){return shown.size();}
            @Override public Object getItem(int i){return shown.get(i);}
            @Override public long getItemId(int i){return i;}
            @Override public View getView(int i,View old,ViewGroup parent){
                Bubble b=old==null?new Bubble():(Bubble)old.getTag();JSONObject o=shown.get(i);boolean in=Records.incoming(o),failed=!in&&!Chats.sent(o)&&!Chats.sending(o);
                // One time for messages that belong together, as in the phone's own app.
                String t=o.optString("time"),before=i==0?"":shown.get(i-1).optString("time");boolean apart=before.length()<16||t.length()<16||!before.substring(0,15).equals(t.substring(0,15));b.time.setVisibility(apart?VISIBLE:GONE);b.time.setText(Chats.when(o,true));
                b.text.setText(o.optString("text"));b.text.setBackground(a.bg(in?0xffffffff:MINE,20));b.line.setGravity(in?Gravity.START:Gravity.END);b.state.setGravity(in?Gravity.START:Gravity.END);
                b.state.setText(in?"":failed?"未送达，点此重发":Chats.sending(o)?"正在发送…":i==shown.size()-1?"已发送":"");b.state.setTextColor(failed?RED:SECOND);b.state.setVisibility(b.state.length()==0?GONE:VISIBLE);b.view.setContentDescription((in?"对方：":"我：")+b.text.getText()+"，"+Chats.when(o,true)+"，"+b.state.getText());
                // Missed-call notices carry voicemail ids (X-LineFacet-Missed); file messages carry a "file" object.
                b.vms.removeAllViews();org.json.JSONArray ids=o.optJSONArray("voicemails");JSONObject file=o.optJSONObject("file");boolean any=false;
                if(ids!=null&&ids.length()>0){any=true;for(int k=0;k<ids.length();k++){final String id=ids.optString(k);if(!id.matches("[0-9a-f]{32}"))continue;TextView link=a.action(ids.length()>1?"▶ 收听留言 "+(k+1):"▶ 收听留言",0xff634af1,0xffe9e6ff,()->a.openVoicemail(id));link.setTextSize(14);LayoutParams lp=new LayoutParams(-2,a.dp(40));lp.topMargin=a.dp(4);lp.gravity=Gravity.START;b.vms.addView(link,lp);}}
                if(file!=null){final String fid=file.optString("id"),nm=file.optString("name"),kind=file.optString("kind");if(fid.matches("[0-9a-f]{32}")){any=true;String icon=kind.equals("image")?"🖼":kind.equals("audio")?"🎵":kind.equals("video")?"🎬":"📎";long sz=file.optLong("size");
                    // Images show an inline thumbnail (tap to download the original); fetched lazily and cached.
                    if(kind.equals("image")){android.graphics.Bitmap thumb=a.filePreview(fid);if(thumb!=null){android.widget.ImageView iv=new android.widget.ImageView(a);iv.setImageBitmap(thumb);iv.setAdjustViewBounds(true);iv.setMaxWidth(a.dp(200));iv.setMaxHeight(a.dp(200));iv.setBackground(a.bg(0xffe8e8ef,12));iv.setClickable(true);iv.setOnClickListener(v->a.downloadFile(fid,nm));LayoutParams ip=new LayoutParams(-2,-2);ip.topMargin=a.dp(4);ip.gravity=in?Gravity.START:Gravity.END;b.vms.addView(iv,ip);if(in)iv.setOnLongClickListener(v->{a.favoriteImage(fid);return true;});}}
                    String label=icon+"  "+(nm.isEmpty()?(kind.isEmpty()?"文件":kind):nm)+(sz>0?"  "+human(sz):"")+"  · 点此下载";TextView link=a.action(label,0xff1b5e20,0xffe3f3e6,()->a.downloadFile(fid,nm));link.setTextSize(14);link.setGravity(in?Gravity.START:Gravity.END);link.setPadding(a.dp(12),a.dp(8),a.dp(12),a.dp(8));LayoutParams lp=new LayoutParams(-2,-2);lp.topMargin=a.dp(4);lp.gravity=in?Gravity.START:Gravity.END;b.vms.addView(link,lp);
                    if(in&&kind.equals("image")){link.setOnLongClickListener(v->{a.favoriteImage(fid);return true;});TextView hint=a.txt("长按图片可收藏为表情",11,SECOND,false);hint.setGravity(in?Gravity.START:Gravity.END);LayoutParams hp=new LayoutParams(-2,-2);hp.gravity=in?Gravity.START:Gravity.END;b.vms.addView(hint,hp);}}}
                b.vms.setVisibility(any?VISIBLE:GONE);
                return b.view;
            }
        }
        private final class Bubble {
            final LinearLayout view,line,vms;final TextView time,text,state;
            Bubble(){
                view=a.column();time=a.txt("",12,SECOND,false);time.setGravity(Gravity.CENTER);time.setPadding(0,a.dp(12),0,a.dp(6));a.add(view,time,-1,-2);line=a.row();text=a.txt("",16,INK,false);text.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));text.setLineSpacing(a.dp(3),1);text.setMaxWidth((int)(a.getResources().getDisplayMetrics().widthPixels*.76f));line.addView(text,new LayoutParams(-2,-2));line.setPadding(0,a.dp(3),0,a.dp(3));a.add(view,line,-1,-2);
                vms=a.column();a.add(view,vms,-1,-2);
                state=a.txt("",12,SECOND,false);state.setPadding(a.dp(6),0,a.dp(6),a.dp(2));a.add(view,state,-1,-2);view.setLayoutParams(new AbsListView.LayoutParams(-1,-2));view.setTag(this);
            }
        }
    }

    static final class NewMessage extends LinearLayout {
        final Composer composer;private final MainActivity a;private final List<String> to;private final Flow chips;private final EditText typed;private final LinearLayout hints;
        NewMessage(MainActivity a,List<String> to){
            super(a);this.a=a;this.to=to;setOrientation(VERTICAL);LinearLayout h=head(a,a::onBackPressed);h.addView(a.txt("新建短信",20,Color.WHITE,true),new LayoutParams(0,-2,1));a.add(this,h,-1,60);
            LinearLayout card=a.card();card.setPadding(a.dp(12),a.dp(8),a.dp(8),a.dp(8));LinearLayout line=a.row();line.setGravity(Gravity.TOP);chips=new Flow(a);TextView label=a.txt("收信人",15,SECOND,false);label.setGravity(Gravity.CENTER_VERTICAL);label.setPadding(a.dp(4),0,a.dp(4),0);
            typed=new EditText(a);typed.setSingleLine();typed.setTextSize(16);typed.setTextColor(INK);typed.setHintTextColor(0xff9a9fba);typed.setBackground(null);typed.setPadding(a.dp(6),0,a.dp(6),0);typed.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);typed.setImeOptions(EditorInfo.IME_ACTION_NEXT);typed.setText(a.draft("to"));
            chips.addView(label,new ViewGroup.LayoutParams(-2,a.dp(40)));chips.addView(typed,new ViewGroup.LayoutParams(a.dp(170),a.dp(40)));line.addView(chips,new LayoutParams(0,-2,1));TextView people=a.action("♙",ACCENT,0xffe9e6ff,()->a.pickPeople(to,this::paint));people.setTextSize(20);people.setMinHeight(a.dp(42));people.setContentDescription("从联系人中选择");a.add(line,people,42,42);a.add(card,line,-1,-2);LayoutParams p=new LayoutParams(-1,-2);p.setMargins(a.dp(10),a.dp(10),a.dp(10),0);addView(card,p);
            hints=a.column();ScrollView scroll=new ScrollView(a);scroll.addView(hints,new FrameLayout.LayoutParams(-1,-2));LayoutParams sp=new LayoutParams(-1,0,1);sp.setMargins(a.dp(10),a.dp(6),a.dp(10),0);addView(scroll,sp);
            composer=new Composer(a,"new",s->{if(!take(true))return;if(to.isEmpty()){a.toast("请填写收信人");return;}a.sendSms(new ArrayList<>(to),s);});a.add(this,composer,-1,-2);
            typed.addTextChangedListener(new Watch(()->{String s=typed.getText().toString();a.draft("to",s);if(s.matches("(?s).*[,，;；、\\n].*")||s.matches(".*[0-9]{7,}\\s"))take(false);suggest();}));typed.setOnEditorActionListener((v,id,e)->{take(true);return true;});typed.setOnFocusChangeListener((v,on)->{if(!on)take(false);});paint();
        }
        /** Turns what has been typed into recipients. False when some of it is not a number; that part stays in the field. */
        private boolean take(boolean tell){
            String s=typed.getText().toString();if(s.trim().isEmpty())return true;List<String> wrong=new ArrayList<>(),good=new ArrayList<>();for(String n:Chats.numbers(s,wrong)){if(n.matches("[A-Za-z]+"))wrong.add(n);else good.add(n);}
            List<String> all=new ArrayList<>(to);all.addAll(good);all=Contacts.distinct(all);if(all.size()>Chats.PEOPLE){a.toast("一次最多发给 "+Chats.PEOPLE+" 人");return false;}to.clear();to.addAll(all);typed.setText(TextUtils.join("，",wrong));typed.setSelection(typed.length());paint();
            if(tell&&!wrong.isEmpty())a.toast("“"+wrong.get(0)+"”不是号码，请从联系人中选择");return wrong.isEmpty();
        }
        private void paint(){
            while(chips.getChildCount()>2)chips.removeViewAt(1);for(int i=0;i<to.size();i++){String n=to.get(i),name=Contacts.nameOrNumber(a,n);TextView t=a.action(name+"  ✕",ACCENT,0xffe9e6ff,()->{to.remove(n);paint();});t.setTextSize(14);t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.MIDDLE);t.setMinHeight(a.dp(34));t.setPadding(a.dp(12),0,a.dp(12),0);t.setContentDescription("移除 "+name);chips.addView(t,i+1,new ViewGroup.LayoutParams(-2,a.dp(34)));}
            typed.setHint(to.isEmpty()?"号码或姓名":"继续添加");suggest();
        }
        private void suggest(){
            hints.removeAllViews();String s=typed.getText().toString().trim();if(s.isEmpty())return;int n=0;for(String[] hit:a.people(s)){
                if(n++>=8)break;String number=hit[1];LinearLayout r=a.personRow(hit[0],number,"＋");r.setOnClickListener(v->{if(to.size()>=Chats.PEOPLE){a.toast("一次最多发给 "+Chats.PEOPLE+" 人");return;}to.add(number);List<String> once=Contacts.distinct(to);to.clear();to.addAll(once);typed.setText("");paint();});a.add(hints,r,-1,-2);}
        }
    }
    /** Children side by side, continued on the next line. */
    static final class Flow extends ViewGroup {
        private final int gap;
        Flow(MainActivity a){super(a);gap=a.dp(6);}
        @Override protected void onMeasure(int w,int h){int width=MeasureSpec.getSize(w);for(int i=0;i<getChildCount();i++){View v=getChildAt(i);v.measure(v.getLayoutParams().width>0?MeasureSpec.makeMeasureSpec(Math.min(width,v.getLayoutParams().width),MeasureSpec.EXACTLY):MeasureSpec.makeMeasureSpec(width,MeasureSpec.AT_MOST),MeasureSpec.makeMeasureSpec(v.getLayoutParams().height,MeasureSpec.EXACTLY));}setMeasuredDimension(width,place(width,false));}
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){place(r-l,true);}
        private int place(int width,boolean really){int x=0,y=0,row=0;for(int i=0;i<getChildCount();i++){View v=getChildAt(i);int w=v.getMeasuredWidth(),h=v.getMeasuredHeight();if(x>0&&x+w>width){x=0;y+=row+gap;row=0;}if(really){int d=(getResources().getDisplayMetrics().density*40>h)?(int)(getResources().getDisplayMetrics().density*40-h)/2:0;v.layout(x,y+d,x+w,y+d+h);}row=Math.max(row,(int)(getResources().getDisplayMetrics().density*40));x+=w+gap;}return y+row;}
    }
}
