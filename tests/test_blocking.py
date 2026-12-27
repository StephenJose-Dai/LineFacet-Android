"""Blocking on the phone: rules, refused calls and messages put aside."""
import json, unittest
import blocking
from test_call_setup import CallSetup as Pair

def rules(**kw):return dict({'on':True,'calls':True,'sms':True,'hidden':False,'strangers':False,'numbers':[],'words':[],'contacts':[]},**kw)

class Rules(unittest.TestCase):
    def test_calls(self):
        listed=rules(numbers=['13800138000','400*','*110'],contacts=['13800138000'])
        for n in ('13800138000','sip:+8613800138000@x','4008001234','+864008001234','02166110'):self.assertEqual(blocking.call(listed,n),'黑名单',n)
        for n in ('13800138001','8400','sip:1201@400.example','400'[:2]):self.assertEqual(blocking.call(listed,n),'',n)
        self.assertEqual(blocking.call(listed,'anonymous'),'');self.assertEqual(blocking.call(rules(hidden=True),'sip:anonymous@anonymous.invalid'),'隐藏号码')
        only=rules(strangers=True,contacts=['13800138000','02166668888'])
        for n in ('+8613800138000','+862166668888'):self.assertEqual(blocking.call(only,n),'',n)
        self.assertEqual(blocking.call(only,'1202'),'不在联系人中');self.assertEqual(blocking.call(only,'anonymous'),'隐藏号码')
        for off in ({},rules(on=False,numbers=['1*']),rules(calls=False,numbers=['1*'])):self.assertEqual(blocking.call(off,'1202'),'')
    def test_texts(self):
        r=rules(numbers=['106*'],words=['贷款','Loan'],contacts=['1202'])
        self.assertEqual(blocking.text(r,'1069800','你好'),'黑名单');self.assertIn('贷款',blocking.text(r,'1203','低息贷款'));self.assertIn('Loan',blocking.text(r,'1203','cheap LOANs'))
        self.assertEqual(blocking.text(r,'1202','低息贷款'),'');self.assertEqual(blocking.text(r,'1203','你好'),'');self.assertEqual(blocking.text(rules(strangers=True),'1203','你好'),'')
        self.assertEqual(blocking.text(rules(sms=False,words=['贷款']),'1','贷款'),'')

class Blocked(Pair):
    test_mute_and_record_before_answer=test_failures_are_readable=test_waiting_tone_while_ringing=None
    def stored(self,kind):return json.loads(self.phones['1202'].records(kind))
    def test_call_and_message(self):
        self.send('1202','block',rules(numbers=['1201']));self.wait(lambda:self.phones['1202'].phone.rules)
        seen=[];self.send('1201','dial','1202')
        self.wait(lambda:seen.append(self.snap('1202')['state']) or self.stored('blocked_call'));self.wait(lambda:self.states()==['ready','ready'])
        self.assertNotIn('ringing',seen);self.assertEqual(self.snap('1202')['calls'],[]);self.assertEqual(self.stored('blocked_call')[0]['reason'],'黑名单');self.assertIn('已拒接',self.snap('1201')['calls'][0]['state'])
        self.send('1201','message','1202','你好');self.wait(lambda:self.stored('blocked_message'))
        s=self.snap('1202');self.assertEqual((s['messages'],s['incoming_events']),([],[]));self.assertEqual(self.stored('blocked_message')[0]['text'],'你好')
        # Taken off the list, both arrive again; the sender could not tell the difference for the message.
        self.send('1202','block',rules());self.wait(lambda:not self.phones['1202'].phone.rules['numbers'])
        self.send('1201','message','1202','再见');self.wait(lambda:self.snap('1202')['messages']);self.assertEqual(len(self.snap('1202')['incoming_events']),1)
        self.wait(lambda:self.states()==['ready','ready']);self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing']);self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
        ids=[r['id'] for r in self.stored('blocked_call')];self.assertEqual(self.phones['1202'].delete(json.dumps(ids),False),1);self.assertEqual(self.stored('blocked_call'),[])
    def test_only_the_newest_are_kept(self):
        import client
        old,client.BLOCKED_KEPT=client.BLOCKED_KEPT,3
        try:
            for i in range(5):self.phones['1202'].history.put_blocked('blocked_call','黑名单',target=str(i))
            self.phones['1202'].history.put('call',target='x',end='1');self.assertEqual([r['target'] for r in self.stored('blocked_call')],['4','3','2'])
        finally:client.BLOCKED_KEPT=old
del Pair
if __name__=='__main__':unittest.main()
