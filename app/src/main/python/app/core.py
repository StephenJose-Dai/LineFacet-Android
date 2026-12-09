import re, math, time, secrets, csv
from decimal import Decimal, ROUND_HALF_UP
from datetime import datetime
from .version import VERSION
EMERGENCY=frozenset(['110','119','120','122'])
def now():return datetime.now().astimezone().isoformat(timespec='seconds')
def display_time(value):
    if not value:return ''
    try:
        dt=datetime.fromisoformat(str(value))
        if dt.tzinfo is not None:dt=dt.astimezone()
        return dt.strftime('%Y-%m-%d %H:%M:%S')
    except (ValueError,TypeError):return str(value)
def number(s):
    s=re.sub(r'[ ()-]','',s)
    if not re.fullmatch(r'\+?[0-9]{1,25}',s):raise ValueError('号码格式不正确')
    return s
def allowed(n,mode,black,white,contacts=()):
    if mode=='all':return False
    if mode=='off':return True
    if n in white:return True
    if n in black:return False
    if mode=='white':return False
    if mode=='contacts':return n in contacts
    return True
def strong_password():return secrets.token_urlsafe(24)
def fee(seconds,rate,unit=60):
    if seconds<0 or unit<=0 or Decimal(str(rate))<0:raise ValueError('计费参数无效')
    return (Decimal(math.ceil(seconds/unit)*unit)*Decimal(str(rate))/60).quantize(Decimal('0.01'),rounding=ROUND_HALF_UP)
def parse_clcc(s):
    a=next(csv.reader([s.split(':',1)[1].strip()])); return {'index':int(a[0]),'direction':'呼入' if a[1]=='1' else '呼出','state':int(a[2]),'number':a[5] if len(a)>5 else ''}
def identify(n,body,contacts,rules):
    from .number_carrier import recognized_name
    name=recognized_name(n,contacts,rules)
    if name:return name
    m=re.search(r'【([^】]{1,30})】',body)
    return m[1] if m else n
