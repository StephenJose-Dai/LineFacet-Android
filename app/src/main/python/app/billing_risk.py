"""Opt-in account risk limits, applied to actual credit reservations.

Limits use local calendar days/months of ledger posting; all outstanding holds
are counted conservatively in both periods. Frequency counts admitted attempts,
including unsuccessful calls, not subsequent reservations for the same call.
"""
from datetime import datetime, timedelta
from decimal import Decimal


def configure(store, account, daily='', monthly='', single='', hourly=''):
    from .billing import money
    def amount(v):
        if v is None or str(v).strip()=='': return None
        n=money(v)
        if n<0: raise ValueError('消费限额不能为负数')
        return str(n)
    def count(v):
        if v is None or str(v).strip()=='': return None
        n=int(str(v))
        if not 1<=n<=100000: raise ValueError('每小时呼叫次数须为1至100000')
        return n
    policy={'daily':amount(daily),'monthly':amount(monthly),'single':amount(single),'hourly':count(hourly)}
    with store.lock:
        if store.get('billing_accounts',account) is None: raise ValueError('账户不存在')
        store.put('billing_risk',policy,account)
    return policy


def _date(value):
    try:return datetime.fromisoformat(value).astimezone()
    except (ValueError,TypeError,OverflowError) as e:raise ValueError('计费历史时间无效，请核对数据') from e


def usage(store, account, stamp, exclude=None, *, monetary=True, frequency=True):
    current=_date(stamp)
    daily=monthly=held=Decimal('0'); attempts=0
    with store.lock:
        if monetary:
            for _,row in store.all('billing_ledger'):
                if row['account']!=account or row['kind']!='通话扣费':continue
                when=_date(row['time']);charge=-Decimal(row['amount'])
                if (when.year,when.month)==(current.year,current.month):
                    monthly+=charge
                    if when.date()==current.date():daily+=charge
            held=sum((Decimal(row['amount']) for i,row in store.all('billing_holds') if i!=exclude and row['account']==account),Decimal('0'))
        if frequency:
            cutoff=current-timedelta(hours=1)
            for ident,row in store.all('billing_attempts'):
                if ident!=exclude and row['account']==account and _date(row['time'])>cutoff:attempts+=1
    return {'daily':daily,'monthly':monthly,'held':held,'hourly':attempts}


def admit(store,account,call_id,amount,stamp,existing):
    """Called inside the ledger lock, before making the reservation durable."""
    policy=store.get('billing_risk',account,{})
    attempt=store.get('billing_attempts',call_id)
    if attempt and attempt['account']!=account:raise ValueError('呼叫尝试账户冲突')
    if policy.get('single') is not None and amount>Decimal(policy['single']):raise ValueError('超出单次通话消费限额')
    money_limits=any(policy.get(k) is not None for k in ('daily','monthly'))
    frequency_limit=not existing and not attempt and policy.get('hourly') is not None
    if money_limits or frequency_limit:
        u=usage(store,account,stamp,call_id,monetary=money_limits,frequency=frequency_limit)
        for key,label in [('daily','每日'),('monthly','每月')]:
            if policy.get(key) is not None and u[key]+u['held']+amount>Decimal(policy[key]):raise ValueError('超出'+label+'消费限额（含预留）')
        if frequency_limit and u['hourly']>=policy['hourly']:raise ValueError('超出最近一小时呼叫频率限制')
    # Record first admission once, before storing the hold. A crash in between
    # may consume an attempt, but cannot allow an extra dial through the cap.
    if not attempt:store.put('billing_attempts',{'account':account,'time':stamp},call_id)
