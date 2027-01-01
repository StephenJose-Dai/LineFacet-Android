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
        Composer(MainActivity a,String draft,Send run){this(a,draft,run,false,null,null,null);}
        Composer(MainActivity a,String draft,Send run,boolean rich,Runnable onAttach,java.util.function.Consumer<String> onSticker){this(a,draft,run,rich,onAttach,onSticker,null);}
        /** onVoice: a recorded voice message (WAV bytes, seconds) — only for SIP extensions, like the other rich buttons. */
        Composer(MainActivity a,String draft,Send run,boolean rich,Runnable onAttach,java.util.function.Consumer<String> onSticker,java.util.function.BiConsumer<byte[],Integer> onVoice){
            super(a);this.a=a;this.onSticker=onSticker;setOrientation(VERTICAL);setBackground(a.bg(0xfffafaff,0));setPadding(a.dp(10),a.dp(6),a.dp(10),a.dp(8));count=a.txt("",12,SECOND,false);count.setGravity(Gravity.END);count.setPadding(0,0,a.dp(58),a.dp(4));a.add(this,count,-1,-2);
            // Emoji + sticker strips — hidden until their button is tapped. Only built for rich (extension-to-extension) chats.
            stickers=rich&&onSticker!=null?a.column():null;if(stickers!=null){stickers.setVisibility(GONE);a.add(this,stickers,-1,-2);}
            panel=rich?emojiPanel(a):null;if(panel!=null){panel.setVisibility(GONE);a.add(this,panel,-1,-2);}
            LinearLayout line=a.row();line.setGravity(Gravity.BOTTOM);
            if(rich){TextView emo=a.glyph("😊",INK,0x14000000,20,()->{if(panel!=null)panel.setVisibility(panel.getVisibility()==GONE?VISIBLE:GONE);});emo.setContentDescription("表情");a.add(line,emo,44,48);a.gap(line,6);}
            if(stickers!=null){TextView star=a.glyph("⭐",INK,0x14000000,19,()->{boolean show=stickers.getVisibility()==GONE;if(show)fillStickers();stickers.setVisibility(show?VISIBLE:GONE);});star.setContentDescription("收藏的表情");a.add(line,star,44,48);a.gap(line,6);}
            text=a.capsule("短信",a.draft(draft));text.setSingleLine(false);text.setMaxLines(6);text.setVerticalScrollBarEnabled(true);text.setPadding(a.dp(18),a.dp(12),a.dp(18),a.dp(12));line.addView(text,new LayoutParams(0,-2,1));a.gap(line,8);
            enterKey();
            if(rich&&onVoice!=null){TextView mic=a.glyph("🎤",INK,0x14000000,19,()->startVoice(onVoice));mic.setContentDescription("语音消息");a.add(line,mic,44,48);a.gap(line,8);}
            if(rich&&onAttach!=null){TextView clip=a.glyph("📎",INK,0x14000000,19,onAttach);clip.setContentDescription("发送图片、录音、视频等文件");a.add(line,clip,44,48);a.gap(line,8);}
            send=a.glyph("↑",Color.WHITE,ACCENT,22,()->{String s=text.getText().toString();if(s.trim().isEmpty())return;if(s.length()>limit){a.toast("最多 "+limit+" 字，已超出 "+(s.length()-limit)+" 字");return;}run.to(s);});send.setBackground(a.oval(ACCENT));send.setContentDescription("发送");a.add(line,send,48,48);a.add(this,line,-1,-2);this.line=line;
            text.addTextChangedListener(new Watch(()->{a.draft(draft,text.getText().toString());sync();}));sync();
        }
        private LinearLayout line,recording;private Media.Recorder recorder;private TextView recTime;
        private final List<String> mentions=new ArrayList<>();private boolean picking;
        /** The longest text allowed: SMS limit, or the group limit the server announced (X-LineFacet-Groups text=). */
        int limit=Chats.LIMIT;
        private int replySeq;private TextView replyBar;
        /** 回复: the quoted message shows above the text box until it is sent or ✕ is tapped. */
        void replyTo(int seq,String label){
            replySeq=seq;if(replyBar==null){replyBar=a.txt("",13,SECOND,false);replyBar.setSingleLine();replyBar.setEllipsize(TextUtils.TruncateAt.END);replyBar.setPadding(a.dp(12),a.dp(6),a.dp(12),a.dp(6));replyBar.setBackground(a.bg(0x12000000,10));replyBar.setOnClickListener(v->takeReply());addView(replyBar,0,new LayoutParams(-1,-2));}
            replyBar.setText(Lang.L("回复 ")+label+"    ✕");replyBar.setContentDescription(Lang.L("正在回复 ")+label+Lang.L("，点一下取消"));replyBar.setVisibility(VISIBLE);text.requestFocus();
        }
        int takeReply(){int r=replySeq;replySeq=0;if(replyBar!=null)replyBar.setVisibility(GONE);return r;}
        /** In a group: typing @ opens the member list; the picked one is written as @1202 and mentioned. */
        void mentionsIn(String gid){
            text.addTextChangedListener(new TextWatcher(){
                @Override public void beforeTextChanged(CharSequence s,int st,int c,int n){}
                @Override public void afterTextChanged(Editable e){}
                @Override public void onTextChanged(CharSequence s,int st,int before,int count){
                    if(picking||count!=1||before!=0||s.charAt(st)!='@')return;final int at=st+1;
                    Groups.mention(a,gid,id->{picking=true;String put=id.equals("all")?Lang.L("所有人")+" ":id+" ";int pos=Math.min(at,text.length());text.getText().insert(pos,put);text.setSelection(Math.min(text.length(),pos+put.length()));if(!mentions.contains(id))mentions.add(id);picking=false;});
                }});
        }
        List<String> takeMentions(){List<String> out=new ArrayList<>(mentions);mentions.clear();return out;}
        /** Enter key: send (setting “回车键发送”) or a new line. The keyboard's own Enter key follows the same
         *  setting (it shows “发送” when Enter sends); Shift+Enter on a hardware keyboard always makes a new line. */
        private void enterKey(){
            boolean sends=a.enterSends();
            if(sends){text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);text.setHorizontallyScrolling(false);text.setMaxLines(6);text.setImeOptions(EditorInfo.IME_ACTION_SEND);}
            else{text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);text.setImeOptions(EditorInfo.IME_ACTION_NONE);}
            text.setOnEditorActionListener((v,id,e)->{if(id==EditorInfo.IME_ACTION_SEND){send.performClick();return true;}return false;});
            text.setOnKeyListener((v,code,e)->{
                if(code!=KeyEvent.KEYCODE_ENTER&&code!=KeyEvent.KEYCODE_NUMPAD_ENTER)return false;
                if(!sends||e.isShiftPressed())return false;
                if(e.getAction()==KeyEvent.ACTION_DOWN)send.performClick();return true;});
        }
        private void startVoice(java.util.function.BiConsumer<byte[],Integer> onVoice){
            if(a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){a.toast("没有麦克风权限，无法录制语音");return;}
            if(a.busyCall()){a.toast("通话中不能录制语音");return;}
            recorder=new Media.Recorder();if(!recorder.start()){recorder=null;a.toast("麦克风无法使用");return;}
            Media.Voice.stop();
            if(recording==null){recording=a.row();recording.setGravity(Gravity.CENTER_VERTICAL);
                TextView cancel=a.action("取消",INK,0x14000000,()->{if(recorder!=null)recorder.cancel();recorder=null;showLine();});a.add(recording,cancel,-2,48);a.gap(recording,10);
                recTime=a.txt("",16,RED,true);recTime.setGravity(Gravity.CENTER);recording.addView(recTime,new LayoutParams(0,-2,1));a.gap(recording,10);
                TextView go=a.action("发送",Color.WHITE,ACCENT,()->finishVoice(onVoice));a.add(recording,go,-2,48);a.add(this,recording,-1,-2);}
            line.setVisibility(GONE);recording.setVisibility(VISIBLE);tickVoice(onVoice);
        }
        private void tickVoice(java.util.function.BiConsumer<byte[],Integer> onVoice){
            if(recorder==null)return;int s=recorder.seconds();recTime.setText("● "+Lang.L("正在录音")+"  "+s/60+":"+String.format(Locale.ROOT,"%02d",s%60)+" / 1:00");
            if(s>=Media.VOICE_MAX){finishVoice(onVoice);return;}postDelayed(()->tickVoice(onVoice),250);
        }
        private void finishVoice(java.util.function.BiConsumer<byte[],Integer> onVoice){
            if(recorder==null)return;Media.Recorder r=recorder;recorder=null;byte[] wav=r.stop();int secs=r.recordedSeconds();showLine();
            if(wav==null){a.toast("说话时间太短");return;}onVoice.accept(wav,secs);
        }
        private void showLine(){if(recording!=null)recording.setVisibility(GONE);line.setVisibility(VISIBLE);}
        @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();if(recorder!=null){recorder.cancel();recorder=null;}}
        private LinearLayout emojiPanel(MainActivity a){
            HorizontalScrollView sv=new HorizontalScrollView(a);sv.setHorizontalScrollBarEnabled(false);LinearLayout row=a.row();row.setPadding(a.dp(2),a.dp(4),a.dp(2),a.dp(4));
            for(String e:EMOJI){TextView t=a.action(e,INK,0,()->insert(e));t.setTextSize(22);LayoutParams lp=new LayoutParams(a.dp(42),a.dp(42));lp.rightMargin=a.dp(2);row.addView(t,lp);}
            sv.addView(row,new FrameLayout.LayoutParams(-2,-2));LinearLayout wrap=a.column();a.add(wrap,sv,-1,52);return wrap;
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
            sv.addView(row,new FrameLayout.LayoutParams(-2,-2));a.add(stickers,sv,-1,66);
        }
        void sync(){
            String s=text.getText().toString();int n=s.length(),parts=Chats.parts(s);boolean busy=a.sendingSms();String progress=a.smsProgress();
            count.setText(busy?progress:n>limit?n+" / "+limit+" 字":n>60?n+" 字 · 按 "+parts+" 条计费":"");count.setTextColor(n>limit?RED:SECOND);count.setVisibility(count.length()==0?GONE:VISIBLE);boolean on=!busy&&!s.trim().isEmpty();send.setEnabled(on);send.setAlpha(on?1:.4f);
        }
    }
    private static final class Watch implements TextWatcher {
        final Runnable run;Watch(Runnable run){this.run=run;}
        @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){}@Override public void onTextChanged(CharSequence s,int a,int b,int c){}@Override public void afterTextChanged(Editable s){run.run();}
    }

    static final class Conversation extends LinearLayout {
        final Composer composer;private final MainActivity a;private final String peer,key;private final boolean group;private final Bubbles bubbles=new Bubbles();private final TextView empty;private List<JSONObject> shown=new ArrayList<>();private int loading;
        Conversation(MainActivity a,String peer){
            super(a);this.a=a;this.peer=peer;key=Chats.key(peer);setOrientation(VERTICAL);group=Groups.is(peer);JSONObject g=group?Groups.find(Groups.id(peer)):null;boolean system=!group&&Numbers.system(peer),hidden=!group&&Numbers.hidden(peer),noReply=hidden||system||(group&&!Groups.active(g));String number=group?(g==null?"":Groups.members(g).size()+Lang.L(" 人")+(Groups.quiet(g)?Lang.L(" · 免打扰"):"")):CallScreen.shortNumber(peer),name=Contacts.label(a,peer);
            LinearLayout h=head(a,a::onBackPressed);Avatars.Badge face=new Avatars.Badge(a);face.show(Avatars.of(a,peer));a.add(h,face,40,40);a.gap(h,10);LinearLayout words=a.column();TextView title=a.txt(system?"未接来电":hidden?"未知号码":name.isEmpty()?number:name,18,Color.WHITE,true),sub=a.txt(group?number:name.isEmpty()||hidden||system?"":number,13,0xffe4e2ff,false);for(TextView t:new TextView[]{title,sub}){t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);a.add(words,t,-1,-2);}sub.setVisibility(sub.length()==0?GONE:VISIBLE);h.addView(words,new LayoutParams(0,-2,1));
            if(!noReply&&!group){TextView call=a.action("☎",Color.WHITE,0x30ffffff,()->a.callTo(peer));call.setTextSize(19);call.setContentDescription("拨打");a.add(h,call,44,44);a.gap(h,8);}TextView more=a.action("⋮",Color.WHITE,0x30ffffff,()->{if(group)Groups.menu(a,peer);else a.chatMenu(peer,shown);});more.setTextSize(20);more.setContentDescription("更多");a.add(h,more,44,44);a.add(this,h,-1,60);
            if(group&&g!=null&&!Groups.noticeText(g).isEmpty()){TextView n=a.txt(Lang.L("公告：")+Groups.noticeText(g).replace('\n',' '),13,0xff7a4a00,false);n.setSingleLine();n.setEllipsize(TextUtils.TruncateAt.END);n.setPadding(a.dp(14),a.dp(8),a.dp(14),a.dp(8));n.setBackgroundColor(0xfffff4e0);n.setOnClickListener(v->Groups.notice(a,Groups.id(peer),false));a.add(this,n,-1,-2);}
            FrameLayout box=new FrameLayout(a);ListView list=new ListView(a);list.setAdapter(bubbles);list.setDivider(null);list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));list.setStackFromBottom(true);list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);list.setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(8));list.setClipToPadding(false);list.setOnItemClickListener((p,v,i,id)->a.messageOptions(shown.get(i)));box.addView(list,new FrameLayout.LayoutParams(-1,-1));
            empty=a.txt("",14,SECOND,false);empty.setGravity(Gravity.CENTER);box.addView(empty,new FrameLayout.LayoutParams(-1,a.dp(120)));addView(box,new LayoutParams(-1,0,1));// emoji between SIP extensions; attachments, stickers and voice also need the server's file service
            boolean ext=!noReply&&a.extensionChat(peer),rich=ext&&(group?a.hasFileService():a.fileSmsEnabled(peer));
            String silenced=group?Groups.muted(a,g):"";
            composer=noReply||!silenced.isEmpty()?null:new Composer(a,key,this::send,ext,rich?()->a.sendFile(peer):null,rich?id->a.sendSticker(peer,id):null,rich?(wav,secs)->a.sendVoice(peer,wav,secs):null);
            if(composer!=null&&!ext&&!group){TextView plain=a.txt(a.ownExtension()?"对方是外线号码，只能发文字短信（没有表情、附件和语音）":"本机不是 SIP 分机，只能发文字短信",12,SECOND,false);plain.setPadding(a.dp(14),a.dp(4),a.dp(14),0);a.add(this,plain,-1,-2);}
            if(composer!=null){if(group){composer.mentionsIn(Groups.id(peer));composer.limit=Groups.textLimit();}a.add(this,composer,-1,-2);}
            else if(group){TextView gone=a.txt(!silenced.isEmpty()&&!noReply?silenced:g!=null&&g.optBoolean("dissolved")?"这个群组已解散":"你已不在这个群聊中",14,SECOND,false);gone.setGravity(Gravity.CENTER);gone.setPadding(0,a.dp(14),0,a.dp(14));a.add(this,gone,-1,-2);}
        }
        private int readSent;
        /** The send button: to the group (with the people picked after @ and the quoted message) or to the number. */
        private void send(String s){if(group)a.sendGroupText(peer,s,composer.takeMentions(),composer.takeReply());else a.sendSms(Collections.singletonList(peer),s);}
        /** Something is being written: rebuilding the page now would be in the way (the draft is kept anyway). */
        boolean typing(){return composer!=null&&composer.text.hasFocus()&&composer.text.length()>0;}
        /** 回复 from the message menu: the quoted message shows above the text box. */
        void replyTo(JSONObject o){if(composer==null)return;String who=Records.incoming(o)?senderName(o):Lang.L("我");String t=o.optString("caption");if(t.isEmpty())t=o.optString("text");composer.replyTo(o.optInt("seq"),who+"："+t);}
        String senderName(JSONObject o){String src=o.optString("source");String l=Contacts.label(a,src);if(l.isEmpty())l=o.optString("source_name");if(l.isEmpty()&&group)l=Groups.nick(Groups.find(Groups.id(peer)),src);return l.isEmpty()?CallScreen.shortNumber(src):l;}
        void reload(){final int id=++loading;Records.load(a,"message",r->{if(id==loading)received(r);});}
        void received(List<JSONObject> r){
            List<JSONObject> out=new ArrayList<>();for(Chats.Chat c:Chats.group(r,Chats.read(a)))if(c.key.equals(key)){out.addAll(c.messages);if(a.reading())Chats.markRead(a,c);}
            Collections.reverse(out);shown=out;
            // Tell the server how far we have read (op read), so 查看已读 and our other devices agree.
            if(group&&a.reading()){int top=0;for(JSONObject o:out)if(Records.incoming(o))top=Math.max(top,o.optInt("seq"));if(top>readSent){readSent=top;a.groupCmd("group_read",Groups.id(peer),top);}}empty.setText(out.isEmpty()?"还没有短信":"");bubbles.notifyDataSetChanged();
        }
        static JSONObject file0(JSONObject o){return o.optJSONObject("file");}
        private final class Bubbles extends BaseAdapter {
            @Override public int getCount(){return shown.size();}
            @Override public Object getItem(int i){return shown.get(i);}
            @Override public long getItemId(int i){return i;}
            @Override public View getView(int i,View old,ViewGroup parent){
                Bubble b=old==null?new Bubble():(Bubble)old.getTag();JSONObject o=shown.get(i);boolean in=Records.incoming(o),failed=!in&&!Chats.sent(o)&&!Chats.sending(o);
                // One time for messages that belong together, as in the phone's own app.
                String t=o.optString("time"),before=i==0?"":shown.get(i-1).optString("time");boolean apart=before.length()<16||t.length()<16||!before.substring(0,15).equals(t.substring(0,15));b.time.setVisibility(apart?VISIBLE:GONE);b.time.setText(Chats.when(o,true));
                b.text.setText(o.optString("text"));b.text.setBackground(a.bg(in?0xffffffff:MINE,20));b.line.setGravity(in?Gravity.START:Gravity.END);b.state.setGravity(in?Gravity.START:Gravity.END);
                boolean event=o.optBoolean("event");String sender=senderName(o);
                // A reply shows the quoted message first; a recalled one only "已撤回"; a caption goes under the picture.
                JSONObject rq=o.optJSONObject("reply");String body=o.optBoolean("recalled")?(in?sender:Lang.L("你"))+Lang.L(" 撤回了一条消息"):o.optString("text");
                if(o.optJSONObject("file")!=null&&!o.optString("caption").isEmpty())body=o.optString("caption");
                if(rq!=null&&!o.optBoolean("recalled")){String rn=rq.optString("name");if(rn.isEmpty())rn=rq.optString("from");b.text.setText("「"+rn+"："+rq.optString("text")+"」\n"+body);}else b.text.setText(body);
                if(o.optBoolean("recalled"))event=true;
                b.who.setText(sender);b.who.setGravity(Gravity.START);b.who.setVisibility(group&&in&&!event?VISIBLE:GONE);
                if(event){b.text.setBackground(a.bg(0x14000000,12));b.text.setTextSize(12);b.text.setTextColor(SECOND);b.line.setGravity(Gravity.CENTER);}else{b.text.setTextSize(16);b.text.setTextColor(INK);}
                String st=o.optString("state");boolean upFail=st.startsWith("上传失败")||(failed&&file0(o)!=null);
                b.state.setText(in?"":upFail?(st.contains("：")?st.substring(st.indexOf('：')+1)+"  · ":"")+"点此重新发送":failed?"未送达，点此重发":Chats.uploading(o)?"正在上传…":Chats.sending(o)?"正在发送…":i==shown.size()-1?"已发送":"");
                if(upFail)b.state.setOnClickListener(x->a.resendAttachment(o));else b.state.setOnClickListener(null);b.state.setClickable(upFail);b.state.setTextColor(failed?RED:SECOND);b.state.setVisibility(b.state.length()==0?GONE:VISIBLE);b.view.setContentDescription((in?"对方：":"我：")+b.text.getText()+"，"+Chats.when(o,true)+"，"+b.state.getText());
                // Missed-call notices carry voicemail ids (X-LineFacet-Missed); file messages carry a "file" object.
                b.vms.removeAllViews();org.json.JSONArray ids=o.optJSONArray("voicemails");JSONObject file=o.optJSONObject("file");boolean any=false;
                if(ids!=null&&ids.length()>0){any=true;for(int k=0;k<ids.length();k++){final String id=ids.optString(k);if(!id.matches("[0-9a-f]{32}"))continue;TextView link=a.action(ids.length()>1?"▶ 收听留言 "+(k+1):"▶ 收听留言",0xff634af1,0xffe9e6ff,()->a.openVoicemail(id));link.setTextSize(14);LayoutParams lp=new LayoutParams(-2,a.dp(40));lp.topMargin=a.dp(4);lp.gravity=Gravity.START;b.vms.addView(link,lp);}}
                // Attachments: the picture / video / voice itself, no file name. Tap opens it (picture full screen,
                // video plays, voice plays); hold for download, save as, add to stickers and delete.
                boolean media=false;
                if(file!=null){final String fid=file.optString("id",file.optString("tag")),nm=file.optString("name"),kind=file.optString("kind");if(fid.matches("[0-9a-f]{32}")){any=true;media=true;
                    LayoutParams lp=new LayoutParams(-2,-2);lp.topMargin=a.dp(4);lp.gravity=in?Gravity.START:Gravity.END;
                    View v;
                    if(Media.isVoice(file)||kind.equals("audio")){
                        boolean voice=Media.isVoice(file);int secs=Media.voiceSeconds(file);
                        TextView vt=a.txt(voice?Media.voiceLabel(Media.Voice.playing(fid),secs):(Media.Voice.playing(fid)?"■  ":"▶  ")+(nm.isEmpty()?"音频":nm),15,in?INK:INK,false);
                        vt.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));vt.setGravity(in?Gravity.START|Gravity.CENTER_VERTICAL:Gravity.END|Gravity.CENTER_VERTICAL);vt.setBackground(a.bg(in?0xffffffff:MINE,20));
                        vt.setContentDescription(voice?"语音消息 "+secs+" 秒":"音频 "+nm);
                        if(voice)lp.width=a.dp(Media.voiceWidthDp(secs));else{vt.setSingleLine();vt.setEllipsize(TextUtils.TruncateAt.MIDDLE);vt.setMaxWidth(a.dp(240));}
                        vt.setOnClickListener(x->Media.Voice.toggle(a,fid,this::notifyDataSetChanged));v=vt;
                    }else if(kind.equals("image")||kind.equals("video")){
                        FrameLayout box=new FrameLayout(a);android.widget.ImageView iv=new android.widget.ImageView(a);android.graphics.Bitmap thumb=a.filePreview(fid);
                        iv.setBackground(a.bg(0xffe8e8ef,14));iv.setAdjustViewBounds(true);iv.setMaxWidth(a.dp(220));iv.setMaxHeight(a.dp(240));iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);iv.setClipToOutline(true);
                        if(thumb!=null){iv.setImageBitmap(thumb);box.addView(iv,new FrameLayout.LayoutParams(-2,-2));}else box.addView(iv,new FrameLayout.LayoutParams(a.dp(160),a.dp(120)));
                        if(kind.equals("video")){TextView play=a.txt("▶",26,Color.WHITE,true);play.setGravity(Gravity.CENTER);play.setBackground(a.oval(0x66000000));box.addView(play,new FrameLayout.LayoutParams(a.dp(52),a.dp(52),Gravity.CENTER));}
                        box.setContentDescription(kind.equals("video")?"视频，点一下播放":"图片，点一下查看");box.setOnClickListener(x->{if(kind.equals("video"))Media.playVideo(a,fid);else Media.viewImage(a,fid);});v=box;
                    }else{
                        long sz=file.optLong("size");TextView ft=a.txt("📎  "+(nm.isEmpty()?"文件":nm)+(sz>0?"  ·  "+human(sz):""),14,INK,false);ft.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));ft.setBackground(a.bg(in?0xffffffff:MINE,16));ft.setMaxWidth(a.dp(250));
                        ft.setOnClickListener(x->a.fileOptions(o));v=ft;
                    }
                    v.setClickable(true);v.setLongClickable(true);v.setOnLongClickListener(x->{a.fileOptions(o);return true;});b.vms.addView(v,lp);}}
                b.line.setVisibility(media&&o.optString("caption").isEmpty()?GONE:VISIBLE);
                b.vms.setVisibility(any?VISIBLE:GONE);
                return b.view;
            }
        }
        private final class Bubble {
            final LinearLayout view,line,vms;final TextView time,text,state,who;
            Bubble(){
                view=a.column();time=a.txt("",12,SECOND,false);time.setGravity(Gravity.CENTER);time.setPadding(0,a.dp(12),0,a.dp(6));a.add(view,time,-1,-2);who=a.txt("",12,SECOND,false);who.setPadding(a.dp(8),a.dp(2),0,0);a.add(view,who,-1,-2);line=a.row();text=a.txt("",16,INK,false);text.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));text.setLineSpacing(a.dp(3),1);text.setMaxWidth((int)(a.getResources().getDisplayMetrics().widthPixels*.76f));line.addView(text,new LayoutParams(-2,-2));line.setPadding(0,a.dp(3),0,a.dp(3));a.add(view,line,-1,-2);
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
