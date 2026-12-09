"""Statistics from saved local records; unknown costs remain unknown."""
from datetime import datetime, date, timedelta
from decimal import Decimal
import csv


def record_cost(store, call_id, value):
    from .billing import money
    amount=money(value)
    if amount<0: raise ValueError("成本不能为负数")
    with store.lock:
        if not store.get("calls",call_id): raise ValueError("通话不存在")
        store.put("call_cost",{"amount":str(amount),"source":"人工核对"},call_id)


def seconds(row):
    if not row.get('connected') or not row.get('end'): return 0
    if type(row.get('duration_seconds')) is int:return max(0,row['duration_seconds'])
    try:
        return max(0, int((datetime.fromisoformat(row['end'])-datetime.fromisoformat(row['connected'])).total_seconds()))
    except (ValueError, TypeError): return 0


def report(store, start, end, line='', direction='', account='', carrier=''):
    start=date.fromisoformat(start).isoformat();end=date.fromisoformat(end).isoformat()
    if start > end: raise ValueError('开始日期不得晚于结束日期')
    def matches(row, field):
        day = str(row.get(field,''))[:10]
        return start <= day <= end and (not line or row.get('line')==line)
    with store.lock:
        calls=[(i,v) for i,v in store.all('calls') if not v.get('quota_query') and matches(v,'start') and (not direction or v.get('direction')==direction)]
        ledger=dict(store.all('billing_ledger'))
        def owner(i,v):return ledger.get('call:'+i,{}).get('account') or (v.get('billing_snapshot') or {}).get('account','')
        calls=[(i,v) for i,v in calls if (not account or owner(i,v)==account) and (not carrier or (v.get('carrier') or '未知运营商')==carrier)]
        ids={i for i,_ in calls}
        messages=[v for _,v in store.all('messages') if matches(v,'time')]
        charges={i[5:]:-Decimal(v['amount']) for i,v in ledger.items() if i.startswith('call:') and i[5:] in ids and v['kind']=='通话扣费'}
        costs={i:Decimal(v['amount']) for i,v in store.all('call_cost') if i in ids}
    package_revenue=sum((-Decimal(v['amount']) for v in ledger.values() if v['kind']=='分钟包购买' and start<=str(v.get('time',''))[:10]<=end and (not account or v['account']==account)),Decimal('0.00'))
    matched=set(charges)&set(costs)
    rows=[{'id':i,'account':owner(i,v),'carrier':v.get('carrier') or '未知运营商','number':v.get('number',''),'direction':v.get('direction',''),'line':v.get('line',''),'start':v.get('start',''),'end':v.get('end',''),'status':v.get('status',''),'connected':bool(v.get('connected')),'seconds':seconds(v),'charge':str(charges[i]) if i in charges else '', 'cost':str(costs[i]) if i in costs else '', 'profit':str(charges[i]-costs[i]) if i in matched else '', 'tariff':(v.get('billing_snapshot') or {}).get('tariff_name',''), 'tariff_rate':(v.get('billing_snapshot') or {}).get('rate',''), 'tariff_override':ledger.get('call:'+i,{}).get('details',{}).get('tariff_override',False)} for i,v in calls]
    for r in rows:
        d=ledger.get('call:'+r['id'],{}).get('details',{})
        r['bundle_seconds']=sum(d.get('bundle_seconds',{}).values())
        r['tariff_segments']=len(d.get('tariff_segments',[]))
    return {'rows':rows,'package_revenue':str(package_revenue),'calls':len(rows),'connected':sum(bool(v.get('connected')) for _,v in calls),'missed':sum(v.get('direction')=='呼入' and v.get('status')=='未接通' for _,v in calls),'seconds':sum(r['seconds'] for r in rows),'messages':len(messages),'charges':str(sum(charges.values(),Decimal('0.00'))),'known_cost':str(sum(costs.values(),Decimal('0.00'))),'matched_profit':str(sum((charges[i]-costs[i] for i in matched),Decimal('0.00'))),'matched_count':len(matched),'unsettled':sum(i not in charges and bool(v.get('connected')) and bool(v.get('billing_snapshot')) for i,v in calls)}


def export_csv(path, rows, *, language="zh-CN"):
    from .i18n import translate
    fields=['id','number','direction','line','account','carrier','start','end','status','seconds','charge','cost','profit','tariff','tariff_rate','tariff_override','bundle_seconds','tariff_segments']
    from .csv_export import write_csv
    headers=['通话编号','号码','方向','线路','计费账户','运营商','开始','结束','状态','通话秒数','本地扣费（元）','已登记成本（元）','已匹配利润（元）','拨号时资费规则','拨号时费率（元/分钟）','结算是否调整规则费率','分钟包抵扣秒数','分段计价段数']
    write_csv(path,[translate(language,h) for h in headers],([translate(language,str(r.get(k,''))) if k in ('direction','status','carrier') else r.get(k,'') for k in fields] for r in rows))


def aggregates(rows,start,end):
    """Full selected range, grouped daily counts, weekday/hour heat map, and per-line totals."""
    lo=date.fromisoformat(start);hi=date.fromisoformat(end)
    if hi<lo:raise ValueError('日期范围错误')
    days={};lines={};heat=[[0]*24 for _ in range(7)]
    for r in rows:
        try:dt=datetime.fromisoformat(r['start'])
        except (ValueError,TypeError):continue
        if not lo<=dt.date()<=hi:continue
        bucket=days.setdefault(dt.date().isoformat(),[0,0,0])
        if r['direction']=='呼出':bucket[0]+=1
        elif r['connected']:bucket[1]+=1
        else:bucket[2]+=1
        heat[dt.weekday()][dt.hour]+=1
        line=lines.setdefault(r['line'],{'calls':0,'connected':0,'seconds':0,'charges':Decimal('0')})
        line['calls']+=1;line['connected']+=int(r['connected']);line['seconds']+=r['seconds'];line['charges']+=Decimal(r['charge'] or '0')
    # Display at most 31 buckets, covering the full period (weekly/monthly sized bins for long ranges).
    span=(hi-lo).days+1; step=max(1,(span+30)//31); series=[]
    for offset in range(0,span,step):
        first=lo+timedelta(days=offset);last=first+timedelta(days=min(step-1,(hi-first).days));values=[0,0,0]
        for day,counts in days.items():
            if first.isoformat()<=day<=last.isoformat():values=[a+b for a,b in zip(values,counts)]
        series.append((first.strftime('%m/%d'),values))
    return {'series':series,'heat':heat,'lines':lines}


def live_overview(store, server=None, devices=(), sip_client_active=False):
    """Local instance only; no inferred remote counts or unknown traffic values."""
    from .billing import Ledger
    with store.lock:
        quotas=[]
        seen=set()
        for port,row in store.all('traffic'):
            if port=='SIP':continue
            binding=store.get('traffic_sms_binding',port,{})
            sim=binding.get('sim')
            if sim:
                if sim in seen:continue
                seen.add(sim);row=store.get('traffic_sms_quota',sim,row)
            sync=store.get('traffic_sms_status',binding.get('sim'),{}) if binding.get('sim') else store.get('traffic_sync',port,{})
            quotas.append({'line':port,'total':row['total'],'used':row['used'],
                'remaining':max(0,row['total']-row['used']), 'source':row.get('source','未知'),
                'time':row.get('time',''),'error':sync.get('error','')})
        accounts=[{'name':v['name'],'mode':v.get('mode','prepaid'),
            'balance':str(Ledger(store).balance(i)),'available':str(Ledger(store).available(i))}
            for i,v in store.all('billing_accounts')]
        pending=len(store.all('billing_pending'))
    snap=server or {}
    return {'server_running':server is not None,'bindings':list(snap.get('bindings',[])),
            'sessions':list(snap.get('calls',[])), 'pools':list(snap.get('pools',[])),
            'stats':dict(snap.get('stats',{})), 'devices':list(devices),
            'sip_client_active':bool(sip_client_active),'traffic':quotas,'accounts':accounts,'pending':pending}
