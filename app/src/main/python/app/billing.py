"""Local prepaid/postpaid ledger and concurrent call credit reservations."""
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from .core import now
import uuid


def money(value):
    try:
        d = Decimal(str(value))
        if not d.is_finite() or abs(d) > Decimal('1000000000'):
            raise ValueError('金额超出范围')
        return d.quantize(Decimal('.01'), rounding=ROUND_HALF_UP)
    except (InvalidOperation, TypeError):
        raise ValueError('金额无效') from None


def quote(seconds, rate, unit=60):
    if type(seconds) is not int or seconds < 0 or type(unit) is not int or not 1 <= unit <= 86400:
        raise ValueError('计费时长或单位无效')
    try:
        r = Decimal(str(rate))
        if not r.is_finite() or not 0 <= r <= 1000000:
            raise ValueError('费率无效')
        return money(Decimal(((seconds + unit - 1)//unit)*unit)*r/60)
    except InvalidOperation:
        raise ValueError('费率无效') from None


class Ledger:
    def __init__(self, store):
        self.store = store

    def create(self, name, mode="prepaid", credit=0):
        name = name.strip()
        credit=money(credit)
        if mode not in ('prepaid','postpaid') or credit<0 or (mode=='prepaid' and credit):raise ValueError('账户计费模式或信用额度无效')
        if not name: raise ValueError('账户名称不能为空')
        with self.store.lock:
            if any(v['name'] == name for _,v in self.store.all('billing_accounts')):
                raise ValueError('账户名称已存在')
            return self.store.put('billing_accounts', {'name':name, 'created':now(),'mode':mode,'credit':str(credit)})

    def balance(self, account):
        with self.store.lock:
            if not self.store.get('billing_accounts', account): raise ValueError('账户不存在')
            return sum((Decimal(v['amount']) for _,v in self.store.all('billing_ledger') if v['account']==account), Decimal('0.00'))

    def available(self,account,exclude=None):
        with self.store.lock:
            a=self.store.get('billing_accounts',account)
            if a is None:raise ValueError('账户不存在')
            limit=money(a.get('credit',0)) if a.get('mode')=='postpaid' else Decimal('0')
            held=sum((Decimal(v['amount']) for i,v in self.store.all('billing_holds') if i!=exclude and v['account']==account),Decimal('0'))
            return self.balance(account)+limit-held

    def reserve(self,account,call_id,seconds,rate,unit,*,config=None,started=None):
        amount=quote(seconds,rate,unit)
        billed=((seconds+unit-1)//unit)*unit
        parts=None
        if config and config.get('schedule'):
            from .scheduled_tariffs import segments,price
            parts=segments(config,seconds,started);billed=sum(p['billed_seconds'] for p in parts)
        with self.store.lock:
            old=self.store.get('billing_holds',call_id)
            if old and old['account']!=account:raise ValueError('预留账户冲突')
            if not old and any(v.get('config',{}).get('account')==account for _,v in self.store.all('billing_pending')):raise ValueError('存在未结算通话，请先处理')
            from .minute_bundles import reserve as reserve_bundle,ensure_monthly
            stamp=now()
            if not old:ensure_monthly(self.store,account,stamp)
            bundle_ids,bundle_seconds,left=reserve_bundle(self.store,account,call_id,billed,stamp,old)
            amount=price(parts,billed-left)[0] if parts is not None else quote(left,rate,1) if bundle_seconds else amount
            amount=max(amount,Decimal(old['amount']) if old else Decimal('0'))
            if self.available(account,call_id)<amount:raise ValueError('可用余额或信用额度不足')
            from .billing_risk import admit
            admit(self.store,account,call_id,amount,stamp,old is not None)
            self.store.put('billing_holds',{'account':account,'amount':str(amount),'time':stamp,'bundle_ids':bundle_ids,'bundle_seconds':bundle_seconds},call_id)
            return amount

    def release(self,call_id):
        with self.store.lock:
            hold=self.store.get('billing_holds',call_id)
            pending=self.store.get('billing_pending',call_id)
            if hold and pending and hold.get('bundle_seconds') and not self.store.get('billing_ledger','call:'+call_id):
                self.store.put('billing_pending',{**pending,'bundle_seconds':hold['bundle_seconds']},call_id)
            self.store.delete('billing_holds',call_id)

    def post(self, account, amount, kind, reference=None, details=None):
        amount = money(amount)
        if kind not in ('充值','退款','通话扣费','分钟包购买') or (kind=='充值' and amount<=0) or (kind!='充值' and amount>=0 and not (kind in ('通话扣费','分钟包购买') and amount==0)):
            raise ValueError('交易类型或金额无效')
        with self.store.lock:
            if not self.store.get('billing_accounts',account): raise ValueError('账户不存在')
            ident = reference or uuid.uuid4().hex
            old = self.store.get('billing_ledger',ident)
            entry = {'account':account,'amount':str(amount),'kind':kind,'details':details or {}}
            if old:
                if any(old.get(k)!=v for k,v in entry.items()): raise ValueError('交易编号冲突')
                return ident
            exclude=ident[5:] if kind=='通话扣费' and ident.startswith('call:') else None
            if kind=='退款' and self.balance(account)+amount<0:raise ValueError('退款不能使用信用额度')
            if amount<0 and self.available(account,exclude)+amount<0: raise ValueError('可用余额或信用额度不足')
            return self.store.put('billing_ledger',{**entry,'time':now()},ident)

    def _settlement(self,account,call_id,seconds,rate,unit):
        from .minute_bundles import consume
        amount=quote(seconds,rate,unit);billed=((seconds+unit-1)//unit)*unit
        with self.store.lock:
            hold=self.store.get('billing_holds',call_id) or self.store.get('billing_pending',call_id) or {}
            owner=hold.get('account') or hold.get('config',{}).get('account')
            if owner and owner!=account:raise ValueError('结算账户与预留账户不一致')
            call=self.store.get('calls',call_id,{})
            cfg=call.get('billing_snapshot') or {};parts=None
            if cfg.get('schedule') and call.get('connected') and Decimal(str(rate))==Decimal(cfg['rate']) and unit==cfg['unit']:
                from .scheduled_tariffs import segments,price
                parts=segments(cfg,seconds,call['connected']);billed=sum(p['billed_seconds'] for p in parts)
            allocations,left=consume(hold.get('bundle_seconds',{}),billed)
            if parts is not None:
                amount,rows=price(parts,billed-left);return amount,allocations,rows
            return (quote(left,rate,1) if allocations else amount),allocations,None

    def settlement_quote(self,account,call_id,seconds,rate,unit):
        with self.store.lock:
            if (self.store.get('calls',call_id) or {}).get('quota_query'):raise ValueError('运营商校准通话不参与本地计费')
            old=self.store.get('billing_ledger','call:'+call_id)
            if old:
                details=old['details']
                if old['account']!=account or old['kind']!='通话扣费' or details.get('seconds')!=seconds or Decimal(str(details.get('rate')))!=Decimal(str(rate)) or details.get('unit')!=unit:raise ValueError('此通话已经按其他参数结算')
                return -Decimal(old['amount']),details.get('bundle_seconds',{})
            return self._settlement(account,call_id,seconds,rate,unit)[:2]

    def settle(self, account, call_id, seconds, rate, unit):
        if not call_id: raise ValueError('通话编号不能为空')
        with self.store.lock:
            call=self.store.get('calls',call_id)
            if call is None: raise ValueError('通话记录不存在')
            if call.get('quota_query'):raise ValueError('运营商校准通话不参与本地计费')
            if call.get('status') in ('进行中','拨号中') and not call.get('end'):raise ValueError('通话尚未结束')
            snapshot=call.get('billing_snapshot') or {}
            if snapshot.get('account') and snapshot['account']!=account:raise ValueError('结算账户与拨号时绑定账户不一致')
            details={'seconds':seconds,'rate':str(rate),'unit':unit}
            if snapshot.get('tariff_id'):
                details['tariff_snapshot']={k:snapshot[k] for k in ('tariff_id','tariff_name','base_rate','discount','tariff_at','stacked_discounts') if k in snapshot}
                details['tariff_override']=Decimal(str(rate))!=Decimal(snapshot['rate']) or unit!=snapshot['unit']
            previous=self.store.get('billing_ledger','call:'+call_id)
            if previous:
                old_details={k:v for k,v in previous['details'].items() if k not in ('bundle_seconds','tariff_segments')}
                if previous['account']!=account or previous['kind']!='通话扣费' or old_details!=details:raise ValueError('交易编号冲突')
                return 'call:'+call_id
            amount,allocations,parts=self._settlement(account,call_id,seconds,rate,unit)
            if parts is not None:details['tariff_segments']=parts
            if allocations:details['bundle_seconds']=allocations
            return self.post(account,-amount,'通话扣费','call:'+call_id,details)


def configure_line(store, line, account, rate, unit, *, segmented=False):
    if not line: raise ValueError('请选择线路')
    if not account:
        store.delete('billing_line',line); return
    if not store.get('billing_accounts',account): raise ValueError('账户不存在')
    quote(0,rate,unit)
    store.put('billing_line',{'account':account,'rate':str(rate),'unit':unit,**({'segmented':True} if segmented else {})},line)


def settle_finished(store, call):
    """Opt-in outgoing calls only; snapshot tariff at dial time, no silent debt."""
    from .reporting import seconds
    cfg=call.get('billing_snapshot')
    if not cfg or call.get('direction')!='呼出' or not call.get('end') or call.get('billing_review_required'): return None
    if not call.get('connected'):
        Ledger(store).release(call['id']);return None
    ident=call['id']
    with store.lock:
        existing=store.get('billing_ledger','call:'+ident)
        if existing:
            store.delete('billing_pending',ident)
            Ledger(store).release(ident)
            return 'call:'+ident
        try:
            result=Ledger(store).settle(cfg['account'],ident,seconds(call),cfg['rate'],cfg['unit'])
            store.delete('billing_pending',ident)
            Ledger(store).release(ident)
            return result
        except ValueError as e:
            store.put('billing_pending',{'call_id':ident,'reason':str(e),'config':cfg,'time':now()},ident)
            Ledger(store).release(ident)
            return None


class SipCallLedger:
    """Persist one outgoing SIP call and optionally reserve/settle its local tariff.

    An unconfirmed termination is explicitly marked for review instead of silently
    billing an assumed end time. Duration uses a monotonic clock while connected.
    """
    def __init__(self, store, target, *, clock=None, direction="呼出", line="SIP", caller=None, sip_account=None, sip_upstream=None, sip_call_id=None):
        import time
        self.store=store;self.clock=clock or time.monotonic;self.connected_at=None
        target=str(target).strip()
        if not target or any(c in target for c in '\r\n'):raise ValueError('SIP 呼叫目标无效')
        if direction not in ('呼出','呼入'):raise ValueError('通话方向无效')
        self.call={'id':uuid.uuid4().hex,'number':target,'direction':direction,'start':now(),'line':line,'carrier':'SIP','status':'拨号中' if direction=='呼出' else '振铃中'}
        from .tariffs import select_tariff
        if caller is not None:self.call['extension']=caller
        for field,value in (('sip_account',sip_account),('sip_upstream',sip_upstream),('sip_call_id',sip_call_id)):
            if value is not None:self.call[field]=value
        cfg=select_tariff(store,line,'SIP',target) if direction=='呼出' else None
        from .core import EMERGENCY
        # Never let local accounting prevent an explicitly dialled emergency number.
        user=target.removeprefix('sip:').split('@',1)[0]
        if direction=="呼出" and cfg and user not in EMERGENCY:
            Ledger(store).reserve(cfg['account'],self.call['id'],1,cfg['rate'],cfg['unit'],config=cfg)
            self.call['billing_snapshot']=dict(cfg)
        try: self.save()
        except Exception:
            Ledger(store).release(self.call['id']);raise

    def save(self):
        self.store.put('calls',self.call,self.call['id'])

    def connected(self):
        if self.call.get('end'):raise ValueError('通话已结束')
        if self.connected_at is None:
            self.connected_at=self.clock();self.call.update(connected=now(),status='进行中');self.save()
        return dict(self.call)

    def check_credit(self):
        cfg=self.call.get('billing_snapshot')
        if cfg and self.connected_at is not None and not self.call.get('end'):
            Ledger(self.store).reserve(cfg['account'],self.call['id'],max(1,int(self.clock()-self.connected_at)+2),cfg['rate'],cfg['unit'],config=cfg,started=self.call.get('connected'))

    def finish(self,status='已结束',confirmed=True):
        if self.call.get('end'):return dict(self.call)
        self.call.update(end=now(),status=status)
        if self.connected_at is not None:self.call['duration_seconds']=max(1,int(self.clock()-self.connected_at))
        self.save()
        cfg=self.call.get('billing_snapshot');ident=self.call['id']
        if cfg and not confirmed:
            self.call['billing_review_required']=True;self.save()
            self.store.put('billing_pending',{'call_id':ident,'config':cfg,'time':now(),'reason':'SIP 结束信令未确认，请核对实际时长后结算'},ident)
            Ledger(self.store).release(ident)
        else:settle_finished(self.store,self.call)
        return dict(self.call)


def recover_interrupted(store):
    """Only at single-instance startup: release obsolete reservations, never guess fees."""
    changed=0
    with store.lock:
        calls=dict(store.all('calls'))
        holds=dict(store.all('billing_holds'))
        for ident,call in calls.items():
            cfg=call.get('billing_snapshot')
            if not call.get('end') and call.get('status') in ('拨号中','振铃中','进行中'):
                call={**call,'status':'异常中断待核对','billing_review_required':bool(cfg)}
                # Do not claim an exact end timestamp or duration after a crash.
                store.put('calls',call,ident);changed+=1
            elif not call.get('end') and call.get('status')=='异常中断待核对':
                pass  # resume interrupted recovery
            elif ident not in holds:
                continue
            if cfg and not store.get('billing_ledger','call:'+ident) and (not call.get('end') or call.get('billing_review_required')):
                if not store.get('billing_pending',ident):
                    store.put('billing_pending',{'call_id':ident,'config':cfg,'time':now(),'reason':'程序异常中断，请人工核对通话时长'},ident)
            elif cfg and call.get('end') and not call.get('billing_review_required'):
                settle_finished(store,call)
            if ident in holds:Ledger(store).release(ident)
        for ident in holds.keys()-calls.keys():Ledger(store).release(ident)
    return changed
