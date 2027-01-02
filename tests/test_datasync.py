"""Settings, contacts, call log and message sync (docs/server/设置同步.md, 联系人通话记录短信同步.md)."""
import json, tempfile, time, types, unittest
from app import datasync
from app.datasync import Syncer, parse_heads, parse_settings_rev, norm_number, chunks


class History:
    def __init__(self):self.rows={'call':[],'message':[]}
    def every(self,kind,limit=None):return list(self.rows[kind])
    def put(self,kind,**d):d.setdefault('id',str(len(self.rows[kind])));self.rows[kind].append(d);return d['id']


class Server:
    """sip:sync@ and sip:settings@ of one extension, in memory."""
    def __init__(self):
        self.contacts={};self.rev=0;self.log=[];self.calls=[];self.messages=[];self.settings=[]
    def sync(self,op):
        self.log.append(op)
        if op['op']=='get':
            kind=op['kind'];src={'contacts':self.contacts_items,'calls':lambda:self.calls,'messages':lambda:self.messages}[kind]()
            items=[i for i in src if i['rev']>op['since']]
            page=items[:2];nxt=page[-1]['rev'] if page else op['since']
            return 200,{'ok':True,'now':time.time()+100,'kind':kind,'rev':self.rev,'next':nxt,'more':len(items)>2,
                        'items':[{k:v for k,v in i.items() if k!='rev'} for i in page]}
        base=self.rev;kept=[]
        for it in op['items']:
            have=self.contacts.get(it['id'])
            if have and have['time']>it['time']:kept.append({k:v for k,v in have.items() if k!='rev'});continue
            self.rev+=1;self.contacts[it['id']]=dict(it,rev=self.rev)
        return 200,{'ok':True,'now':time.time(),'kind':'contacts','base':base,'rev':self.rev,'kept':kept}
    def contacts_items(self):return sorted(self.contacts.values(),key=lambda i:i['rev'])
    def add(self,cid,value,t=100,deleted=False):
        self.rev+=1;self.contacts[cid]=dict(id=cid,time=t,rev=self.rev,**({'deleted':True} if deleted else {'value':value}))


def make(server,user='1201'):
    root=tempfile.mkdtemp()
    phone=types.SimpleNamespace(config={'user':user,'host':'pbx'},history=History(),events=[],log=lambda *a:None)
    phone.emit=lambda *a:phone.events.append(a)
    phone.client=types.SimpleNamespace(registered=True,send_sync=server.sync,send_settings=lambda op:(server.settings.append(op),(202,{}))[1],settings_rev=None,sync_heads=None)
    s=Syncer(phone,root);s._ensure()
    return s,phone


def run(s):
    """Everything due, in this thread."""
    for _ in range(5):
        s._run()


class Helpers(unittest.TestCase):
    def test_parsing(self):
        self.assertEqual(parse_heads('contacts=12;calls=340;messages=1288'),{'contacts':12,'calls':340,'messages':1288})
        self.assertIsNone(parse_heads(''))
        self.assertEqual(parse_settings_rev('rev=12'),12);self.assertIsNone(parse_settings_rev(''))
        self.assertEqual(norm_number('00 86 (138) 0013-8000'),'+8613800138000')
        self.assertEqual(norm_number('sip:1202@pbx'),'1202')
        parts=list(chunks([{'id':str(i),'value':{'name':'x'*100}} for i in range(30)]))
        self.assertTrue(all(len(json.dumps(p).encode())<1400 for p in parts));self.assertEqual(sum(map(len,parts)),30)


class Contacts(unittest.TestCase):
    def v(self,name,number,**k):d={f:'' for f in ('name','number','group','note','avatar','company')};d.update(name=name,number=number,**k);return d

    def test_first_sync_merges(self):
        srv=Server()
        srv.add('13800138000',{'name':'王小明','number':'13800138000','note':''})   # both: the server's, our note fills its blank
        srv.add('10086',{'name':'移动','number':'10086'})                          # only there: added here
        s,phone=make(srv)
        s.contacts_local([{'id':'13800138000','value':self.v('小明','13800138000',note='同学')},
                          {'id':'1202','value':self.v('张三','1202')}])                 # only here: uploaded with time 0
        s.on_register(None,{'contacts':2,'calls':0,'messages':0});run(s)
        got={c['id']:c.get('value') for b in s.out if b['kind']=='contacts' for c in b['items']}
        self.assertEqual(got['10086']['name'],'移动');self.assertEqual(got['13800138000']['name'],'王小明');self.assertEqual(got['13800138000']['note'],'同学')
        self.assertEqual(srv.contacts['1202']['time'],0)
        self.assertEqual(srv.contacts['13800138000']['value']['note'],'同学')
        self.assertTrue(s.state.d['contacts_done'])
        self.assertEqual(s.state.d['next']['contacts'],srv.rev)

    def test_changes_both_ways(self):
        srv=Server();s,phone=make(srv)
        s.contacts_local([{'id':'1202','value':self.v('张三','1202')}])
        s.on_register(None,{'contacts':0,'calls':0,'messages':0});run(s)
        # a change here goes up; the app's echo of the same list sends nothing
        s.contacts_local([{'id':'1202','value':self.v('张三丰','1202')}]);run(s)
        self.assertEqual(srv.contacts['1202']['value']['name'],'张三丰')
        n=len(srv.log);s.contacts_local([{'id':'1202','value':self.v('张三丰','1202')}]);run(s);self.assertEqual(len(srv.log),n)
        # deleted here
        s.contacts_local([]);run(s);self.assertTrue(srv.contacts['1202'].get('deleted'))
        # another device adds and removes
        srv.add('1203',{'name':'李四','number':'1203'},t=int(time.time())+500)
        s.sync_notice({'v':1,'event':'changed','heads':{'contacts':srv.rev}});run(s)
        self.assertEqual(s.out[-1]['items'],[{'id':'1203','value':{'name':'李四','number':'1203'}}])
        srv.add('1203',None,t=int(time.time())+600,deleted=True)
        s.sync_notice({'v':1,'event':'changed','heads':{'contacts':srv.rev}});run(s)
        self.assertEqual(s.out[-1]['items'],[{'id':'1203','deleted':True}])

    def test_other_extension_is_not_mixed_in(self):
        srv=Server();s,phone=make(srv)
        s.contacts_local([{'id':'1202','value':self.v('张三','1202')}],'1201@pbx')
        s.on_register(None,{'contacts':0,'calls':0,'messages':0});run(s)
        phone.config={'user':'1301','host':'pbx'}
        # the app still sends the old extension's list for a moment: ignored
        s.contacts_local([{'id':'9999','value':self.v('旧','9999')}],'1201@pbx')
        srv2=Server();phone.client.send_sync=srv2.sync
        s.on_register(None,{'contacts':0,'calls':0,'messages':0});run(s)
        self.assertEqual(srv2.contacts,{})
        self.assertTrue(any(b['kind']=='resend' for b in s.out))

    def test_reset_uploads_again(self):
        srv=Server();s,phone=make(srv)
        s.contacts_local([{'id':'1202','value':self.v('张三','1202')}])
        s.on_register(None,{'contacts':0,'calls':0,'messages':0});run(s)
        fresh=Server();orig=fresh.sync
        phone.client.send_sync=lambda op:(200,{'ok':True,'reset':True,'next':0,'items':[]}) if op['op']=='get' and op['since']>0 else orig(op)
        s.want.add('contacts');run(s)
        self.assertIn('1202',fresh.contacts)


class History_(unittest.TestCase):
    def test_calls_are_not_doubled(self):
        srv=Server();s,phone=make(srv)
        now=int(time.time())
        phone.history.rows['call'].append({'call_id':'C1','direction':'呼出','target':'1202','time':datasync.iso(now),'account':'1201'})
        phone.history.rows['call'].append({'call_id':'','direction':'呼入','target':'1203','time':datasync.iso(now),'account':'1201'})
        srv.calls=[{'rev':1,'id':'a'*32,'time':now,'value':{'number':'1202','direction':'out','time':now,'result':'answered','seconds':65,'call_id':'C1'}},
                   {'rev':2,'id':'b'*32,'time':now,'value':{'number':'1203','direction':'in','time':now+5,'result':'missed','seconds':0}},
                   {'rev':3,'id':'c'*32,'time':now,'value':{'number':'1204','direction':'in','time':now,'result':'missed','seconds':0,'call_id':'C3'}}]
        s.on_register(None,{'contacts':0,'calls':3,'messages':0});s.state.d['contacts_done']=True;s.want.discard('contacts');run(s)
        rows=phone.history.rows['call']
        self.assertEqual(len(rows),3);self.assertEqual(rows[-1]['state'],'未接来电');self.assertTrue(rows[-1]['synced'])
        self.assertEqual(s.state.d['next']['calls'],3)

    def test_messages_later_without_alert(self):
        srv=Server();s,phone=make(srv)
        now=int(time.time())
        phone.history.rows['message'].append({'rid':'d'*32,'direction':'呼入'})
        srv.messages=[{'rev':1,'id':'d'*32,'time':now,'value':{'number':'1202','direction':'in','time':now,'text':'已有','state':'read'}},
                      {'rev':2,'id':'e'*32,'time':now,'value':{'number':'1202','direction':'in','time':now,'text':'你好','state':'delivered','call_id':'x'}},
                      {'rev':3,'id':'f'*32,'time':now,'value':{'number':'1202','direction':'out','time':now,'file':{'id':'0'*32,'name':'a.jpg','kind':'image'},'state':'read'}}]
        s.on_register(None,{'contacts':0,'calls':0,'messages':3});s.state.d['contacts_done']=True;s.want.discard('contacts')
        run(s);self.assertEqual(len(phone.history.rows['message']),1)      # not in the first minute
        s.signed_in_at-=61;run(s)
        rows=phone.history.rows['message']
        self.assertEqual(len(rows),3)
        self.assertEqual((rows[1]['text'],rows[1]['read'],rows[1]['synced']),('你好',False,True))   # delivered = 未读
        self.assertEqual((rows[2]['direction'],rows[2]['mid'],rows[2]['read'],rows[2]['file']['name']),('呼出','f'*32,True,'a.jpg'))


class Settings(unittest.TestCase):
    def test_flow(self):
        srv=Server();s,phone=make(srv)
        s.settings_local({'key_tone':{'value':True,'time':0},'linefacet.ringtone':{'value':'builtin:2','time':50}})
        s.on_register(5,None);run(s)
        self.assertEqual(srv.settings[0],{'action':'get','since':0})
        self.assertEqual(srv.settings[1]['action'],'set')
        # the full answer: the server's key_tone wins (later), ringtone stays pending until echoed back
        s.settings_notice({'v':1,'rev':5,'base':0,'part':1,'parts':1,'full':True,'items':{'key_tone':{'value':False,'time':99},'language':{'value':'en-US','time':1}}})
        self.assertEqual(s.out[-1]['items'],{'key_tone':False,'language':'en-US'})
        self.assertIn('linefacet.ringtone',s.state.d['settings_pending'])
        s.settings_notice({'v':1,'rev':6,'base':5,'items':{'linefacet.ringtone':{'value':'builtin:2','time':50}}})
        self.assertEqual(s.state.d['settings_pending'],{});self.assertEqual(s.state.d['settings_rev'],6)
        # in two parts: saved only when both are here
        s.settings_notice({'v':1,'rev':7,'base':6,'part':1,'parts':2,'items':{'a.b':{'value':1,'time':1}}})
        self.assertEqual(s.state.d['settings_rev'],6)
        s.settings_notice({'v':1,'rev':7,'base':6,'part':2,'parts':2,'items':{'c.d':{'value':2,'time':1}}})
        self.assertEqual(s.state.d['settings_rev'],7);self.assertEqual(s.out[-1]['items'],{'a.b':1,'c.d':2})
        # something missed: get again from our version
        s.settings_notice({'v':1,'rev':10,'base':9,'items':{}});self.assertTrue(s.settings_due);run(s)
        self.assertEqual(srv.settings[-1],{'action':'get','since':7})

    def test_no_header_no_requests(self):
        srv=Server();s,phone=make(srv)
        s.on_register(None,None);s.settings_local({'key_tone':{'value':True,'time':1}});run(s)
        self.assertEqual((srv.settings,srv.log),([],[]))
