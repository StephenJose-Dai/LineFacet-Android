"""Prepaid fixed-duration bundles on the local ledger.
Included seconds offset the rounded billed duration, in earliest-expiry order.
Purchase/consumption records live in the ledger; holds protect concurrent calls.
Monthly recurring purchases are separately opt-in. No external payment or automatic refund.
"""
from datetime import datetime,timedelta
from decimal import Decimal
import uuid


def _date(s):return datetime.fromisoformat(s).astimezone()


def buy(store,account,name,minutes,days,price):
    from .billing import Ledger,money
    from .core import now
    name=str(name).strip();price=money(price)
    if not name or len(name)>120 or any(c in name for c in '\r\n'):raise ValueError('分钟包名称无效')
    if type(minutes) is not int or not 1<=minutes<=100000 or type(days) is not int or not 1<=days<=365 or price<0:raise ValueError('分钟包分钟数、有效天数或金额无效')
    start=_date(now());end=start+timedelta(days=days)
    return Ledger(store).post(account,-price,'分钟包购买','bundle:'+uuid.uuid4().hex,{'name':name,'seconds':minutes*60,'start':start.isoformat(),'expires':end.isoformat()})


def inventory(store,account,exclude=None):
    """Must be called under store lock; returns actual unused and held seconds."""
    entries=dict(store.all('billing_ledger'));packs={}
    for i,v in entries.items():
        if v['account']==account and v['kind']=='分钟包购买':
            d=v['details'];packs[i]={**d,'id':i,'used':0,'held':0,'price':str(-Decimal(v['amount']))}
    def add(mapping,field):
        for i,seconds in mapping.items():
            if i in packs:packs[i][field]+=int(seconds)
    for i,v in entries.items():
        if v['account']==account and v['kind']=='通话扣费':add(v.get('details',{}).get('bundle_seconds',{}),'used')
    for i,v in store.all('billing_holds'):
        if i!=exclude and v['account']==account and 'call:'+i not in entries:add(v.get('bundle_seconds',{}),'held')
    for i,v in store.all('billing_pending'):
        if i!=exclude and v.get('config',{}).get('account')==account and 'call:'+i not in entries and not store.get('billing_holds',i):add(v.get('bundle_seconds',{}),'held')
    for v in packs.values():v['remaining']=max(0,v['seconds']-v['used']-v['held'])
    return sorted(packs.values(),key=lambda v:(_date(v['expires']),v['id']))


def reserve(store,account,call_id,billed_seconds,stamp,old):
    packs=inventory(store,account,call_id)
    eligible=set(old.get('bundle_ids',[])) if old else {v['id'] for v in packs if _date(v['start'])<=_date(stamp)<_date(v['expires'])}
    allocations={};left=billed_seconds
    for v in packs:
        if v['id'] not in eligible:continue
        n=min(left,v['remaining'])
        if n:allocations[v['id']]=n;left-=n
        if not left:break
    return sorted(eligible),allocations,left


def consume(allocations,billed_seconds):
    result={};left=billed_seconds
    for ident,n in allocations.items():
        take=min(left,int(n))
        if take:result[ident]=take;left-=take
        if not left:break
    return result,left


def configure_monthly(store,account,name,minutes,price,enabled):
    from .billing import money
    name=str(name).strip();price=money(price)
    if not name or len(name)>120 or any(c in name for c in '\r\n') or type(minutes) is not int or not 1<=minutes<=100000 or price<0 or type(enabled) is not bool:raise ValueError('周期套餐参数无效')
    value={'name':name,'minutes':minutes,'price':str(price),'enabled':enabled}
    with store.lock:
        if not store.get('billing_accounts',account):raise ValueError('账户不存在')
        store.put('monthly_bundle_plan',value,account)
    return value


def ensure_monthly(store,account,stamp):
    """Current local calendar month only, one idempotent purchase per account.
    First renewal happens at a timer/dial/manual check; no back-charging.
    Existing months keep purchased terms; edits affect the next unpurchased month.
    """
    from .billing import Ledger,money
    at=_date(stamp);cycle=at.strftime('%Y-%m');ref='bundle:monthly:'+account+':'+cycle
    with store.lock:
        plan=store.get('monthly_bundle_plan',account,{})
        if not plan.get('enabled'):return None
        def status(state,error=''):
            v={'cycle':cycle,'state':state,'error':error}
            if store.get('monthly_bundle_status',account)!=v:store.put('monthly_bundle_status',v,account)
        old=store.get('billing_ledger',ref)
        if old:
            if old['account']!=account or old['kind']!='分钟包购买' or old.get('details',{}).get('cycle')!=cycle:raise ValueError('周期套餐交易编号冲突，请人工核对')
            status('active');return ref
        if any(v.get('config',{}).get('account')==account for _,v in store.all('billing_pending')):
            status('pending','存在待核对通话账单');raise ValueError('周期套餐暂缓续费：存在待核对账单')
        end=at.replace(year=at.year+int(at.month==12),month=at.month%12+1,day=1,hour=0,minute=0,second=0,microsecond=0)
        try:result=Ledger(store).post(account,-money(plan['price']),'分钟包购买',ref,{'name':plan['name'],'seconds':int(plan['minutes'])*60,'start':at.isoformat(),'expires':end.isoformat(),'cycle':cycle})
        except ValueError as exc:
            status('pending',str(exc));raise ValueError('周期套餐续费失败：'+str(exc)) from exc
        status('active');return result


def renew_due(store,stamp):
    """Called by the running application's timer; errors stay account-local."""
    with store.lock:plans=store.all('monthly_bundle_plan')
    result={}
    for account,plan in plans:
        if not plan.get('enabled'):continue
        try:result[account]={'id':ensure_monthly(store,account,stamp),'error':''}
        except ValueError as exc:result[account]={'id':None,'error':str(exc)}
    return result
