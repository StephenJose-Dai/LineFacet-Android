"""未读、已读与离线消息 (server V27.01.011100, docs/server/未读已读与离线消息.md)."""
import ast, pathlib, queue, types, unittest
from app.sip import SipClient, message_id, parse_status, STATUS_TYPE, RETRY_CODES
import client


class History:
    def __init__(self):self.rows=[]
    def every(self,kind,limit=None):return [r for r in reversed(self.rows)]
    def get(self,i):return next((dict(r) for r in self.rows if r['id']==i),None)
    def update(self,i,**d):
        for r in self.rows:
            if r['id']==i:r.update(d)
    def begin(self,method,cid,account,source,dest,**kw):
        i=str(len(self.rows)+1);self.rows.append({'id':i,'call_id':cid,'target':dest,'direction':kw.get('direction'),'text':kw.get('body',b'').decode()});return i
    def response(self,i,code):self.update(i,state=client.Phone.sent_detail(code))
    def finish(self,i,reason,ok=False):self.update(i,state=reason)


def engine(answers):
    """A SipClient whose server answers come from `answers` (status, headers); None = no answer."""
    c=SipClient.__new__(SipClient)
    c.registered=True;c.username='1201';c.domain='NexusLink';c.password='x';c.transport='UDP';c.local_host='127.0.0.1';c.local_port=5060
    c.server='127.0.0.1';c.port=5060;c.timeout=1;c.communication_archive=History();c.sent=[]
    def tx(packet,deadline,**k):
        c.sent.append(packet);a=answers.pop(0)
        if a is None:raise TimeoutError('no answer')
        return ('SIP/2.0',a[1],b'',a[0])
    c._transaction=tx
    return c


class Status(unittest.TestCase):
    def test_message_id(self):
        self.assertEqual(message_id('abc123','1201'),'936e7826613cd02a2b273a6f05362aae')   # the server document's example

    def test_parse_status(self):
        d=parse_status(b'{"v":1,"state":"read","from":"1201","to":"1202","ids":["936E7826613CD02A2B273A6F05362AAE","bad"],"at":1798816757}')
        self.assertEqual((d['state'],d['from'],d['to'],d['ids'],d['at']),('read','1201','1202',['936e7826613cd02a2b273a6f05362aae'],1798816757))
        self.assertIsNone(parse_status(b'nonsense'))
        self.assertEqual(STATUS_TYPE,'application/vnd.linefacet.status+json')

    def test_send_carries_status_and_records_the_answer(self):
        c=engine([(202,{'x-linefacet-state':'waiting','x-linefacet-receipt':'1'})])
        self.assertEqual(c.send_message('1202','你好'),202)
        self.assertIn(b'x-linefacet-status: 1',c.sent[0].lower())
        r=c.communication_archive.rows[0]
        self.assertEqual((r['sstate'],r['receipt'],r['queued']),('waiting',True,False))
        self.assertEqual(r['mid'],message_id(r['call_id'],'1201'))
        # no receipt header: nobody there reports reads -> 已发送
        c=engine([(202,{'x-linefacet-state':'sent'})]);c.send_message('1202','x')
        self.assertFalse(c.communication_archive.rows[0]['receipt'])

    def test_no_answer_keeps_it_and_the_resend_uses_the_same_call_id(self):
        c=engine([None,(503,{}),(202,{'x-linefacet-state':'delivered','x-linefacet-receipt':'1'})])
        self.assertEqual(c.send_message('1202','你好'),0)
        r=c.communication_archive.rows[0]
        self.assertTrue(r['queued']);self.assertEqual(r['state'],'暂时连不上服务端，恢复后自动发送')
        c.send_message('1202','你好',call_id=r['call_id'],archive_id=r['id'])
        self.assertTrue(r['queued'])
        c.send_message('1202','你好',call_id=r['call_id'],archive_id=r['id'])
        self.assertFalse(r['queued']);self.assertEqual(len(c.communication_archive.rows),1)
        cids={[l for l in p.split(b'\r\n') if l.lower().startswith(b'call-id')][0] for p in c.sent}
        branches={[l for l in p.split(b'\r\n') if l.lower().startswith(b'via')][0] for p in c.sent}
        self.assertEqual(len(cids),1);self.assertEqual(len(branches),3)   # same Call-ID, new branch
        self.assertIn(503,RETRY_CODES)

    def test_a_read_notice_before_the_202_stays_read(self):
        c=engine([(202,{'x-linefacet-state':'sent','x-linefacet-receipt':'1'})])
        arch=c.communication_archive
        orig=arch.begin
        def begin(*a,**k):
            i=orig(*a,**k);arch.update(i,read=True);return i
        arch.begin=begin
        c.send_message('1202','x')
        self.assertTrue(arch.rows[0]['read'])
        self.assertNotIn('sstate',arch.rows[0])

    def test_failures(self):
        for code,text in ((410,'已取消'),(415,'不能接收'),(480,'不存在或已停用')):
            self.assertIn(text,client.Phone.sent_detail(code));self.assertFalse(client.Phone.accepted(code))
        self.assertTrue(client.Phone.accepted(202));self.assertTrue(client.Phone.accepted(0))


class PhoneSide(unittest.TestCase):
    def phone(self,status_ok=True,answer=(200,{'ok':True})):
        p=client.Phone.__new__(client.Phone)
        p.events=queue.Queue();p.history=History();p.number_kinds={};p.config={'user':'1201'};sent=[]
        p.client=types.SimpleNamespace(registered=True,status_ok=status_ok,send_status=lambda op:(sent.append(op),answer)[1])
        p.log=lambda *a,**k:None
        return p,sent

    def test_read_notice_for_our_messages(self):
        p,_=self.phone()
        p.history.rows=[{'id':'1','direction':'呼出','mid':'a'*32},{'id':'2','direction':'呼出','mid':'b'*32}]
        p._status_in({'state':'read','from':'1201','to':'1202','ids':['a'*32,'f'*32],'at':1})
        self.assertEqual([bool(r.get('read')) for r in p.history.rows],[True,False])

    def test_read_on_another_device_is_not_reported_again(self):
        p,sent=self.phone()
        p.history.rows=[{'id':'1','direction':'呼入','source':'1202','rid':'c'*32}]
        p._status_in({'state':'read','from':'1202','to':'1201','ids':['c'*32],'at':1})
        self.assertTrue(p.history.rows[0]['read']);self.assertTrue(p.history.rows[0]['reported'])
        p.mark_read('1202');self.assertEqual(sent,[])
        self.assertEqual(p.read_elsewhere,1)

    def test_mark_read_reports_in_parts_of_500(self):
        p,sent=self.phone()
        p.history.rows=[{'id':str(i),'direction':'呼入','source':'1202','rid':f'{i:032x}'} for i in range(1200)]+[{'id':'x','direction':'呼入','source':'1203','rid':'d'*32}]
        p.mark_read('1202')
        self.assertEqual([len(o['ids']) for o in sent],[500,500,200]);self.assertTrue(all(o['op']=='read' for o in sent))
        self.assertFalse(p.history.rows[-1].get('read'))
        sent.clear();p.mark_read('1202');self.assertEqual(sent,[])   # once each

    def test_unanswered_report_waits_for_the_next_login(self):
        p,sent=self.phone(answer=(408,{}))
        p.history.rows=[{'id':'1','direction':'呼入','source':'1202','rid':'c'*32}]
        p.mark_read('1202');self.assertFalse(p.history.rows[0].get('reported'))
        p.client.send_status=lambda op:(sent.append(op),(200,{'ok':True}))[1]
        p.report_reads();self.assertTrue(p.history.rows[0]['reported'])

    def test_old_server_gets_no_reports(self):
        p,sent=self.phone(status_ok=False)
        p.history.rows=[{'id':'1','direction':'呼入','source':'1202','rid':'c'*32}]
        p.mark_read('1202');self.assertEqual(sent,[]);self.assertTrue(p.history.rows[0]['read'])

    def test_expired_and_unsupported(self):
        p,_=self.phone()
        p.history.rows=[{'id':'1','direction':'呼出','mid':'a'*32,'queued':True}]
        p._status_in({'state':'unsupported','from':'1201','to':'1202','ids':['a'*32],'at':1})
        self.assertIn('不能接收',p.history.rows[0]['state']);self.assertFalse(p.history.rows[0]['queued'])

    def test_outbox_resends_with_the_same_call_id(self):
        p,_=self.phone();calls=[]
        p.client.send_message=lambda t,text,**k:calls.append((t,text,k))
        p.history.rows=[{'id':'1','direction':'呼出','queued':True,'retry_at':0,'call_id':'CID','target':'1202','text':'你好'},
                        {'id':'2','direction':'呼出','queued':False,'call_id':'X','target':'1202','text':'done'}]
        p.send_outbox()
        self.assertEqual(calls,[('1202','你好',{'archive_id':'1','call_id':'CID'})])
        calls.clear();p.send_outbox();self.assertEqual(calls,[])          # next try in a minute
        p.send_outbox(now_all=True);self.assertEqual(len(calls),1)        # right after login


class Code(unittest.TestCase):
    def test_no_method_is_defined_twice(self):
        # a second def silently replaced the first once (live location called the in-call position report)
        root=pathlib.Path(__file__).resolve().parents[1]/'app/src/main/python'
        for f in list(root.glob('app/*.py'))+[root/'client.py',root/'android_phone.py']:
            t=ast.parse(f.read_text(encoding='utf-8'))
            for node in [t]+[n for n in ast.walk(t) if isinstance(n,ast.ClassDef)]:
                names=[n.name for n in node.body if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef))]
                dup={n for n in names if names.count(n)>1}
                self.assertFalse(dup,f'{f.name}: {dup}')
