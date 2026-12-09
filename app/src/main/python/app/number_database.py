"""Public offline datasets. Download only public files, never subscriber numbers."""
import base64, hashlib, io, json, os, re, struct, tempfile, threading, time, zipfile, quopri, unicodedata
from pathlib import Path, PurePosixPath
from datetime import datetime, timedelta, time as clock_time
from urllib.request import Request, build_opener, ProxyHandler
from urllib.parse import urlparse

SOURCES={'phone_latest': 'https://raw.githubusercontent.com/hiwjd/phonedata/master/phone.dat',
         'phone': 'https://raw.githubusercontent.com/xluohome/phonedata/master/phone.dat',
         'phone_new': 'https://raw.githubusercontent.com/pangongzi/phone/master/src/data/phone.dat',
         'yellow': 'https://github.com/metowolf/vCards/releases/latest/download/archive.zip',
         'insurance_boc': 'https://www.bankofchina.com/fimarkets/fp4/202304/t20230427_22976131.html',
         'service95_history': 'https://tech.sina.com.cn/roll/2020-08-06/doc-iivhvpwx9617424.shtml'}
PHONE_KEYS=('phone_latest','phone_new','phone')
DIRECTORY_KEYS=('yellow','insurance_boc','service95_history')
DEFAULT_SOURCES=tuple(k for k in SOURCES if k!='service95_history')
SOURCE_SCHEMA=3
SOURCE_NAMES={'phone_latest':'hiwjd/phonedata（2025-11）','phone':'xluohome/phonedata','phone_new':'pangongzi/phone（2025-02）','yellow':'metowolf/vCards','insurance_boc':'中国银行 · 合作保险机构目录','service95_history':'工信部95号码历史目录（2020年，新浪转载）'}
LIMITS={key: (32 if key in PHONE_KEYS else 128)*1024**2 for key in SOURCES}
PERIOD=86400
RETRY=3600

def migrate_source_settings(settings=None):
    # Migrate prior selections once; retain explicitly empty selections.
    settings=settings or {}
    try:
        schema=int(settings.get('number_db_sources_schema',0) or 0)
    except (TypeError,ValueError,OverflowError):
        schema=0
    if schema>=SOURCE_SCHEMA:
        return {}
    selected=settings.get('number_db_sources')
    if isinstance(selected,(list,tuple)):
        original_selected=list(selected)
        selected=list(dict.fromkeys(k for k in selected if k in SOURCES))
        if original_selected and not selected:
            selected=list(DEFAULT_SOURCES)
        if selected:
            # Restore old cached phone source and enable the new insurance source once.
            for key in ('phone_latest','phone_new','insurance_boc'):
                if key not in selected:selected.append(key)
    else:
        selected=list(DEFAULT_SOURCES)
    return {'number_db_sources':selected,'number_db_sources_schema':SOURCE_SCHEMA}


def schedule_settings(settings=None):
    settings=settings or {}
    mode=settings.get('number_db_mode','daily')
    if mode not in ('daily','hourly'):mode='daily'
    def integer(key,default,maximum):
        try:return min(maximum,max(1,int(settings.get(key,default))))
        except (ValueError,TypeError,OverflowError):return default
    at=str(settings.get('number_db_time','03:00'))
    if not re.fullmatch(r'(?:[01]\d|2[0-3]):[0-5]\d',at):at='03:00'
    selected=settings.get('number_db_sources',list(DEFAULT_SOURCES))
    if not isinstance(selected,(list,tuple)):selected=list(DEFAULT_SOURCES)
    return {'mode':mode,'days':integer('number_db_days',1,365),'hours':integer('number_db_hours',24,720),
            'time':at,'sources':tuple(k for k in SOURCES if k in selected)}

def next_due(info, schedule, current, cached=True):
    """Wall-clock daily schedules use the OS local time; interval mode uses elapsed seconds."""
    checked=float(info.get('checked',0) or 0)
    attempt=float(info.get('attempt',0) or 0)
    # A clock adjustment must not postpone checks indefinitely.
    if checked>current:checked=0
    if attempt>current:attempt=0
    if not cached or not checked:due=0
    elif schedule['mode']=='hourly':due=checked+schedule['hours']*3600
    else:
        day=datetime.fromtimestamp(checked).date()+timedelta(days=schedule['days'])
        hour,minute=map(int,schedule['time'].split(':'))
        due=datetime.combine(day,clock_time(hour,minute)).timestamp()
    if info.get('error') and attempt:due=max(due,attempt+RETRY)
    return due


class PhoneData:
    def __init__(self,raw):
        self.raw=raw;self.version=raw[:4].decode('ascii')
        if len(raw)<17 or not re.fullmatch(r'\d{4}',self.version):raise ValueError('Invalid phone.dat version')
        self.offset=struct.unpack_from('<I',raw,4)[0]
        if not 8<self.offset<len(raw) or (len(raw)-self.offset)%9:raise ValueError('Invalid phone.dat index')
        # Some upstream revisions append entries out of order. Validate records,
        # build a sorted unique index, and never binary-search the untrusted order.
        total=(len(raw)-self.offset)//9; entries={}; conflicts=set();bad=0;seen={}
        for prefix,pos,kind in struct.iter_unpack('<IIB',raw[self.offset:]):
            if not 1000000<=prefix<=1999999 or not 8<=pos<self.offset:
                bad+=1;continue
            if pos not in seen:
                try:seen[pos]=self._location(pos)
                except (ValueError,UnicodeError):seen[pos]=None
            if seen[pos] is None:bad+=1;continue
            previous=entries.get(prefix)
            if previous and (seen[previous[0]],previous[1])!=(seen[pos],kind):conflicts.add(prefix)
            else:entries[prefix]=(pos,kind)
        for prefix in conflicts:entries.pop(prefix,None)
        self.skipped=bad+len(conflicts)
        if not entries or self.skipped>total*.01:raise ValueError(f'Invalid phone.dat entries: {self.skipped}/{total}')
        self.count=len(entries);self.index=b''.join(struct.pack('<IIB',prefix,*entry) for prefix,entry in sorted(entries.items()))
    def _location(self,pos):
        end=self.raw.find(b'\0',pos,self.offset)
        if end<0:raise ValueError('Invalid phone.dat record')
        parts=self.raw[pos:end].decode('utf-8').split('|')
        if len(parts)!=4 or not parts[0]:raise ValueError('Invalid phone.dat location')
        return parts
    def lookup(self,n):
        if not re.fullmatch(r'1\d{10}',n):return None
        target=int(n[:7]);lo=0;hi=self.count
        while lo<hi:
            mid=(lo+hi)//2;prefix,pos,kind=struct.unpack_from('<IIB',self.index,mid*9)
            if prefix<target:lo=mid+1
            elif prefix>target:hi=mid
            else:
                province,city,*_=self._location(pos)
                carrier={1:'中国移动',2:'中国联通',3:'中国电信',4:'中国电信',5:'中国联通',6:'中国移动',7:'中国广电',8:'中国广电'}.get(kind,'')
                return carrier,province+(city if city!=province else '')
        return None

def normalized(raw):
    n=unicodedata.normalize('NFKC',str(raw)).strip()
    if n.lower().startswith('tel:'):
        n=n[4:];n=re.sub(r';phone-context=\+86$', '',n,flags=re.I)
    n=re.sub(r'[\s()\-\u2010-\u2015]','',n)
    if n.startswith('0086'):n=n[4:]
    elif n.startswith('+86'):n=n[3:]
    return n

class YellowPagesData(dict):
    """Number -> display name map plus auditable import statistics and metadata."""
    def __init__(self, *args, stats=None, details=None, **kwargs):
        super().__init__(*args, **kwargs)
        self.stats = dict(stats or {})
        self.details = dict(details or {})


def _decode_vcard_value(value, params=()):
    """Decode vCard text encodings and the escaping defined by vCard 2.1/3.0."""
    parameter_text = ';'.join(str(x) for x in params)
    encoding = ''
    charset = 'utf-8'
    for item in params:
        key, sep, val = str(item).partition('=')
        if not sep:
            continue
        key = key.strip().upper()
        val = val.strip().strip('"')
        if key == 'ENCODING':
            encoding = val.upper()
        elif key == 'CHARSET' and val:
            charset = val
    text = str(value)
    if encoding in ('QUOTED-PRINTABLE', 'QP'):
        try:
            raw = quopri.decodestring(text.encode('ascii'))
            try:
                text = raw.decode(charset)
            except (LookupError, UnicodeError):
                text = raw.decode('utf-8', errors='replace')
        except (UnicodeError, ValueError):
            pass
    elif encoding in ('B', 'BASE64'):
        try:
            raw = base64.b64decode(re.sub(r'\s+', '', text), validate=False)
            try:
                text = raw.decode(charset)
            except (LookupError, UnicodeError):
                text = raw.decode('utf-8', errors='replace')
        except (ValueError, base64.binascii.Error):
            pass
    # vCard TEXT escaping: backslash, comma, semicolon and newline.
    text = re.sub(r'\\([nN,;\\])', lambda m: '\n' if m.group(1).lower() == 'n' else m.group(1), text)
    return text.strip()


def _vcard_unfold(text):
    """Unfold RFC-style continuation lines and quoted-printable soft breaks."""
    physical = re.split(r'\r\n|\n|\r', text)
    logical = []
    for line in physical:
        if logical and 'ENCODING=QUOTED-PRINTABLE' in logical[-1].upper() and logical[-1].endswith('='):
            logical[-1] = logical[-1][:-1] + line.lstrip()
        elif logical and line.startswith((' ', '\t')):
            logical[-1] += line[1:]
        else:
            logical.append(line)
    return logical


def _vcard_property(line):
    if ':' not in line:
        return '', (), ''
    left, value = line.split(':', 1)
    parts = left.split(';')
    prop = parts[0].rsplit('.', 1)[-1].strip().upper()
    return prop, tuple(parts[1:]), value


def _vcard_name(fields):
    # The upstream dataset marks these cards as organizations. Prefer ORG over
    # FN so a person's display label cannot hide the actual company name.
    for key in ('ORG', 'FN', 'N'):
        raw = fields.get(key)
        if not raw:
            continue
        if key in ('ORG', 'N'):
            # A semicolon in a structured ORG/N value separates components;
            # escaped semicolons remain part of the component.
            parts = re.split(r'(?<!\\);', raw)
            raw = ' '.join(x.strip() for x in parts if x.strip())
        raw = re.sub(r'\s+', ' ', raw).strip()
        if raw:
            return raw[:200]
    return ''


def parse_yellow(raw):
    """Parse the public metowolf/vCards release archive (category/*.vcf).

    The release archive is a ZIP of VCF files, not an encrypted database. This
    parser records import counts so the UI can distinguish a real import from
    a successful download or a synthetic unit test.
    """
    result = {}
    details = {}
    size = 0
    files = 0
    cards = 0
    cards_with_name = 0
    cards_with_phone = 0
    cards_without_name = 0
    cards_without_phone = 0
    malformed_cards = 0
    invalid_numbers = 0
    duplicate_numbers = 0
    conflicting_numbers = 0
    decode_errors = 0
    categories = set()
    conflicted_numbers = set()

    def read_archive(data, depth=0):
        nonlocal size, files, cards, cards_with_name, cards_with_phone
        nonlocal cards_without_name, cards_without_phone, malformed_cards
        nonlocal invalid_numbers, duplicate_numbers, conflicting_numbers, decode_errors
        if depth > 2:
            raise ValueError('Yellow pages archive nesting too deep')
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for entry in z.infolist():
                if entry.is_dir():
                    continue
                suffix = PurePosixPath(entry.filename.replace('\\', '/')).suffix.lower()
                if suffix not in ('.vcf', '.vcard', '.zip', '.txt'):
                    continue
                size += entry.file_size
                files += 1
                if size > 256 * 1024**2 or files > 30000:
                    raise ValueError('Yellow pages archive too large')
                payload = z.read(entry)
                if len(payload) != entry.file_size:
                    raise ValueError('Yellow pages entry size mismatch')
                if suffix == '.zip':
                    read_archive(payload, depth + 1)
                    continue
                if payload.startswith((b'\xff\xfe', b'\xfe\xff')):
                    content = payload.decode('utf-16')
                else:
                    try:
                        content = payload.decode('utf-8-sig')
                    except UnicodeError:
                        decode_errors += 1
                        try:
                            content = payload.decode('gb18030')
                        except UnicodeError:
                            continue
                path = PurePosixPath(entry.filename.replace('\\', '/'))
                category = path.parent.name if path.parent.name not in ('', '.') else ''
                if category:
                    categories.add(category)

                active = False
                fields = {}
                numbers = []
                for line in _vcard_unfold(content):
                    line = line.strip().lstrip('\ufeff')
                    if line.upper() == 'BEGIN:VCARD':
                        if active:
                            malformed_cards += 1
                        active = True
                        fields = {}
                        numbers = []
                        continue
                    if line.upper() == 'END:VCARD':
                        if not active:
                            continue
                        cards += 1
                        name = _vcard_name(fields)
                        valid_numbers = []
                        for value in numbers:
                            number = value
                            if number.lower().startswith('tel:'):
                                number = number[4:]
                            # URI parameters such as ext/phone-context are not
                            # part of the dialable public directory key.
                            number = number.split(';', 1)[0]
                            number = normalized(number)
                            if re.fullmatch(r'\+?\d{3,20}', number):
                                valid_numbers.append(number)
                            else:
                                invalid_numbers += 1
                        if name:
                            cards_with_name += 1
                        else:
                            cards_without_name += 1
                        if valid_numbers:
                            cards_with_phone += 1
                        else:
                            cards_without_phone += 1
                        if name:
                            for number in valid_numbers:
                                previous = result.get(number)
                                if previous is None:
                                    result[number] = name
                                    details[number] = {
                                        'name': name,
                                        'category': category,
                                        'source_file': entry.filename,
                                        'aliases': [],
                                    }
                                else:
                                    duplicate_numbers += 1
                                    if previous != name:
                                        conflicting_numbers += 1
                                        conflicted_numbers.add(number)
                                        aliases = details[number].setdefault('aliases', [])
                                        if name not in aliases:
                                            aliases.append(name)
                        active = False
                        fields = {}
                        numbers = []
                        continue
                    if not active:
                        continue
                    prop, params, value = _vcard_property(line)
                    if not prop:
                        continue
                    if prop in ('FN', 'N', 'ORG'):
                        decoded = _decode_vcard_value(value, params)
                        if decoded and prop not in fields:
                            fields[prop] = decoded
                    elif prop == 'TEL':
                        decoded = _decode_vcard_value(value, params)
                        if decoded:
                            numbers.append(decoded)
                if active:
                    malformed_cards += 1

    read_archive(raw)
    # A number assigned to multiple different organizations is ambiguous. Do
    # not show a possibly wrong company name on an incoming-call screen.
    for number in conflicted_numbers:
        result.pop(number, None)
        if number in details:
            details[number]['ambiguous'] = True
    stats = {
        'files': files,
        'cards': cards,
        'cards_with_name': cards_with_name,
        'cards_with_phone': cards_with_phone,
        'cards_without_name': cards_without_name,
        'cards_without_phone': cards_without_phone,
        'malformed_cards': malformed_cards,
        'invalid_numbers': invalid_numbers,
        'duplicate_numbers': duplicate_numbers,
        'conflicting_numbers': conflicting_numbers,
        'decode_errors': decode_errors,
        'number_count': len(result),
        'unique_numbers_seen': len(details),
        'ambiguous_number_count': len(conflicted_numbers),
        'category_count': len(categories),
        'categories': sorted(categories),
    }
    if not result:
        raise ValueError(
            'No valid vCard telephone entries '
            f'(files={files}, cards={cards}, invalid_numbers={invalid_numbers}, decode_errors={decode_errors})'
        )
    return YellowPagesData(result, stats=stats, details=details)


_lock=threading.RLock()
_phones={}
_yellow={}
_directories={}

def phone_lookup(n):
    with _lock:phones=sorted(_phones.values(),key=lambda p:(p.version,p.count),reverse=True)
    number=normalized(n);partial=None
    for phone in phones:
        entry=phone.lookup(number)
        if entry and entry[0]:return entry
        if entry and partial is None:partial=entry
    return partial

def yellow_lookup_detail(n):
    number=normalized(n)
    with _lock:
        # Existing vCards entries are the primary directory; supplementary
        # records never replace a primary hit. Conflicts within a source are
        # not converted to a single name, and the historical source is labeled.
        for key in DIRECTORY_KEYS:
            dataset=_yellow if key=='yellow' else _directories.get(key,{})
            detail=getattr(dataset,'details',{}).get(number)
            if detail and detail.get('ambiguous'):
                return None
            name=dataset.get(number)
            if name:
                result=dict(detail or {'name':name})
                result.update(source=SOURCE_NAMES[key], source_key=key,
                              source_url=SOURCES[key], historical=key=='service95_history')
                return result
    return None

def yellow_lookup(n):
    entry=yellow_lookup_detail(n)
    return entry['name'] if entry else ''

def _activate(key,value):
    global _yellow
    with _lock:
        if key in PHONE_KEYS:
            if value is None:_phones.pop(key,None)
            else:_phones[key]=value
        elif key=='yellow':_yellow=value
        else:
            if not value:_directories.pop(key,None)
            else:_directories[key]=value


def atomic_write(path,data):
    fd,temp=tempfile.mkstemp(dir=path.parent,prefix='.update-')
    try:
        with os.fdopen(fd,'wb') as f:f.write(data);f.flush();os.fsync(f.fileno())
        os.replace(temp,path)
    finally:
        if os.path.exists(temp):os.unlink(temp)


def proxy_settings(settings=None):
    settings=settings or {}
    mode=settings.get('number_db_proxy_mode','system')
    if mode not in ('system','direct','manual'):raise ValueError('Invalid proxy mode')
    address=str(settings.get('number_db_proxy_url','')).strip()
    if mode=='manual':
        try:
            u=urlparse(address)
            if u.scheme not in ('http','https','socks4','socks4a','socks5','socks5h') or not u.hostname or not u.port or u.username or u.password or u.path not in ('','/') or u.query or u.fragment or any(c.isspace() for c in address):raise ValueError()
        except (ValueError,TypeError):raise ValueError('Expected HTTP/HTTPS/SOCKS proxy URL: scheme://host:port') from None
    return mode,address



class _ProxyResponse:
    def __init__(self,response,url):self.response=response;self.url=url;self.headers=response.headers
    def geturl(self):return self.url
    def read(self,size):
        try:return self.response.read(size,decode_content=False)
        except Exception as exc:raise OSError('Proxy read failed: '+type(exc).__name__) from exc
    def __enter__(self):return self
    def __exit__(self,*exc):self.response.close();self.response.release_conn()


def allowed_download_url(value):
    u=urlparse(value)
    return u.scheme=='https' and not u.username and not u.password and u.port in (None,443) and (u.hostname in ('github.com','raw.githubusercontent.com','www.bankofchina.com','www.boc.cn','tech.sina.com.cn') or (u.hostname or '').endswith('.githubusercontent.com'))


def extended_proxy_opener(address):
    # urllib3 supports TLS-to-proxy plus TLS-to-origin; PySocks handles SOCKS.
    # An explicit manager does not consult NO_PROXY or silently bypass it.
    import ssl
    from urllib.parse import urljoin
    from urllib.error import HTTPError
    try:
        import urllib3
        if urlparse(address).scheme.startswith('socks'):
            from urllib3.contrib.socks import SOCKSProxyManager
            manager=SOCKSProxyManager(address,ssl_context=ssl.create_default_context())
        else:
            manager=urllib3.ProxyManager(address,ssl_context=ssl.create_default_context(),proxy_ssl_context=ssl.create_default_context())
    except ImportError as exc:raise RuntimeError('Install urllib3[socks] to enable HTTPS/SOCKS proxy') from exc
    class Opener:
        def open(self,request,timeout):
            url=request.full_url
            headers=dict(request.header_items())
            for _ in range(6):
                if not allowed_download_url(url):raise ValueError('Unexpected download host')
                try:r=manager.request('GET',url,headers=headers,preload_content=False,decode_content=False,redirect=False,retries=False,timeout=urllib3.Timeout(connect=timeout,read=timeout))
                except urllib3.exceptions.HTTPError as exc:raise OSError('Proxy connection failed: '+type(exc).__name__) from exc
                if r.status in (301,302,303,307,308):
                    location=r.headers.get('Location');r.close();r.release_conn()
                    if not location:raise OSError('Missing redirect location')
                    url=urljoin(url,location);continue
                if r.status!=200:
                    code=r.status;rh=r.headers;r.close();r.release_conn();raise HTTPError(url,code,str(code),rh,None)
                return _ProxyResponse(r,url)
            raise OSError('Too many database redirects')
    return Opener()

def download(key,etag='',settings=None,progress=None):
    from urllib.error import HTTPError
    headers={'User-Agent':'NexusLink-number-database/1','Accept-Encoding':'identity'}
    if etag:headers['If-None-Match']=etag
    mode,address=proxy_settings(settings)
    proxies=None if mode=='system' else {} if mode=='direct' else {'http':address,'https':address}
    # Manual mode is explicit, so environment NO_PROXY cannot silently bypass it.
    class ManualProxy(ProxyHandler):
        def proxy_open(self,req,proxy,type):
            req.set_proxy(urlparse(proxy).netloc,'http')
            return None
    opener=extended_proxy_opener(address) if mode=='manual' and urlparse(address).scheme!='http' else build_opener(ManualProxy(proxies) if mode=='manual' else ProxyHandler(proxies))
    # Bounded reads, per-read timeout and a whole-attempt deadline. Retry network
    # failures only; never bypass a deliberately configured proxy.
    from urllib.error import URLError
    import http.client
    for attempt in range(2):
        deadline=time.monotonic()+300
        try:
            with opener.open(Request(SOURCES[key],headers=headers),timeout=45) as r:
                url=urlparse(r.geturl())
                if not allowed_download_url(r.geturl()):raise ValueError('Unexpected download host')
                total=int(r.headers.get('Content-Length') or 0)
                if total<0 or total>LIMITS[key]:raise ValueError('Database download too large')
                chunks=bytearray();last=0.0
                while True:
                    if time.monotonic()>deadline:raise TimeoutError('Database download deadline exceeded')
                    chunk=r.read1(65536) if hasattr(r,'read1') else r.read(65536)
                    if not chunk:break
                    chunks.extend(chunk)
                    if len(chunks)>LIMITS[key]:raise ValueError('Database download too large')
                    if progress and time.monotonic()-last>=.25:
                        progress(key,('download',len(chunks),total));last=time.monotonic()
                if total and len(chunks)!=total:raise OSError('Incomplete database download')
                if progress:progress(key,'validating')
                return bytes(chunks),r.headers.get('ETag','')
        except HTTPError as exc:
            if exc.code==304:return None,etag
            if exc.code not in (408,429,500,502,503,504) or attempt:raise
        except (OSError,URLError,http.client.HTTPException):
            if attempt:raise
        if progress:progress(key,'retrying')
        time.sleep(2)


class NumberDatabase:
    def __init__(self,root):
        self.root=Path(root)/'number_database';self.root.mkdir(parents=True,exist_ok=True)
        self.meta_path=self.root/'status.json';self.lock=threading.Lock();self.load_lock=threading.Lock();self.thread=None;self.loaded=False
        try:self.status=json.loads(self.meta_path.read_text(encoding='utf-8'))
        except (OSError,ValueError):self.status={}
        if not isinstance(self.status,dict):self.status={}
        # Disk validation occurs in the background even on first launch.
    def path(self,key):return self.root/({'phone_latest':'phone-hiwjd.dat','phone':'phone.dat','phone_new':'phone-pangongzi.dat','yellow':'archive.zip','insurance_boc':'insurance-boc.html','service95_history':'service95-history.html'}[key])
    @staticmethod
    def parse(key,raw):
        if key in PHONE_KEYS:return PhoneData(raw)
        if key=='yellow':return parse_yellow(raw)
        from .public_directory import parse_public_directory
        return parse_public_directory(key,raw)
    def load(self):
        with self.load_lock:
            if self.loaded:return
            for key in SOURCES:
                try:
                    raw=self.path(key).read_bytes();value=self.parse(key,raw);_activate(key,value)
                    info=self.status.setdefault(key,{})
                    if info.get('sha256')!=hashlib.sha256(raw).hexdigest():info.pop('etag',None)
                    extra={} if key in PHONE_KEYS else getattr(value,'stats',{})
                    info.update(count=value.count if key in PHONE_KEYS else len(value),version=value.version if key in PHONE_KEYS else info.get('version',''),sha256=hashlib.sha256(raw).hexdigest(),error='',**extra)
                except FileNotFoundError:
                    old=self.status.get(key,{})
                    self.status[key]={k:v for k,v in old.items() if k in ('attempt','error')}
                    _activate(key,None if key in PHONE_KEYS else {})
                except (OSError,ValueError,zipfile.BadZipFile) as exc:
                    old=self.status.get(key,{})
                    self.status[key]={**old,'count':0,'error':type(exc).__name__+': '+str(exc)[:200]}
                    _activate(key,None if key in PHONE_KEYS else {})
            self.loaded=True
    def snapshot(self):return {k:dict(v) for k,v in dict(self.status).items() if isinstance(v,dict)}
    def refresh(self,force=False,enabled=True,fetch=download,settings=None,clock=time.time,progress=None):
        if not self.loaded:self.load();self.loaded=True
        schedule=schedule_settings(settings)
        if not enabled:return self.snapshot()
        for key in schedule['sources']:
            now=clock();old=dict(self.status.get(key,{}))
            if not force and now<next_due(old,schedule,now,self.path(key).exists()):continue
            if progress:progress(key,'running')
            raw=None
            try:
                etag_in=old.get('etag','') if self.path(key).exists() and old.get('count',0) and not force else ''
                if fetch is download:raw,etag=fetch(key,etag_in,settings=settings,progress=progress)
                else:raw,etag=fetch(key,etag_in)
                if raw is None:
                    if not self.path(key).exists() or not old.get('count'):raise ValueError('No valid cached database')
                    info={**old,'checked':now,'attempt':now,'error':''}
                else:
                    value=self.parse(key,raw);sha=hashlib.sha256(raw).hexdigest()
                    count=value.count if key in PHONE_KEYS else len(value)
                    if count<(100000 if key in PHONE_KEYS else 20) or count<old.get('count',0)*.5:raise ValueError('Unexpectedly incomplete database')
                    if key in PHONE_KEYS and old.get('version') and value.version<old['version']:raise ValueError('Database version rollback')
                    if sha!=old.get('sha256') or not self.path(key).exists():atomic_write(self.path(key),raw)
                    _activate(key,value)
                    extra={} if key in PHONE_KEYS else getattr(value,'stats',{})
                    info={**old,'count':count,'sha256':sha,'etag':etag,'checked':now,'attempt':now,'error':'','version':value.version if key in PHONE_KEYS else etag,'updated':now if sha!=old.get('sha256') else old.get('updated',now),**extra}
                self.status[key]=info
                try:self.path(key).with_suffix(self.path(key).suffix+'.rejected').unlink(missing_ok=True)
                except OSError:pass
            except Exception as exc:
                self.status[key]={**old,'attempt':now,'error':type(exc).__name__+': '+str(exc)[:200]}
                if raw is not None and 0<len(raw)<=LIMITS[key]:
                    try:atomic_write(self.path(key).with_suffix(self.path(key).suffix+'.rejected'),raw)
                    except OSError:pass
            atomic_write(self.meta_path,json.dumps(self.status,ensure_ascii=False).encode('utf-8'))
            if progress:progress(key,'failed' if self.status[key].get('error') else 'done')
        return self.snapshot()
    def start(self,callback,force=False,enabled=True,settings=None,progress=None):
        with self.lock:
            if self.thread and self.thread.is_alive():return False
            if self.loaded and not force:
                current=time.time();schedule=schedule_settings(settings)
                if not enabled or not any(current>=next_due(self.status.get(k,{}),schedule,current,self.path(k).exists()) for k in schedule['sources']):return False
            def run():
                try:callback(self.refresh(force,enabled,settings=settings,progress=progress))
                except Exception as exc:callback({'error':{'error':str(exc)}})
            self.thread=threading.Thread(target=run,daemon=True,name='number-database');self.thread.start();return True
