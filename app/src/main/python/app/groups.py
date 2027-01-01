"""Group messages kept by the server (server doc 群组短信：客户端开发说明, V26.12.311200+).

Every action is one SIP MESSAGE to sip:groups@server with Content-Type application/vnd.linefacet.group+json
and a JSON body {"op": ...}; the 200 answer carries JSON with "ok": true (or {"error": ...}). Messages of
a group arrive from sip:group-<id>@server with the same Content-Type. The sending device does not get its
own message back: it shows it with the seq and time of the answer.
"""
import json, re, uuid

TYPE = 'application/vnd.linefacet.group+json'
GROUP_ID = re.compile(r'group-[0-9A-Za-z_-]{1,64}')


def caps(header):
    """X-LineFacet-Groups from the REGISTER 200: {'v':1,'text':5000,'recall':2,'create':'all'}; None when the
    server has no groups (then every group button is hidden)."""
    if not header:
        return None
    out = {'v': 1, 'text': 5000, 'recall': 2, 'create': 'all'}
    for part in header.split(';'):
        if '=' in part:
            k, v = part.split('=', 1)
            k, v = k.strip().lower(), v.strip()
            if k in ('v', 'text', 'recall'):
                try:
                    out[k] = int(v)
                except ValueError:
                    pass
            elif k == 'create':
                out[k] = 'admin' if v.lower() == 'admin' else 'all'
    return out


def request(op, **params):
    body = {'op': op}
    body.update({k: v for k, v in params.items() if v is not None})
    return json.dumps(body, ensure_ascii=False, separators=(',', ':')).encode('utf-8')


def client_id():
    return uuid.uuid4().hex


def answer(status, body):
    """(ok, data, error) from the answer to an action."""
    try:
        data = json.loads(body.decode('utf-8') if isinstance(body, (bytes, bytearray)) else (body or '{}')) if body else {}
    except (ValueError, UnicodeError):
        data = {}
    if not isinstance(data, dict):
        data = {}
    if 200 <= status < 300 and data.get('ok', True) and not data.get('error'):
        return True, data, ''
    return False, data, str(data.get('error') or f'SIP {status}')


ERRORS = {
    'Not A Member': '你已不在这个群组中',
    'Administrators Only': '只有群主和管理员可以这样做',
    'Owner Only': '只有群主可以这样做',
    'Muted': '你已被禁言',
    'Too Late': '已超过可以撤回的时间',
    'Group Not Found': '没有这个群组',
    'File Not Found': '文件不存在',
    'Message Not Found': '消息不存在',
    'Group Dissolved': '群组已解散，只能查看',
    'Text Too Long': '消息太长',
    'Group Full': '群组人数已满',
    'Groups Disabled': '服务端没有开启群组功能',
}


def error_text(error):
    if error.startswith('Extensions Only'):
        rest = error.split(':', 1)[1].strip() if ':' in error else ''
        return '这些号码不是分机，不能加入群组：' + rest if rest else '只有分机能加入群组'
    return ERRORS.get(error, error)


def parse_incoming(body):
    """A received group message, checked; None when unusable."""
    try:
        d = json.loads(body.decode('utf-8') if isinstance(body, (bytes, bytearray)) else body)
    except (ValueError, UnicodeError):
        return None
    if not isinstance(d, dict) or not GROUP_ID.fullmatch(str(d.get('group') or '')):
        return None
    try:
        d['seq'] = int(d.get('seq') or 0)
        d['time'] = int(d.get('time') or 0)
    except (TypeError, ValueError):
        return None
    if d.get('kind') not in ('text', 'file', 'event'):
        return None
    if d['kind'] == 'event' and not isinstance(d.get('event'), dict):
        return None
    d['mentions'] = [str(m) for m in (d.get('mentions') or []) if isinstance(m, (str, int))][:500]
    return d


def mentions_me(d, me):
    return bool(d.get('all')) or me in (d.get('mentions') or [])


def member_name(info, number):
    for m in (info or {}).get('members') or []:
        if isinstance(m, dict) and str(m.get('number')) == str(number) and m.get('name'):
            return str(m['name'])
    return ''


EVENTS = {
    'created': '{by} 创建了群组',
    'renamed': '{by} 把群名改为“{name}”',
    'notice': '{by} 更新了群公告',
    'added': '{by} 邀请 {who} 加入了群组',
    'removed': '{by} 把 {who} 移出了群组',
    'left': '{who} 退出了群组',
    'owner': '{who} 成为群主',
    'admin': '{who} 成为管理员',
    'admin_ended': '{who} 不再是管理员',
    'muted': '{who} 被禁言',
    'mute_ended': '{who} 被解除禁言',
    'mute_all': '{by} 开启了全员禁言',
    'mute_all_ended': '{by} 解除了全员禁言',
    'settings': '{by} 修改了群设置',
    'nick': '{who} 修改了群昵称',
    'recalled': '{by} 撤回了一条消息',
    'dissolved': '{by} 解散了群组',
}


def event_text(d, label=lambda n: n):
    e = d.get('event') or {}
    info = d.get('info') or {}
    who = '、'.join(label(str(m)) for m in (e.get('members') or [])) or label(str(d.get('from') or ''))
    by = d.get('name') or label(str(d.get('from') or ''))
    t = EVENTS.get(e.get('type'))
    if not t:
        return ''
    return t.format(by=by or '群主', who=who, name=info.get('name') or d.get('group_name') or '')


def newer(old, new):
    """Whether group info `new` may replace `old` (a smaller rev is older)."""
    try:
        return old is None or int(new.get('rev') or 0) >= int(old.get('rev') or 0)
    except (TypeError, ValueError):
        return True


def role(info, number):
    if not info:
        return ''
    if str(info.get('owner')) == str(number):
        return 'owner'
    if str(number) in [str(a) for a in info.get('admins') or []]:
        return 'admin'
    return 'member'


def is_member(info):
    return bool(info) and isinstance(info.get('me'), dict) and info.get('state', 'active') != 'dissolved'
