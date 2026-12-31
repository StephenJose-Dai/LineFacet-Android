"""Server-mixed conferences (Linefacet V26.12.300600+) and the minimum client version (V26.12.292000+).

Pure parsing/formatting only, so it can be unit-tested without sockets:
  * the server mixes audio and composes the video grid; the client keeps one ordinary call;
  * only the server's own extensions can take part, never outside numbers.
"""
import json
import re
from urllib.parse import unquote

ROSTER_TYPE = 'application/vnd.linefacet.conference+json'
STATES = ('calling', 'ringing', 'joined', 'left', 'removed', 'busy', 'declined', 'noanswer', 'offline', 'failed')
_ID = re.compile(r'[A-Za-z0-9._-]{1,64}')
# An extension: digits only, as the server's own numbering. Outside numbers (mobile/landline) are longer
# and are refused by the server anyway; the client checks first so nothing is dialled out.
_EXT = re.compile(r'[0-9]{2,8}')


def _fields(value):
    out = {}
    for part in str(value or '').split(';'):
        part = part.strip()
        if '=' in part:
            k, v = part.split('=', 1)
            out[k.strip().lower()] = v.strip()
        elif part:
            out[part.lower()] = ''
    return out


def parse_caps(header):
    """REGISTER 200 `X-LineFacet-Conference: video=1[;max=20]`. None = no conference (hide the buttons).
    max is only present when the admin set a limit (it includes the organiser); None means unlimited."""
    if header is None or not str(header).strip():
        return None
    f = _fields(header)
    limit = None
    if f.get('max', '').isdigit() and int(f['max']) >= 2:
        limit = int(f['max'])
    return {'video': f.get('video', '1') != '0', 'max': limit}


def parse_header(header):
    """`id=meet-1a2b3c4d;owner=1201;members=1201,1202` on the 200 / incoming INVITE. None when absent."""
    f = _fields(header)
    cid = f.get('id', '')
    if not _ID.fullmatch(cid):
        return None
    members = [m.strip() for m in f.get('members', '').split(',') if m.strip()]
    return {'id': cid, 'owner': f.get('owner', ''), 'room': '',
            'members': [{'number': m, 'state': '', 'muted': False, 'video': False} for m in members]}


def parse_roster(body):
    """Member-list MESSAGE body. Always a full list; unknown fields are ignored. Raises ValueError if unusable."""
    data = json.loads(body.decode('utf-8') if isinstance(body, (bytes, bytearray)) else body)
    if not isinstance(data, dict) or not _ID.fullmatch(str(data.get('conference', ''))):
        raise ValueError('conference roster without id')
    members = []
    for m in data.get('members') or []:
        if not isinstance(m, dict) or not str(m.get('number', '')).strip():
            continue
        state = str(m.get('state', ''))
        members.append({'number': str(m['number']).strip(), 'state': state if state in STATES else 'failed',
                        'muted': bool(m.get('muted')), 'video': bool(m.get('video'))})
    return {'id': str(data['conference']), 'owner': str(data.get('owner', '')),
            'room': str(data.get('room', '') or ''), 'members': members}


def extensions(numbers):
    """Clean list of extension numbers (dedup, order kept). Raises ValueError for anything that is not one."""
    out = []
    for n in numbers:
        n = re.sub(r'[\s-]', '', str(n))
        if not _EXT.fullmatch(n):
            raise ValueError('只能邀请分机')
        if n not in out:
            out.append(n)
    if not out:
        raise ValueError('请至少选择一个分机')
    return out


def target(numbers, own=''):
    """`1202*1203*1204` (the organiser's own number is not written)."""
    nums = [n for n in extensions(numbers) if n != own]
    if not nums:
        raise ValueError('请至少选择一个其他分机')
    return '*'.join(nums)


def action(kind, numbers=(), on=None):
    """Body of a conference control MESSAGE to sip:<id>@server."""
    if kind == 'end':
        return {'action': 'end'}
    body = {'action': kind, 'numbers': extensions(numbers)}
    if kind == 'mute':
        body['on'] = bool(on)
    elif kind not in ('invite', 'remove'):
        raise ValueError('unknown conference action')
    return body


# Failure responses, matched on code + reason phrase (the phrase tells conference failures apart).
_FAILURES = (
    (403, 'extensions only', '只能邀请分机'),
    (403, 'not invited', '您没有加入这场会议的权限'),
    (403, 'owner only', '只有主持人可以操作'),
    (403, 'not in conference', '您不在会议中'),
    (404, 'conference ended', '会议已结束'),
    (486, 'conference full', '会议人数已满'),
    (486, 'busy here', '请先结束当前通话'),
    (400, '', '会议操作格式不正确'),
)


def failure(code, reason='', warning=''):
    """User-facing text for a conference INVITE/MESSAGE failure, or '' when it is not a known one."""
    r = (reason or '').strip().lower()
    for c, phrase, text in _FAILURES:
        if code == c and (not phrase or phrase in r):
            return text
    if code == 488:
        w = re.sub(r'^\s*\d{3}\s+\S+\s+', '', warning or '').strip().strip('"')
        return '媒体设置不能加入会议' + (f'：{w}' if w else '')
    return ''


def parse_upgrade(header):
    """403 `X-LineFacet-Upgrade: required;platform=..;minimum=..;current=..;url=..;message=..`.
    Values are UTF-8 percent-encoded. None means the 403 is not about the version."""
    parts = [p.strip() for p in str(header or '').split(';')]
    if not parts or parts[0].lower() != 'required':
        return None
    f = {}
    for p in parts[1:]:
        if '=' in p:
            k, v = p.split('=', 1)
            f[k.strip().lower()] = unquote(v.strip(), encoding='utf-8', errors='replace')
    url = f.get('url', '')
    if not re.match(r'(?i)https?://', url):
        url = ''
    return {'message': f.get('message') or '版本太低，请更新后再试', 'minimum': f.get('minimum', ''),
            'current': f.get('current', ''), 'platform': f.get('platform', ''), 'url': url}


class UpgradeRequired(RuntimeError):
    """REGISTER refused because this client is older than the server's minimum. Do not retry automatically."""

    def __init__(self, info):
        super().__init__(info.get('message') or '版本太低，请更新后再试')
        self.info = info


def device_name(value):
    """A device name from the server: UTF-8 percent-encoded (spaces may be left as they are)."""
    from urllib.parse import unquote
    text=unquote((value or '').strip().strip('"'),errors='replace')
    return ''.join(c for c in text if c.isprintable())[:80].strip()

def _device_params(header):
    parts=(header or '').split(';');vals={}
    for part in parts[1:]:
        if '=' in part:
            k,v=part.split('=',1);vals[k.strip().lower()]=v.strip()
    return parts[0].strip().lower(),vals

_TYPES={'android':'Android','ios':'iPhone / iPad','ipados':'iPhone / iPad','mac':'Mac','macos':'Mac','windows':'Windows','linux':'Linux'}

def device_limit(header):
    """403 X-LineFacet-Devices (server doc 多设备登录 §3): replaced / signed-out / refused;reason=limit|type.
    The text to show, or '' when the header is missing (then 403 means what it always meant)."""
    if not header:return ''
    first,vals=_device_params(header)
    if first=='replaced':return '此分机已在其他设备登录，本机已退出'
    if first=='signed-out':return '管理员已让本机退出登录'
    if first=='refused':
        kind=_TYPES.get(vals.get('type','').lower(),'其他 SIP 软件') if vals.get('type') else ''
        if vals.get('reason')=='type':return f'这个分机不允许在 {kind or "这种设备"} 上登录，请联系管理员'
        limit=''.join(c for c in vals.get('limit','') if c.isdigit())
        if limit and kind:return f'这个分机最多同时在 {limit} 台 {kind} 设备上登录，请先在其他设备上退出'
        if limit:return f'这个分机最多同时登录 {limit} 台设备，请先在其他设备上退出'
        return '这个分机同时登录的设备已满，请先在其他设备上退出'
    return '这个分机不能在本机登录，请联系管理员'

def in_call(header):
    """X-LineFacet-Devices: in-call;device=HUAWEI%20Mate%2060 -> 'HUAWEI Mate 60' (another device of this
    extension is in a call; '' = name unknown); None when no other device is in a call."""
    first,vals=_device_params(header)
    return device_name(vals.get('device','')) if first=='in-call' else None

def elsewhere(reason,device):
    """CANCEL / BYE Reason: cause=200 (answered) or cause=603 (declined) on another device of this extension.
    Returns ('answered'|'declined', device name) or None."""
    r=(reason or '').replace(' ','').lower()
    if 'cause=200' in r or 'completedelsewhere' in r:kind='answered'
    elif 'cause=603' in r or 'declinedelsewhere' in r:kind='declined'
    else:return None
    return kind,device_name(device)

def elsewhere_text(kind,device):
    return f"已在 {device or '其他设备'} {'接听' if kind=='answered' else '拒接'}"

SESSION_TYPE='application/vnd.linefacet.session+json'

def session_event(body):
    """application/vnd.linefacet.session+json (§4): ('signed-out', text) / ('in-call', active, device, n) / None."""
    import json as _json
    try:v=_json.loads(body.decode('utf-8') if isinstance(body,bytes) else body)
    except (ValueError,UnicodeError):return None
    if not isinstance(v,dict):return None
    ev=v.get('event')
    if ev=='signed-out':
        by=device_name(str(v.get('by') or ''))
        if v.get('reason')=='replaced':return ('signed-out',f'此分机已在 {by} 登录，本机已退出' if by else '此分机已在其他设备登录，本机已退出')
        return ('signed-out','管理员已让本机退出登录')
    if ev=='in-call':
        try:n=int(v.get('n') or 0)
        except (TypeError,ValueError):n=0
        return ('in-call',bool(v.get('active')),device_name(str(v.get('device') or '')),n)
    return None
