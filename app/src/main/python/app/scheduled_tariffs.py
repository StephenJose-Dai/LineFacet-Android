"""Opt-in fixed-offset local-clock segment billing, frozen rules at dial time.
Each consecutive applicable tariff segment rounds up independently to its unit;
pack seconds are applied chronologically to rounded billed time. Sum once,
then round currency to cents. No future rule edits can alter an active call.
"""
from datetime import datetime,timedelta
from decimal import Decimal
from .tariffs import matching_at


def segments(config,seconds,started=None):
    if type(seconds) is not int or seconds<0 or seconds>366*86400:raise ValueError('分段计费支持0至366天通话')
    schedule=config['schedule'];base=schedule['base'];rules=schedule['rules']
    at=datetime.fromisoformat(started or schedule['dial_at']).replace(microsecond=0)
    # Aware timestamps use the fixed offset captured at connect/dial. Deliberate
    # policy: a machine timezone change cannot change an ongoing call's rates.
    end=at+timedelta(seconds=seconds)
    boundaries={0,24*60}
    for _,r in rules:
        for k in ('start','end'):
            h,m=map(int,r[k].split(':'));boundaries.add(h*60+m)
    boundaries=sorted(boundaries);result=[]
    while at<end:
        minute=at.hour*60+at.minute
        next_min=next(b for b in boundaries if b>minute)
        midnight=at.replace(hour=0,minute=0,second=0,microsecond=0)
        stop=min(end,midnight+timedelta(minutes=next_min));duration=int((stop-at).total_seconds())
        if duration<=0:raise ValueError('分段计费时刻无效')
        cfg=matching_at(base,rules,at.strftime('%H:%M'))
        key=(cfg['rate'],cfg['unit'],cfg.get('tariff_id',''),tuple(x['id'] for x in cfg.get('stacked_discounts',[])))
        if result and result[-1]['key']==key:result[-1]['seconds']+=duration
        else:result.append({'key':key,'start':at.isoformat(),'seconds':duration,'rate':cfg['rate'],'unit':cfg['unit'],'tariff':cfg.get('tariff_name','线路默认费率'),'tariff_id':cfg.get('tariff_id',''),'stacked_discounts':cfg.get('stacked_discounts',[])})
        at=stop
    for v in result:
        v.pop('key');v['billed_seconds']=((v['seconds']+v['unit']-1)//v['unit'])*v['unit']
    return result


def price(parts,covered=0):
    from .billing import money
    rows=[];total=Decimal(0)
    for p in parts:
        free=min(covered,p['billed_seconds']);covered-=free
        amount=Decimal(p['rate'])*(p['billed_seconds']-free)/60;total+=amount
        rows.append({**p,'bundle_seconds':free,'unrounded_amount':str(amount)})
    return money(total),rows
