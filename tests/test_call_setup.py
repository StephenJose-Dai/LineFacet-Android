"""Extension-to-extension calls: choices made while it is still ringing, and readable failures."""
import json, tempfile, time, unittest
from pathlib import Path
from fakes import Bridge
from app.sip_server import Registrar, SipServer
from client import call_failure, outcome
from test_android_bridge import FakePcm

class CallSetup(unittest.TestCase):
    def setUp(self):
        self.users={'1201':{'secret':'a'},'1202':{'secret':'b'},'1203':{'secret':'c'}}
        self.srv=SipServer(Registrar(self.users.get),port=0,transports=('UDP',));self.port=self.srv.start()['UDP']
        self.tmp=tempfile.TemporaryDirectory();self.phones={}
        for u in ('1201','1202'):
            x=self.phones[u]=Bridge(str(Path(self.tmp.name)/u),FakePcm)
            self.send(u,'connect',dict(host='127.0.0.1',port=self.port,user=u,password=self.users[u]['secret'],domain='NexusLink',transport='UDP',record=False))
        self.wait(lambda:self.states()==['ready','ready'])
    def tearDown(self):
        for x in self.phones.values():x.shutdown()
        self.srv.stop();self.tmp.cleanup()
    def send(self,u,name,*args):self.phones[u].submit(name,json.dumps(args))
    def snap(self,u):return json.loads(self.phones[u].snapshot())
    def states(self):return [self.snap(u)['state'] for u in ('1201','1202')]
    def wait(self,pred):
        end=time.monotonic()+8
        while time.monotonic()<end:
            if pred():return
            time.sleep(.03)
        self.fail(str([self.snap(u) for u in self.phones]))
    def test_position_is_sent_only_when_given_and_logs_hold_no_secrets(self):
        lines=[];self.phones['1201'].log=lambda level,text:lines.append((level,text));sent=[]
        sock=self.phones['1201'].phone.client.sock;real=sock._sock
        class Spy:
            def __getattr__(self,n):return getattr(real,n)
            def sendto(self,data,address):sent.append(bytes(data));return real.sendto(data,address)
        sock._sock=Spy()
        def call(*args):
            sent.clear();self.send('1201','dial','1202',*args);self.wait(lambda:self.states()==['dialing','ringing']);self.send('1202','answer');self.wait(lambda:self.states()==['active','active'])
            self.send('1201','dtmf','7');time.sleep(.2);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready']);return [x for x in sent if x.startswith(b'INVITE')]
        invites=call('geo:31.205120,121.590340;u=8');self.assertTrue(invites);self.assertTrue(all(b'\r\nGeolocation: <geo:31.205120,121.590340;u=8>\r\n' in x for x in invites))
        for bad in ((),('geo:1,2>\r\nEvil: 1',)):self.assertFalse(any(b'Geolocation' in x or b'Evil' in x for x in call(*bad)))
        text='\n'.join(t for _,t in lines);self.assertIn('INVITE sip:1202',text);self.assertIn(('info','状态 ready → dialing：正在拨号'),lines);self.assertNotIn('Digest',text);self.assertNotIn('按键 7',text)
    def test_one_text_to_several_people(self):
        def result():return self.snap('1201').get('message_result') or {}
        text='长'*500;self.send('1201','messages',['1202','1203','1202'],text,'g1');self.wait(lambda:result().get('request')=='g1' and result()['finished'])
        r=result();self.assertEqual((r['done'],r['total'],r['failed']),(3,3,['1203'])) # 1203 is not signed in and this test server keeps nothing (a real one answers 202)
        self.wait(lambda:len(self.snap('1202')['messages'])==2);self.assertEqual({m['text'] for m in self.snap('1202')['messages']},{text})
        self.assertEqual([m['target'].split('@')[0].replace('sip:','') for m in self.snap('1201')['messages']],['1202','1203','1202'])
        # Messages also go out while a call rings (server doc 多设备登录 §6); the call is not disturbed.
        self.send('1202','dial','1201');self.wait(lambda:self.states()==['ringing','dialing']);self.send('1201','messages',['1202','1203'],'later','g2');self.wait(lambda:result().get('request')=='g2' and result()['finished'])
        self.assertEqual(result()['failed'],['1203']);self.assertEqual(self.states(),['ringing','dialing'])
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
    def test_caller_hears_why_the_call_was_not_connected(self):
        said=lambda:self.snap('1201').get('outcome') or {}
        self.send('1201','dial','1203');self.wait(lambda:said().get('say')=='offline');first=said();self.assertEqual((first['peer'],self.snap('1201')['calls'][0]['id']),('1203',first['id']))
        self.wait(lambda:self.states()==['ready','ready']);self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1202','hangup')
        self.wait(lambda:said()['say']=='declined');busy=said();self.assertNotEqual(busy['id'],first['id']);self.wait(lambda:self.states()==['ready','ready'])
        # Nothing is said to a caller who gave up, nor after a conversation.
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready']);self.assertEqual(said(),busy)
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1202','answer');self.wait(lambda:self.states()==['active','active']);self.send('1202','hangup');self.wait(lambda:self.states()==['ready','ready']);self.assertEqual(said(),busy)
    def test_which_announcement(self):
        f=lambda code,rang=False:outcome(RuntimeError(f'SIP INVITE 失败：{code} x'),rang)
        self.assertEqual([f(c) for c in (486,600,603,404,484,403,480,503,488)],['busy','busy','declined','invalid','invalid','denied','offline','line','line'])
        self.assertEqual([f(480,True),f(408,True),outcome(TimeoutError(),True),outcome(TimeoutError(),False),outcome(OSError(),True)],['noanswer','noanswer','noanswer','line','line'])
        raw=Path(__file__).resolve().parents[1]/'app/src/main/res/raw'
        for x in ('busy','declined','noanswer','offline','invalid','denied','line'):self.assertTrue((raw/f'say_{x}.nlrec').is_file(),x)
    def test_decline_reports_a_reason_to_the_server(self):
        # The server only knows why a call was not answered if the phone says so (X-LineFacet-Reason).
        sent=[];c=self.phones['1202'].phone.client;real=c.sock._sock
        class Spy:
            def __getattr__(self,n):return getattr(real,n)
            def sendto(self,data,address):sent.append(bytes(data));return real.sendto(data,address)
        c.sock._sock=Spy()
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        self.send('1202','hangup');self.wait(lambda:self.states()==['ready','ready'])
        final=[p for p in sent if p.startswith(b'SIP/2.0 603')]
        self.assertTrue(final);self.assertTrue(all(b'\r\nx-linefacet-reason: rejected\r\n' in p.lower() for p in final))
    def test_missed_call_notice_carries_voicemail_ids(self):
        c=self.phones['1201'].phone.client;vid='4f0c2a9d5be84d0f9a7c1e2b3d4f5a6b'
        body='未接来电 1 个：\n13800138000，12月27日 15:58，无人接听，留言 12 秒\n'.encode('utf-8')
        head=('MESSAGE sip:1201@NexusLink SIP/2.0\r\nVia: SIP/2.0/UDP 127.0.0.1:12345;branch=z9hG4bKvm;rport\r\n'
              'From: <sip:missed-calls@127.0.0.1>;tag=srv\r\nTo: <sip:1201@NexusLink>\r\nCall-ID: vmnotice1\r\nCSeq: 1 MESSAGE\r\n'
              'X-LineFacet-Missed: reason=noanswer;time=1798358283;voicemail='+vid+'\r\n'
              'Content-Type: text/plain; charset=utf-8\r\nContent-Length: '+str(len(body))+'\r\n\r\n').encode('utf-8')
        c._handle_incoming_request(head+body,(c.server,c.port))
        msgs=self.phones['1201'].history.every('message');self.assertTrue(msgs);self.assertEqual(msgs[0].get('voicemails'),[vid])
    def test_other_devices_of_the_extension(self):
        # server doc 多设备登录: in-call notice, late / repeated messages, copies of sent ones, being signed out
        c=self.phones['1201'].phone.client
        def msg(cid,headers,body,frm='session',ctype='application/vnd.linefacet.session+json'):
            body=body.encode('utf-8')
            head=(f'MESSAGE sip:1201@NexusLink SIP/2.0\r\nVia: SIP/2.0/UDP 127.0.0.1:12345;branch=z9hG4bK{cid};rport\r\n'
                  f'From: <sip:{frm}@127.0.0.1>;tag=srv\r\nTo: <sip:1201@NexusLink>\r\nCall-ID: {cid}\r\nCSeq: 1 MESSAGE\r\n{headers}'
                  f'Content-Type: {ctype}\r\nContent-Length: {len(body)}\r\n\r\n').encode('utf-8')
            return c._handle_incoming_request(head+body,(c.server,c.port))
        msg('s1','','{"v":1,"event":"in-call","active":true,"device":"HUAWEI Mate 60","n":3}')
        self.assertEqual(self.snap('1201')['other_call'],'HUAWEI Mate 60')
        self.send('1201','dial','1202');self.wait(lambda:'HUAWEI Mate 60' in (self.snap('1201').get('error') or {}).get('text',''))
        self.assertEqual(self.states(),['ready','ready'])
        msg('s2','','{"v":1,"event":"in-call","active":false,"n":2}');self.assertEqual(self.snap('1201')['other_call'],'HUAWEI Mate 60')  # older
        msg('s3','','{"v":1,"event":"in-call","active":false,"n":4}');self.assertIsNone(self.snap('1201')['other_call'])
        for _ in range(2):msg('late1','X-LineFacet-Time: 1798645017\r\n','早上的短信','1203','text/plain; charset=utf-8')
        msg('copy1','X-LineFacet-Sent: to=1203\r\nX-LineFacet-Time: 1798645020\r\n','手机上发的','1201','text/plain; charset=utf-8')
        rows=self.phones['1201'].history.every('message')
        self.assertEqual(sum(r['text']=='早上的短信' for r in rows),1)
        late=next(r for r in rows if r['text']=='早上的短信');import datetime as dt;self.assertEqual(dt.datetime.fromisoformat(late['time']).timestamp(),1798645017)
        copy=next(r for r in rows if r['text']=='手机上发的');self.assertEqual((copy['direction'],copy['target']),('呼出','1203'))
        msg('s4','','{"v":1,"event":"signed-out","reason":"replaced","by":"HUAWEI Mate 60 Android 14"}')
        self.wait(lambda:self.snap('1201')['state']=='offline');self.assertIn('HUAWEI Mate 60 Android 14',self.snap('1201')['signed_out'])
    def test_attachment_shown_before_upload(self):
        # server doc 文件短信 §4: the bubble appears at once ("正在上传"), a failed upload keeps it with the reason,
        # and the file message that follows reuses it; voice messages go as {"id":..,"voice":true}
        import json as js
        ph=self.phones['1201'].phone;c=ph.client;sent=[]
        orig=c.sock.sendto
        def spy(data,addr):
            if b'vnd.linefacet.file+json' in data:sent.append(data)
            return orig(data,addr)
        c.sock.sendto=spy
        rows=lambda:[r for r in ph.history.every('message') if (r.get('file') or {}).get('tag')=='t'*32 or r.get('tag')=='t'*32]
        self.send('1201','file_begin','1202','t'*32,js.dumps({'name':'voice-1-3s.wav','kind':'audio','voice':True,'duration':3}))
        self.wait(lambda:rows() and rows()[0]['state']=='正在上传')
        self.send('1201','file_failed','t'*32,'网络断开');self.wait(lambda:rows()[0]['state']=='上传失败：网络断开')
        self.send('1201','file_begin_again','t'*32);self.wait(lambda:rows()[0]['state']=='正在上传')
        self.send('1201','file','1202','b'*32,js.dumps({'name':'voice-1-3s.wav','kind':'audio'}),None,'t'*32,True)
        self.wait(lambda:sent and rows()[0]['state']!='正在上传')
        self.assertEqual(len(rows()),1);row=rows()[0]
        self.assertEqual((row['file']['id'],row['file'].get('voice'),row['text']),('b'*32,True,'[语音]'))
        self.assertIn(b'{"id": "'+b'b'*32+b'", "voice": true}',sent[0])
    def test_number_kind(self):
        # server doc 群组短信 §1: op=number tells extension from outside line (needs no file service)
        import json as js
        ph=self.phones['1201'].phone;c=ph.client;asked=[]
        def fake(body,timeout=None):
            d=js.loads(body);asked.append(d)
            if d['number']=='9999':return 500,b''
            return 200,js.dumps({'ok':True,'number':d['number'],'extension':d['number'].isdigit() and len(d['number'])<=7}).encode()
        c.group_request=fake
        for n in ('1203','13800138000','9999'):self.send('1201','number_check',n)
        self.wait(lambda:len(self.snap('1201').get('number_kinds') or {})==3)
        self.assertEqual(self.snap('1201')['number_kinds'],{'1203':True,'13800138000':False,'9999':None})
        self.assertEqual(asked[0],{'op':'number','number':'1203'})
    def test_server_groups(self):
        # server doc 群组短信: actions go to sip:groups@server (faked here), messages come from sip:group-<id>@server
        import json as js
        from app.groups import caps
        ph=self.phones['1201'].phone;c=ph.client;c.groups_caps=caps('v=1;text=10;recall=2;create=all')
        store={'seq':0,'sent':[]}
        info=lambda:{'id':'group-abc123','name':'项目组','owner':'1201','admins':[],'state':'active','rev':store['seq']+1,'seq':store['seq'],
                     'members':[{'number':'1201','name':''},{'number':'1202','name':'小王'}],'me':{'first':1,'read':0,'quiet':False}}
        def fake(body,timeout=None):
            d=js.loads(body);op=d['op'];store['sent'].append(d)
            if op=='create':return 200,js.dumps({'ok':True,'group':info()}).encode()
            if op=='send':
                if len(d.get('text',''))>10:return 413,js.dumps({'error':'Text Too Long'}).encode()
                store['seq']+=1;return 200,js.dumps({'ok':True,'seq':store['seq'],'id':'m%d'%store['seq'],'time':1798779100}).encode()
            if op=='list':return 200,js.dumps({'ok':True,'groups':[info()],'more':False}).encode()
            if op=='history':return 200,js.dumps({'ok':True,'messages':[{'group':'group-abc123','seq':s_,'id':'h%d'%s_,'from':'1202','time':1798779000+s_,'kind':'text','text':'补发%d'%s_} for s_ in range(d['after']+1,store['seq']+1)],'more':False}).encode()
            if op=='recall':return 200,b'{"ok":true}'
            if op=='reads':return 200,b'{"ok":true,"read":["1202"],"unread":[]}'
            return 200,b'{"ok":true}'
        c.group_request=fake
        self.send('1201','group_create','项目组',['1202']);self.wait(lambda:self.snap('1201').get('group_created')=='group-abc123')
        self.assertEqual(store['sent'][0],{'op':'create','name':'项目组','members':['1202']})
        rows=lambda:[r for r in ph.history.every('message') if r.get('group')=='group-abc123']
        self.send('1201','group_send','group-abc123','@1202 看一下',['1202'],False,0)
        self.wait(lambda:any(r['text']=='@1202 看一下' and r['state']=='已受理' for r in rows()))
        mine=next(r for r in rows() if r['text']=='@1202 看一下');self.assertEqual((mine['seq'],mine['direction']),(1,'呼出'))
        sent=store['sent'][-1];self.assertEqual((sent['mentions'],len(sent['client_id'])),(['1202'],32))
        self.send('1201','group_send','group-abc123','这一条太长了超过十个字',[],False,0)
        self.wait(lambda:'消息太长' in (self.snap('1201').get('error') or {}).get('text',''))   # checked here against text=10
        # a message from a member, a repeat of it, and a gap that is fetched with history
        def incoming(seq,body,frm='1202'):
            d=dict({'v':1,'group':'group-abc123','group_name':'项目组','seq':seq,'id':'x%d'%seq,'from':frm,'time':1798779200+seq},**body)
            raw=js.dumps(d,ensure_ascii=False).encode()
            head=(f'MESSAGE sip:1201@NexusLink SIP/2.0\r\nVia: SIP/2.0/UDP 127.0.0.1:1;branch=z9hG4bKg{seq}x{len(raw)};rport\r\nFrom: <sip:group-abc123@NexusLink>;tag=g\r\n'
                  f'To: <sip:1201@NexusLink>\r\nCall-ID: g{seq}{len(raw)}\r\nCSeq: 1 MESSAGE\r\nContent-Type: application/vnd.linefacet.group+json\r\nContent-Length: {len(raw)}\r\n\r\n').encode()
            c._handle_incoming_request(head+raw,(c.server,c.port))
        incoming(2,{'kind':'text','text':'@1201 开会','mentions':['1201']});incoming(2,{'kind':'text','text':'@1201 开会','mentions':['1201']})
        self.assertEqual(sum(r['text']=='@1201 开会' for r in rows()),1)
        self.assertTrue(next(r for r in rows() if r['text']=='@1201 开会')['mention'])
        store['seq']=4;incoming(5,{'kind':'text','text':'第五条'})
        self.wait(lambda:any(r["text"]=="补发4" for r in rows()))
        self.assertTrue(next(r for r in rows() if r['text']=='补发4')['muted'],'history is not announced again')
        incoming(6,{'kind':'event','event':{'type':'recalled','seq':2},'info':info()})
        self.wait(lambda:next(r for r in rows() if r.get('seq')==2)['recalled'])
        self.send('1201','group_reads','group-abc123',1);self.wait(lambda:(self.snap('1201').get('group_reads') or {}).get('read')==['1202'])
    def test_offline_while_location_is_off(self):
        c=self.phones['1202'].phone.client;sent=[];send=c._transaction;c._transaction=lambda packet,*a,**k:(sent.append(bytes(packet)),send(packet,*a,**k))[1]
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        config=dict(self.phones['1202'].phone.config);self.send('1202','report','','state=off',False);self.send('1202','disconnect') # as PhoneService.checkLocation()
        self.wait(lambda:self.states()==['ready','offline']);self.assertIn(b'Expires: 0',sent[-1]);self.assertIn(b'X-LineFacet-Location: state=off',sent[-1])
        calls=len(self.snap('1202')['calls']);self.send('1201','dial','1202');self.wait(lambda:self.states()==['ready','offline'] and '失败' in self.snap('1201')['calls'][0]['state'])
        self.send('1201','message','1202','x','r1');self.wait(lambda:self.snap('1201').get('message_result'));r=self.snap('1201')['message_result'];self.assertFalse(r['ok']);self.assertIn('发送失败',r['detail'])  # a real server keeps offline messages (202); 480 = no such extension
        s=self.snap('1202');self.assertEqual((len(s['calls']),s['messages']),(calls,[]))
        self.send('1202','connect',config);self.wait(lambda:self.states()==['ready','ready']);self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
    def test_position_during_a_call(self):
        c=self.phones['1201'].phone.client;self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1202','answer');self.wait(lambda:self.states()==['active','active'])
        self.assertEqual(c.send_location(),None) # nothing to send yet
        sent=[];send=c._transaction;c._transaction=lambda packet,*a,**k:(sent.append(bytes(packet)),send(packet,*a,**k))[1]
        self.send('1201','report','','state=searching',False);time.sleep(.2);self.assertEqual(sent,[])
        self.send('1201','report','','state=on;lat=1.000000;lon=2.000000',True);self.wait(lambda:len(sent)==1);self.assertTrue(sent[0].startswith(b'INFO '));self.assertTrue(sent[0].endswith(b'\r\n\r\nstate=on;lat=1.000000;lon=2.000000'))
        time.sleep(.3);self.send('1201','report','','state=off',True);time.sleep(.3);self.assertEqual(len(sent),1) # this server answers 405: not asked again
        c._transaction=lambda *a,**k:(None,{},b'',200,None);self.phones['1201'].phone.location_refused=None;self.send('1201','report','','state=off',True);time.sleep(.2);self.assertIsNone(self.phones['1201'].phone.location_refused);c._transaction=send
        self.assertEqual(self.states(),['active','active']);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
    def test_mute_and_record_before_answer(self):
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        self.assertEqual(self.snap('1202')['peer'].split('@')[0].replace('sip:',''),'1201')
        self.send('1201','mute',True);self.send('1201','record',True)
        s=self.snap('1201');self.assertTrue(s['muted'] and s['recording'])
        self.send('1202','answer');self.wait(lambda:self.states()==['active','active'])
        self.wait(lambda:self.snap('1201')['muted'] and self.snap('1201')['recording'])
        self.send('1201','mute',False);self.wait(lambda:not self.snap('1201')['muted'])
        self.send('1201','hold');self.wait(lambda:self.snap('1201')['held']);self.send('1201','hold');self.wait(lambda:not self.snap('1201')['held'])
        self.send('1201','dtmf','5');time.sleep(.3)
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
        self.assertTrue(self.snap('1201')['calls'][0]['recording'])
        # The next call starts with normal settings.
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        s=self.snap('1201');self.assertFalse(s['muted'] or s['recording'])
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
    def test_waiting_tone_while_ringing(self):
        self.assertFalse(self.snap('1201')['ringback'])
        self.send('1201','dial','1202');self.wait(lambda:self.snap('1201')['ringback'])
        self.assertFalse(self.snap('1202')['ringback']) # the called phone plays its ringtone instead
        # The line's own ringback music takes over, also through its pauses, and ours returns when it ends.
        phone=self.phones['1201'].phone
        class Early:heard_at=time.monotonic()
        real,phone.early=phone.early,Early;self.assertFalse(self.snap('1201')['ringback'])
        Early.heard_at=time.monotonic()-4.5;self.assertFalse(self.snap('1201')['ringback'])
        Early.heard_at=time.monotonic()-7;self.assertTrue(self.snap('1201')['ringback']);phone.early=real
        self.send('1202','answer');self.wait(lambda:self.states()==['active','active']);self.assertFalse(self.snap('1201')['ringback'])
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
        self.send('1201','dial','1202');self.wait(lambda:self.snap('1201')['ringback']);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready']);self.assertFalse(self.snap('1201')['ringback'])
    def test_failures_are_readable(self):
        self.send('1201','dial','1203');self.wait(lambda:'呼叫失败' in self.snap('1201')['detail'] and self.snap('1201')['state']=='ready')
        self.assertIn('对方未注册',self.snap('1201')['detail']);self.assertIn('480',self.snap('1201')['calls'][0]['state'])
        self.assertEqual(call_failure(RuntimeError('SIP INVITE 失败：486 SIP/2.0 486 Busy Here')),'对方正忙（SIP 486）')
        self.assertEqual(call_failure(RuntimeError('其他错误')),'其他错误')
if __name__=='__main__':unittest.main()
