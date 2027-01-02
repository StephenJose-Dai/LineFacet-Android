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
    /**
     * The text bar of a conversation, laid out like WeChat: [voice ⟷ keyboard] [text box / 按住 说话] [😊] [⊕ / send].
     * 😊 opens the emoji panel (tabs: emoji ☺ and favourites ♡); ⊕ opens the tiles 相册 / 拍摄 / 文件 / 位置. Plain icons,
     * no grey circles, so nothing is pushed off the edge. Emoji, favourites, voice and the ⊕ tiles only between SIP
     * extensions (and in groups); with an outside number it is the text box and send.
     */
    static final class Composer extends LinearLayout {
        // A compact, frequently used emoji set. Emoji are plain Unicode text per the server spec,
        // so they ride in the normal message body with no special content-type.
        static final String[] EMOJI={"😀","😁","😂","🤣","😊","😍","😘","😎","🤔","😅","😳","😭","😢","😡","😴","🤗","🙄","😏","😱","🤝","👍","👎","👌","🙏","👏","💪","✌️","🎉","🔥","❤️","💔","✨","⭐","🌟","💯","☀️","🌙","☕","🍺","🎂","🌹","🐶","🐱","🐷","🌈","🎁","💰","🚗"};
        final EditText text;private final ImageView send,plus,smile,voiceKey;private final TextView count,hold;private final MainActivity a;private final LinearLayout line;private final FrameLayout panels;
        private final java.util.function.Consumer<String> onSticker;private final java.util.function.BiConsumer<byte[],Integer> onVoice;private final Send run;private final boolean emojiOk;
        private LinearLayout emojiPanel,plusPanel;private boolean voiceMode,showingStickers;
        private Runnable album,camera,file,location;
        Composer(MainActivity a,String draft,Send run){this(a,draft,run,false,null,null,null);}
        Composer(MainActivity a,String draft,Send run,boolean rich,Runnable onAttach,java.util.function.Consumer<String> onSticker){this(a,draft,run,rich,onAttach,onSticker,null);}
        /** rich: emoji (both ends are extensions). onAttach / onSticker / onVoice: also need the file service. */
        Composer(MainActivity a,String draft,Send run,boolean rich,Runnable onAttach,java.util.function.Consumer<String> onSticker,java.util.function.BiConsumer<byte[],Integer> onVoice){
            super(a);this.a=a;this.run=run;this.onSticker=onSticker;this.onVoice=onVoice;this.emojiOk=rich;this.file=onAttach;
            setOrientation(VERTICAL);setBackgroundColor(0xfff4f5fa);
            count=a.txt("",12,SECOND,false);count.setGravity(Gravity.END);count.setPadding(a.dp(12),a.dp(4),a.dp(12),0);a.add(this,count,-1,-2);
            line=a.row();line.setGravity(Gravity.CENTER_VERTICAL);line.setPadding(a.dp(6),a.dp(6),a.dp(6),a.dp(6));
            voiceKey=icon(R.drawable.ic_msg_voice,"语音消息",this::toggleVoice);
            if(rich&&onVoice!=null)line.addView(voiceKey,new LayoutParams(a.dp(40),a.dp(40)));
            FrameLayout box=new FrameLayout(a);
            text=new EditText(a);text.setHint(Lang.L("请输入您要发送的消息"));text.setText(a.draft(draft));text.setTextSize(16);text.setTextColor(INK);text.setHintTextColor(0xffa4a8c0);
            text.setBackground(a.bg(Color.WHITE,10));text.setPadding(a.dp(12),a.dp(9),a.dp(12),a.dp(9));text.setMinHeight(a.dp(40));text.setSingleLine(false);text.setMaxLines(5);text.setVerticalScrollBarEnabled(true);
            box.addView(text,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
            hold=a.txt("按住 说话",15,INK,true);hold.setGravity(Gravity.CENTER);hold.setBackground(a.bg(Color.WHITE,10));hold.setVisibility(GONE);hold.setContentDescription(Lang.L("按住说话，松开发送，上滑取消"));
            box.addView(hold,new FrameLayout.LayoutParams(-1,a.dp(40),Gravity.CENTER_VERTICAL));
            LayoutParams bp=new LayoutParams(0,-2,1);bp.leftMargin=a.dp(4);bp.rightMargin=a.dp(4);line.addView(box,bp);
            smile=icon(R.drawable.ic_msg_smile,"表情",()->showPanel(true));
            if(rich)line.addView(smile,new LayoutParams(a.dp(40),a.dp(40)));
            plus=icon(R.drawable.ic_msg_plus,"更多：相册、拍摄、文件、位置",()->showPanel(false));
            line.addView(plus,new LayoutParams(a.dp(40),a.dp(40)));
            send=icon(R.drawable.ic_msg_send,"发送",this::sendNow);send.setColorFilter(ACCENT);
            line.addView(send,new LayoutParams(a.dp(40),a.dp(40)));
            a.add(this,line,-1,-2);
            panels=new FrameLayout(a);panels.setVisibility(GONE);a.add(this,panels,-1,-2);
            holdToTalk();enterKey();
            text.setOnFocusChangeListener((v,f)->{if(f)panels.setVisibility(GONE);});
            text.setOnClickListener(v->panels.setVisibility(GONE));
            text.addTextChangedListener(new Watch(()->{a.draft(draft,text.getText().toString());sync();}));sync();
        }
        /** The tiles behind ⊕ (each null when not offered). */
        void more(Runnable album,Runnable camera,Runnable file,Runnable location){this.album=album;this.camera=camera;if(file!=null)this.file=file;this.location=location;plusPanel=null;sync();}
        private boolean hasMore(){return album!=null||camera!=null||file!=null||location!=null;}
        private ImageView icon(int res,String desc,Runnable r){
            ImageView v=new ImageView(a);v.setImageResource(res);v.setColorFilter(INK);v.setScaleType(ImageView.ScaleType.FIT_CENTER);v.setPadding(a.dp(7),a.dp(7),a.dp(7),a.dp(7));
            v.setContentDescription(Lang.L(desc));v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->r.run());MainActivity.pressed(v);return v;
        }
        private void sendNow(){String s=text.getText().toString();if(s.trim().isEmpty())return;if(s.length()>limit){a.toast("最多 "+limit+" 字，已超出 "+(s.length()-limit)+" 字");return;}run.to(s);}
        private void hideKeyboard(){android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);if(im!=null)im.hideSoftInputFromWindow(text.getWindowToken(),0);}
        /** 😊 (emoji) or ⊕ (tiles): the same panel space below the bar; tapping the same button again closes it. */
        private void showPanel(boolean emoji){
            LinearLayout want=emoji?emojiPanel():plusPanel();boolean open=panels.getVisibility()==VISIBLE&&panels.getChildCount()>0&&panels.getChildAt(0)==want;
            if(open){panels.setVisibility(GONE);smile.setImageResource(R.drawable.ic_msg_smile);return;}
            if(voiceMode)toggleVoice();
            hideKeyboard();panels.removeAllViews();panels.addView(want,new FrameLayout.LayoutParams(-1,-2));panels.setVisibility(VISIBLE);
            smile.setImageResource(emoji?R.drawable.ic_msg_keyboard:R.drawable.ic_msg_smile);
        }
        private void toggleVoice(){
            voiceMode=!voiceMode;text.setVisibility(voiceMode?GONE:VISIBLE);hold.setVisibility(voiceMode?VISIBLE:GONE);
            voiceKey.setImageResource(voiceMode?R.drawable.ic_msg_keyboard:R.drawable.ic_msg_voice);voiceKey.setContentDescription(Lang.L(voiceMode?"键盘":"语音消息"));
            if(voiceMode){panels.setVisibility(GONE);hideKeyboard();}else text.requestFocus();
            sync();
        }
        // ---- 按住 说话: hold to record, let go to send, slide up to cancel (like WeChat)
        private Media.Recorder recorder;private boolean cancelling;
        private void holdToTalk(){
            hold.setOnTouchListener((v,e)->{
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:startVoice();return true;
                    case MotionEvent.ACTION_MOVE:if(recorder!=null){boolean c=e.getY()<-a.dp(56);if(c!=cancelling){cancelling=c;tickVoice();}}return true;
                    case MotionEvent.ACTION_UP:if(cancelling)cancelVoice();else finishVoice();return true;
                    case MotionEvent.ACTION_CANCEL:cancelVoice();return true;
                    default:return true;
                }});
        }
        private void startVoice(){
            if(onVoice==null)return;
            if(a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){a.toast("没有麦克风权限，无法录制语音");return;}
            if(a.busyCall()){a.toast("通话中不能录制语音");return;}
            recorder=new Media.Recorder();if(!recorder.start()){recorder=null;a.toast("麦克风无法使用");return;}
            Media.Voice.stop();cancelling=false;hold.setBackground(a.bg(0xffd9dcea,10));tickVoice();
        }
        private void tickVoice(){
            if(recorder==null){hold.setText(Lang.L("按住 说话"));hold.setTextColor(INK);hold.setBackground(a.bg(Color.WHITE,10));return;}
            int s=recorder.seconds();
            hold.setText(cancelling?Lang.L("松开手指，取消发送"):Lang.L("松开 发送")+"  "+s/60+":"+String.format(Locale.ROOT,"%02d",s%60));hold.setTextColor(cancelling?RED:INK);
            if(s>=Media.VOICE_MAX){finishVoice();return;}removeCallbacks(ticker);postDelayed(ticker,250);
        }
        private final Runnable ticker=this::tickVoice;
        private void cancelVoice(){if(recorder!=null){recorder.cancel();recorder=null;}tickVoice();}
        private void finishVoice(){
            if(recorder==null)return;Media.Recorder r=recorder;recorder=null;byte[] wav=r.stop();int secs=r.recordedSeconds();tickVoice();
            if(wav==null){a.toast("说话时间太短");return;}onVoice.accept(wav,secs);
        }
        @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();if(recorder!=null){recorder.cancel();recorder=null;}}
        // ---- panels
        private LinearLayout emojiPanel(){
            if(emojiPanel!=null)return emojiPanel;
            LinearLayout p=a.column();p.setBackgroundColor(0xfff4f5fa);
            LinearLayout tabs=a.row();tabs.setGravity(Gravity.CENTER_VERTICAL);tabs.setPadding(a.dp(10),a.dp(4),a.dp(10),a.dp(4));
            ImageView t1=icon(R.drawable.ic_msg_smile,"表情",()->{showingStickers=false;fillEmoji();}),t2=icon(R.drawable.ic_msg_heart,"收藏的表情",()->{showingStickers=true;fillEmoji();});
            tabs.addView(t1,new LayoutParams(a.dp(48),a.dp(36)));if(onSticker!=null)tabs.addView(t2,new LayoutParams(a.dp(48),a.dp(36)));
            a.add(p,tabs,-1,-2);
            ScrollView sv=new ScrollView(a);sv.setTag("grid");a.add(p,sv,-1,220);
            emojiPanel=p;fillEmoji();return p;
        }
        private void fillEmoji(){
            LinearLayout p=emojiPanel;if(p==null)return;LinearLayout tabs=(LinearLayout)p.getChildAt(0);
            for(int i=0;i<tabs.getChildCount();i++)tabs.getChildAt(i).setBackground(i==(showingStickers?1:0)?a.bg(Color.WHITE,18):null);
            ScrollView sv=(ScrollView)p.getChildAt(1);sv.removeAllViews();Flow f=new Flow(a);f.setPadding(a.dp(10),a.dp(6),a.dp(10),a.dp(10));
            if(!showingStickers){for(String e:EMOJI){TextView t=a.txt(e,26,INK,false);t.setGravity(Gravity.CENTER);t.setClickable(true);t.setOnClickListener(v->insert(e));f.addView(t,new ViewGroup.LayoutParams(a.dp(46),a.dp(46)));}}
            else{
                org.json.JSONArray favs=a.stickerList();
                if(favs.length()==0){TextView tip=a.txt("长按收到的图片，选“收藏为表情”，就会出现在这里",13,SECOND,false);tip.setPadding(a.dp(8),a.dp(20),a.dp(8),0);f.addView(tip,new ViewGroup.LayoutParams(-1,-2));}
                for(int i=0;i<favs.length();i++){org.json.JSONObject o=favs.optJSONObject(i);if(o==null)continue;final String id=o.optString("id");if(!id.matches("[0-9a-f]{32}"))continue;
                    ImageView iv=new ImageView(a);iv.setScaleType(ImageView.ScaleType.CENTER_CROP);iv.setBackground(a.bg(0xffe8e9f2,10));iv.setClipToOutline(true);
                    try{android.graphics.BitmapFactory.Options op=new android.graphics.BitmapFactory.Options();op.inSampleSize=4;android.graphics.Bitmap bm=android.graphics.BitmapFactory.decodeFile(a.stickerBytes(id).getAbsolutePath(),op);if(bm!=null)iv.setImageBitmap(bm);}catch(Throwable ignore){}
                    iv.setOnClickListener(v->{if(onSticker!=null)onSticker.accept(id);panels.setVisibility(GONE);});
                    iv.setOnLongClickListener(v->{a.menu("收藏的表情",m->m.add("移除",()->{Stickers.remove(a,id);fillEmoji();}));return true;});
                    f.addView(iv,new ViewGroup.LayoutParams(a.dp(70),a.dp(70)));}
            }
            sv.addView(f,new FrameLayout.LayoutParams(-1,-2));
        }
        private LinearLayout plusPanel(){
            if(plusPanel!=null)return plusPanel;
            LinearLayout p=a.column();p.setBackgroundColor(0xfff4f5fa);p.setPadding(a.dp(14),a.dp(14),a.dp(14),a.dp(18));
            Flow f=new Flow(a);
            Object[][] tiles={{album,R.drawable.ic_msg_image,"相册"},{camera,R.drawable.ic_msg_camera,"拍摄"},{file,R.drawable.ic_msg_file,"文件"},{location,R.drawable.ic_msg_location,"位置"}};
            for(Object[] t:tiles){final Runnable r=(Runnable)t[0];if(r==null)continue;
                LinearLayout c=a.column();c.setGravity(Gravity.CENTER_HORIZONTAL);
                ImageView ic=new ImageView(a);ic.setImageResource((Integer)t[1]);ic.setColorFilter(INK);ic.setPadding(a.dp(16),a.dp(16),a.dp(16),a.dp(16));ic.setBackground(a.bg(Color.WHITE,16));
                c.addView(ic,new LayoutParams(a.dp(60),a.dp(60)));TextView l=a.txt((String)t[2],12,SECOND,false);l.setGravity(Gravity.CENTER);l.setPadding(0,a.dp(6),0,0);c.addView(l,new LayoutParams(-2,-2));
                c.setClickable(true);c.setContentDescription(Lang.L((String)t[2]));c.setOnClickListener(v->{panels.setVisibility(GONE);r.run();});MainActivity.pressed(c);
                f.addView(c,new ViewGroup.LayoutParams(a.dp(78),a.dp(88)));}
            a.add(p,f,-1,-2);plusPanel=p;return p;
        }
        private final List<String> mentions=new ArrayList<>();private boolean picking;
        /** The longest text allowed: SMS limit, or the group limit the server announced (X-LineFacet-Groups text=). */
        int limit=Chats.LIMIT;
        private int replySeq;private TextView replyBar;
        /** 回复: the quoted message shows above the text box until it is sent or ✕ is tapped. */
        void replyTo(int seq,String label){
            replySeq=seq;if(replyBar==null){replyBar=a.txt("",13,SECOND,false);replyBar.setSingleLine();replyBar.setEllipsize(TextUtils.TruncateAt.END);replyBar.setPadding(a.dp(12),a.dp(6),a.dp(12),a.dp(6));replyBar.setBackground(a.bg(0x12000000,10));replyBar.setOnClickListener(v->takeReply());addView(replyBar,0,new LayoutParams(-1,-2));}
            replyBar.setText(Lang.L("回复 ")+label+"    ✕");replyBar.setContentDescription(Lang.L("正在回复 ")+label+Lang.L("，点一下取消"));replyBar.setVisibility(VISIBLE);if(voiceMode)toggleVoice();text.requestFocus();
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
            if(sends){text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);text.setHorizontallyScrolling(false);text.setMaxLines(5);text.setImeOptions(EditorInfo.IME_ACTION_SEND);}
            else{text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);text.setImeOptions(EditorInfo.IME_ACTION_NONE);}
            text.setOnEditorActionListener((v,id,e)->{if(id==EditorInfo.IME_ACTION_SEND){sendNow();return true;}return false;});
            text.setOnKeyListener((v,code,e)->{
                if(code!=KeyEvent.KEYCODE_ENTER&&code!=KeyEvent.KEYCODE_NUMPAD_ENTER)return false;
                if(!sends||e.isShiftPressed())return false;
                if(e.getAction()==KeyEvent.ACTION_DOWN)sendNow();return true;});
        }
        private void insert(String e){int st=Math.max(0,text.getSelectionStart()),en=Math.max(st,text.getSelectionEnd());text.getText().replace(st,en,e);text.setSelection(st+e.length());}
        void sync(){
            String s=text.getText().toString();int n=s.length(),parts=Chats.parts(s);boolean busy=a.sendingSms();String progress=a.smsProgress();
            count.setText(busy?progress:n>limit?n+" / "+limit+" 字":n>60?n+" 字 · 按 "+parts+" 条计费":"");count.setTextColor(n>limit?RED:SECOND);count.setVisibility(count.length()==0?GONE:VISIBLE);
            // like WeChat: ⊕ while the box is empty, the send arrow once something is written
            boolean written=!voiceMode&&!s.trim().isEmpty(),more=emojiOk&&hasMore();
            plus.setVisibility(more&&!written?VISIBLE:GONE);send.setVisibility(more&&!written?GONE:voiceMode?GONE:VISIBLE);
            boolean on=!busy&&written;send.setEnabled(on);send.setAlpha(on?1:.35f);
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
            if(composer!=null&&rich)composer.more(()->a.pickMedia(peer),()->a.takePhoto(peer),()->a.sendFile(peer),ext?()->Locations.menu(a,peer,this::send):null);
            else if(composer!=null&&ext)composer.more(null,null,null,()->Locations.menu(a,peer,this::send));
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
            List<JSONObject> out=new ArrayList<>();for(Chats.Chat c:Chats.group(r,Chats.read(a)))if(c.key.equals(key)){out.addAll(c.messages);if(a.reading()){Chats.markRead(a,c);if(!group)a.sendReadReceipts(peer,c.messages);}}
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
                Bubble b=old==null?new Bubble():(Bubble)old.getTag();JSONObject o=shown.get(i);boolean in=Records.incoming(o),queued=!in&&Chats.queued(o),failed=!in&&!Chats.sent(o)&&!Chats.sending(o)&&!queued;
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
                // 未读 / 已读 as the server reports them (docs/server/未读已读与离线消息.md); 已发送 without its receipt
                String sent=o.optBoolean("recalled")?"":o.has("sstate")?(o.optBoolean("read")||"read".equals(o.optString("sstate"))?"已读":o.optBoolean("receipt")?"未读":"已发送"):i==shown.size()-1?"已发送":"";
                b.state.setText(in?"":queued?Chats.QUEUED:upFail?(st.contains("：")?st.substring(st.indexOf('：')+1)+"  · ":"")+"点此重新发送":failed?(st.startsWith("发送失败")||st.startsWith("已在另一台")?st+"  · 点此重发":"未送达，点此重发"):Chats.uploading(o)?"正在上传…":Chats.sending(o)?"正在发送…":sent);
                if(upFail)b.state.setOnClickListener(x->a.resendAttachment(o));else b.state.setOnClickListener(null);b.state.setClickable(upFail);b.state.setTextColor(failed?RED:SECOND);b.state.setVisibility(b.state.length()==0?GONE:VISIBLE);b.view.setContentDescription((in?"对方：":"我：")+b.text.getText()+"，"+Chats.when(o,true)+"，"+b.state.getText());
                // Missed-call notices carry voicemail ids (X-LineFacet-Missed); file messages carry a "file" object.
                b.vms.removeAllViews();org.json.JSONArray ids=o.optJSONArray("voicemails");JSONObject file=o.optJSONObject("file");boolean any=false;
                if(ids!=null&&ids.length()>0){any=true;for(int k=0;k<ids.length();k++){final String id=ids.optString(k);if(!id.matches("[0-9a-f]{32}"))continue;TextView link=a.action(ids.length()>1?"▶ 收听留言 "+(k+1):"▶ 收听留言",0xff634af1,0xffe9e6ff,()->a.openVoicemail(id));link.setTextSize(14);LayoutParams lp=new LayoutParams(-2,a.dp(40));lp.topMargin=a.dp(4);lp.gravity=Gravity.START;b.vms.addView(link,lp);}}
                // Attachments: the picture / video / voice itself, no file name. Tap opens it (picture full screen,
                // video plays, voice plays); hold for download, save as, add to stickers and delete.
                boolean media=false;
                if(file!=null){final String fid=file.optString("id",file.optString("tag")),nm=file.optString("name"),kind=Media.kindOf(a,file);MediaKind.probe(a,file,this::notifyDataSetChanged);if(fid.matches("[0-9a-f]{32}")){any=true;media=true;
                    LayoutParams lp=new LayoutParams(-2,-2);lp.topMargin=a.dp(4);lp.gravity=in?Gravity.START:Gravity.END;
                    View v;
                    if(kind.equals("voice")||kind.equals("audio")){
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
                        if(kind.equals("video")){
                            // like WeChat: a ring with a triangle in the middle, the length at the bottom right
                            android.widget.ImageView play=new android.widget.ImageView(a);play.setImageResource(R.drawable.ic_player_play);int pp=a.dp(12);play.setPadding(pp+a.dp(2),pp,pp-a.dp(2),pp);
                            android.graphics.drawable.GradientDrawable ring=new android.graphics.drawable.GradientDrawable();ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);ring.setColor(0x59000000);ring.setStroke(a.dp(2),Color.WHITE);play.setBackground(ring);
                            box.addView(play,new FrameLayout.LayoutParams(a.dp(48),a.dp(48),Gravity.CENTER));
                            int secs=Media.videoSeconds(a,file);
                            if(secs>=0){TextView len=a.txt(secs/60+":"+String.format(java.util.Locale.ROOT,"%02d",secs%60),12,Color.WHITE,false);len.setShadowLayer(a.dp(2),0,0,0xaa000000);FrameLayout.LayoutParams lp2=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);lp2.setMargins(0,0,a.dp(8),a.dp(6));box.addView(len,lp2);}
                            if(thumb==null){iv.setBackground(a.bg(0xff2b2d3a,14));}
                        }
                        box.setContentDescription(kind.equals("video")?"视频，点一下播放":"图片，点一下查看");box.setOnClickListener(x->{if(kind.equals("video"))Media.playVideo(a,fid,()->a.fileOptions(o));else Media.viewImage(a,fid,()->a.fileOptions(o));});v=box;
                    }else{
                        long sz=file.optLong("size");TextView ft=a.txt("📎  "+(nm.isEmpty()?"文件":nm)+(sz>0?"  ·  "+human(sz):""),14,INK,false);ft.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));ft.setBackground(a.bg(in?0xffffffff:MINE,16));ft.setMaxWidth(a.dp(250));
                        ft.setOnClickListener(x->Media.openAuto(a,fid,nm,()->a.fileOptions(o),this::notifyDataSetChanged));v=ft;
                    }
                    v.setClickable(true);v.setLongClickable(true);v.setOnLongClickListener(x->{a.fileOptions(o);return true;});b.vms.addView(v,lp);}}
                // a sent location: a card with a small map instead of the text and link
                Locations.Place place=file==null&&!o.optBoolean("recalled")&&rq==null?Locations.parse(o.optString("text")):null;
                if(place!=null){any=true;media=true;LayoutParams lp=new LayoutParams(Math.min(a.dp(260),(int)(a.getResources().getDisplayMetrics().widthPixels*.72f)),-2);lp.topMargin=a.dp(4);lp.gravity=in?Gravity.START:Gravity.END;b.vms.addView(Locations.card(a,place,()->a.messageOptions(o)),lp);}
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
        private int place(int width,boolean really){int x0=getPaddingLeft(),x=x0,y=getPaddingTop(),row=0;width-=getPaddingRight();for(int i=0;i<getChildCount();i++){View v=getChildAt(i);int w=v.getMeasuredWidth(),h=v.getMeasuredHeight();if(x>x0&&x+w>width){x=x0;y+=row+gap;row=0;}if(really){int d=(getResources().getDisplayMetrics().density*40>h)?(int)(getResources().getDisplayMetrics().density*40-h)/2:0;v.layout(x,y+d,x+w,y+d+h);}row=Math.max(row,Math.max(h,(int)(getResources().getDisplayMetrics().density*40)));x+=w+gap;}return y+row+getPaddingBottom();}
    }
}
