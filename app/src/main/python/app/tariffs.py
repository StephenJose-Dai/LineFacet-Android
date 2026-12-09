"""Deterministic, dial-time tariff selection for explicitly billed lines."""
from datetime import datetime
from decimal import Decimal, InvalidOperation
import re
from .billing import quote


def validate_rule(value):
    rule = dict(value)
    for key in ('name','line','carrier','prefix','stack_group'):
        rule[key] = str(rule.get(key,'')).strip()
        if len(rule[key]) > 120 or any(c in rule[key] for c in '\r\n'):
            raise ValueError('资费规则字段无效')
    if not rule['name']: raise ValueError('规则名称不能为空')
    if rule['prefix'] and not re.fullmatch(r'\+?[0-9]{1,25}',rule['prefix']):
        raise ValueError('号码前缀必须是数字，可带 +')
    try:
        rate = Decimal(str(rule['rate']))
        discount = Decimal(str(rule.get('discount',100)))
        unit = int(str(rule['unit']))
        priority = int(str(rule.get('priority',0)))
    except (InvalidOperation, ValueError, KeyError, TypeError) as exc:
        raise ValueError('费率、折扣、单位或优先级无效') from exc
    if not discount.is_finite() or not 0 <= discount <= 100 or not -10000 <= priority <= 10000:
        raise ValueError('折扣须为0至100%，优先级须在±10000内')
    quote(0,rate,unit)
    # Bound stored precision and prevent pathological decimal exponents.
    if rate.as_tuple().exponent < -6 or discount.as_tuple().exponent < -4:
        raise ValueError('费率最多6位小数，折扣最多4位小数')
    for key in ('start','end'):
        rule[key] = str(rule.get(key,'00:00'))
        if not re.fullmatch(r'(?:[01][0-9]|2[0-3]):[0-5][0-9]',rule[key]):
            raise ValueError('时段须使用 HH:MM 格式')
    rule.update(rate=str(rate),discount=str(discount),unit=unit,priority=priority)
    if type(rule.get('enabled',True)) is not bool: raise ValueError('启用状态无效')
    rule['enabled']=rule.get('enabled',True)
    return {k:rule[k] for k in ('name','line','carrier','prefix','rate','discount','unit','priority','start','end','enabled','stack_group')}


def save_rule(store,value,ident=None):
    return store.put('tariff_rules',validate_rule(value),ident)


def _priority(x):
    i,r=x
    return (-r['priority'],-len(r['prefix']),-bool(r['line']),-bool(r['carrier']),i)


def matching_at(base, rules, hm):
    matches=[]
    for ident,r in rules:
        a,b=r['start'],r['end']
        if a!=b and not (a<=hm<b if a<b else hm>=a or hm<b):continue
        matches.append((ident,r))
    if not matches:return dict(base)
    base_matches=[x for x in matches if not x[1]['stack_group']]
    if not base_matches: ident,r=None,dict(name='线路默认费率',rate=base['rate'],unit=base['unit'],discount='100')
    else: ident,r=min(base_matches,key=_priority)
    effective=Decimal(r['rate'])*Decimal(r['discount'])/100
    groups={}
    for i,extra in sorted(matches,key=_priority):
        if extra['stack_group']:groups.setdefault(extra['stack_group'],(i,extra))
    applied=[]
    for group,(i,extra) in sorted(groups.items()):
        effective*=Decimal(extra['discount'])/100
        applied.append({'id':i,'name':extra['name'],'group':group,'discount':extra['discount']})
    return {**base,'stacked_discounts':applied,'rate':str(effective),'unit':r['unit'],'tariff_id':ident or 'line:'+base.get('line',''),'tariff_name':r['name'],'base_rate':r['rate'],'discount':r['discount']}


def select_tariff(store,line,carrier,target,at=None):
    """Snapshot applicable rules, including future time bands only for opted-in lines."""
    from .core import EMERGENCY
    user=str(target).strip().removeprefix('sip:').removeprefix('sips:').split('@',1)[0]
    if user in EMERGENCY:return None
    at=at or datetime.now().astimezone()
    with store.lock:
        base=store.get('billing_line',line)
        if not base:return None
        rules=[]
        for ident,raw in store.all('tariff_rules'):
            r=validate_rule(raw)
            if not r['enabled'] or (r['line'] and r['line']!=line) or (r['carrier'] and r['carrier']!=carrier) or not user.startswith(r['prefix']):continue
            rules.append((ident,r))
        current=matching_at({**base,'line':line},rules,at.strftime('%H:%M'))
        if current.get('tariff_id') or base.get('segmented'):
            current['tariff_at']=at.isoformat()
        if base.get('segmented'):
            current['schedule']={'base':{**base,'line':line},'rules':rules,'dial_at':at.isoformat()}
        return current
