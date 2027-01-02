"""Settings, contacts, call log and message sync between the devices of one extension.

Server documents: docs/server/设置同步.md (V26.12.301500) and docs/server/联系人通话记录短信同步.md (V27.01.011500).
Both run over SIP MESSAGE: settings to sip:settings@server (results come back as MESSAGE), data to sip:sync@server
(results in the 200's body). Each extension has its own state file, so signing in with another extension neither
shows nor uploads the first one's data.

The app (Java) owns the contacts and the settings: it hands the current ones over (settings_local / contacts_local)
and applies what comes from the server (the batches in `out`). Calls and messages are this engine's own records.
"""
import datetime as dt
import json
import os
import re
import threading
import time

SETTINGS_TYPE = 'application/vnd.linefacet.settings+json'
SYNC_TYPE = 'application/vnd.linefacet.sync+json'
KINDS = ('contacts', 'calls', 'messages')
UNREAD = ('sent', 'waiting', 'delivered')
CALL_STATE = {'answered': '通话结束', 'missed': '未接来电', 'declined': '已拒接', 'noanswer': '对方未接听', 'busy': '对方忙',
              'cancelled': '已取消', 'voicemail': '已转到语音留言', 'failed': '呼叫失败'}
NAMES = {'contacts': '联系人', 'calls': '通话记录', 'messages': '短信'}
UDP_BYTES = 900          # a request over UDP stays near 1 KB
MESSAGES_AFTER = 60      # seconds after signing in: offline messages first, so they alert normally


def parse_heads(header):
    """'contacts=12;calls=340;messages=1288' → {'contacts': 12, …}; None without the header."""
    if not header:
        return None
    out = {}
    for part in header.split(';'):
        k, _, v = part.strip().partition('=')
        if k.strip() in KINDS and v.strip().isdigit():
            out[k.strip()] = int(v)
    return out


def parse_settings_rev(header):
    m = re.search(r'rev=(\d{1,18})', header or '')
    return int(m.group(1)) if m else None


def norm_number(n):
    """Contact ids: no spaces, brackets or dashes; a leading 00 becomes +; no country code added."""
    n = re.sub(r'[\s()\-]', '', str(n or ''))
    if n.startswith('sip:'):
        n = n[4:].split('@', 1)[0]
    return '+' + n[2:] if n.startswith('00') else n


def same_contact(local, remote):
    """The fields the app keeps are equal (others from other clients do not count)."""
    remote = remote or {}
    return all(str(local.get(k) or '') == str(remote.get(k) or '') for k in local)


def iso(ts):
    try:
        return dt.datetime.fromtimestamp(float(ts)).astimezone().isoformat(timespec='seconds')
    except (TypeError, ValueError, OverflowError, OSError):
        return dt.datetime.now().astimezone().isoformat(timespec='seconds')


def epoch(text):
    try:
        return dt.datetime.fromisoformat(text).timestamp()
    except (TypeError, ValueError):
        return 0


def chunks(items, limit=UDP_BYTES, most=500):
    """Requests of about `limit` bytes (an item bigger than that goes alone), at most `most` items each."""
    part, size = [], 0
    for it in items:
        n = len(json.dumps(it, ensure_ascii=False).encode('utf-8'))
        if part and (size + n > limit or len(part) >= most):
            yield part
            part, size = [], 0
        part.append(it)
        size += n
    if part:
        yield part


class State:
    """What this device knows of one extension's shared data, kept in a file of its own."""

    def __init__(self, root, account):
        safe = re.sub(r'[^0-9A-Za-z@._-]', '_', account)[:120] or 'none'
        self.path = os.path.join(root, 'sync', safe + '.json')
        self.d = {'settings_rev': 0, 'settings_pending': {}, 'settings_local': {}, 'next': {k: 0 for k in KINDS},
                  'contacts_done': False, 'contacts': {}, 'contacts_pending': {}, 'offset': 0.0}
        try:
            with open(self.path, encoding='utf-8') as f:
                self.d.update(json.load(f))
        except (OSError, ValueError):
            pass

    def save(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        tmp = self.path + '.tmp'
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(self.d, f, ensure_ascii=False)
        os.replace(tmp, self.path)


class Syncer:
    def __init__(self, phone, root):
        self.phone, self.root = phone, root
        self.lock = threading.RLock()
        self.state, self.account = None, ''
        self.out, self.seq = [], 0           # batches for the app: {'seq', 'kind': settings|contacts, 'items'}
        self.local_contacts = None           # {id: value} as the app has them now
        self.busy = False
        self.settings_off = self.data_off = False
        self.settings_due = self.settings_send_due = False
        self.want = set()                    # kinds to download
        self.contacts_send_due = False
        self.signed_in_at = None
        self.parts = {}
        self.pause_until = 0
        self.server_rev = None               # the server's settings version (REGISTER 200, then its results)

    # ---------------------------------------------------------------- bookkeeping
    def log(self, text, level='info'):
        try:
            self.phone.log(text, level)
        except Exception:
            pass

    def _account(self):
        cfg = getattr(self.phone, 'config', None) or {}
        return f"{cfg.get('user', '')}@{cfg.get('host', '')}".lower()

    def _user(self):
        return (getattr(self.phone, 'config', None) or {}).get('user', '')

    def _ensure(self):
        """The state of the extension signed in now (another extension: another file, nothing carried over)."""
        a = self._account()
        if a != self.account or self.state is None:
            self.account, self.state = a, State(self.root, a)
            self.out, self.parts = [], {}
            self.settings_due = True
            self.want = set()
            self.local_contacts = None
            self.emit('resend', True)      # the app hands over this extension's settings and contacts
        return self.state

    def emit(self, kind, items):
        if not items:
            return
        self.seq += 1
        self.out = (self.out + [{'seq': self.seq, 'kind': kind, 'items': items}])[-100:]
        try:
            self.phone.emit('refresh')
        except Exception:
            pass

    def ack(self, seq):
        """The app has applied the batches up to seq."""
        self.out = [b for b in self.out if b['seq'] > seq]

    def now(self):
        """This device's clock corrected by the server's (`now` of the answers)."""
        return int(time.time() + (self.state.d.get('offset') or 0 if self.state else 0))

    def _clock(self, answer):
        if isinstance(answer.get('now'), (int, float)) and self.state:
            self.state.d['offset'] = float(answer['now']) - time.time()

    # ---------------------------------------------------------------- from the SIP side
    def on_register(self, settings_rev, heads):
        """Every REGISTER 200 (renewals too). None: the server has no (or a switched-off) sync of that kind."""
        with self.lock:
            st = self._ensure()
            first = self.signed_in_at is None
            if first:
                self.signed_in_at = time.monotonic()
            self.server_rev = settings_rev
            if settings_rev is None:
                self.settings_off = True
            else:
                if self.settings_off or first or settings_rev != st.d['settings_rev']:
                    self.settings_due = True
                self.settings_off = False
            if heads is None:
                self.data_off = True
                return
            self.data_off = False
            for k in KINDS:
                if k == 'contacts' and not st.d['contacts_done']:
                    self.want.add(k)
                elif heads.get(k, 0) > st.d['next'].get(k, 0) or heads.get(k, 0) < st.d['next'].get(k, 0):
                    self.want.add(k)
            if st.d['contacts_pending']:
                self.contacts_send_due = True

    def signed_out(self):
        self.signed_in_at = None

    def sync_notice(self, data):
        """{"v":1,"event":"changed","heads":{"contacts":14}} from sip:sync@server (already answered 200)."""
        heads = data.get('heads') if isinstance(data, dict) else None
        if not isinstance(heads, dict):
            return
        with self.lock:
            st = self._ensure()
            for k, v in heads.items():
                if k in KINDS and isinstance(v, int) and v > st.d['next'].get(k, 0):
                    self.want.add(k)

    def settings_notice(self, data):
        """A result from sip:settings@server: {"v":1,"rev":13,"base":12,"part":1,"parts":1,"items":{…},"full":…}."""
        if not isinstance(data, dict) or not isinstance(data.get('rev'), int):
            return
        with self.lock:
            st = self._ensure()
            rev, parts = data['rev'], max(1, int(data.get('parts') or 1))
            self.server_rev = max(self.server_rev or 0, rev)
            got = self.parts.setdefault(rev, {})
            got[int(data.get('part') or 1)] = data
            if len(got) < parts:
                return
            del self.parts[rev]
            pieces = [got[i] for i in sorted(got)]
            items = {}
            for p in pieces:
                if isinstance(p.get('items'), dict):
                    items.update(p['items'])
            full = any(p.get('full') for p in pieces)
            base = min((p.get('base') or 0) for p in pieces)
            if not full and base > st.d['settings_rev']:
                self.settings_due = True          # something was missed: get again from our version
                return
            pending, local, changes = st.d['settings_pending'], st.d['settings_local'], {}
            for name, it in items.items():
                if not isinstance(it, dict):
                    continue
                value, at = it.get('value'), it.get('time') or 0
                mine = pending.get(name)
                if mine is not None:
                    if mine.get('value') == value or at >= (mine.get('time') or 0):
                        del pending[name]
                    else:
                        continue                  # ours is newer and still on its way
                have = local.get(name)
                if have is None or have.get('value') != value:
                    changes[name] = value
                if value is None:
                    local.pop(name, None)
                else:
                    local[name] = {'value': value, 'time': at}
            st.d['settings_rev'] = rev
            if full:
                for name, it in local.items():
                    if name not in items and name not in pending and it.get('value') is not None:
                        pending[name] = dict(it)
            if pending:
                self.settings_send_due = True
            st.save()
            self.emit('settings', changes)

    # ---------------------------------------------------------------- from the app
    def _for_me(self, account):
        """What the app sends belongs to the extension signed in now (not the one it is just leaving)."""
        return not account or account.lower() == self._account()

    def settings_local(self, items, account=''):
        """The app's synced settings now: {name: {"value": …, "time": unix seconds of the user's change}}."""
        if not isinstance(items, dict) or not self._for_me(account):
            return
        with self.lock:
            st = self._ensure()
            for name, it in items.items():
                if not isinstance(it, dict) or not re.fullmatch(r'[a-z0-9._-]{1,64}', name):
                    continue
                have = st.d['settings_local'].get(name)
                at = it.get('time') if isinstance(it.get('time'), (int, float)) else self.now()   # 0: never changed here
                if have is None or have.get('value') != it.get('value'):
                    st.d['settings_pending'][name] = {'value': it.get('value'), 'time': int(at)}
                    st.d['settings_local'][name] = {'value': it.get('value'), 'time': int(at)}
                    self.settings_send_due = True
            st.save()

    def contacts_local(self, records, account=''):
        """The app's contacts now: [{"id": number, "value": {"name", "number", …}}] (every field, empty ones too)."""
        if not isinstance(records, list) or not self._for_me(account):
            return
        with self.lock:
            st = self._ensure()
            local = {}
            for r in records:
                if isinstance(r, dict) and isinstance(r.get('value'), dict) and r.get('id'):
                    local[norm_number(r['id'])] = r['value']
            self.local_contacts = local
            if not st.d['contacts_done']:
                self.want.add('contacts')
                return
            snap, pending, t = st.d['contacts'], st.d['contacts_pending'], self.now()
            for cid, value in local.items():
                have = snap.get(cid)
                if have is None or not same_contact(value, have.get('value')):
                    merged = dict(have.get('value') or {}) if have else {}
                    merged.update(value)        # fields of other clients are kept
                    pending[cid] = {'id': cid, 'time': t, 'value': merged}
                    snap[cid] = {'value': merged, 'time': t}
            for cid in [c for c in snap if c not in local]:
                pending[cid] = {'id': cid, 'time': t, 'deleted': True}
                del snap[cid]
            if pending:
                self.contacts_send_due = True
            st.save()

    # ---------------------------------------------------------------- the work
    def tick(self):
        """From the phone's poll: starts the due work in a thread (requests can take seconds each)."""
        c = getattr(self.phone, 'client', None)
        if self.busy or not c or not c.registered or time.monotonic() < self.pause_until:
            return
        with self.lock:
            if self.state is None or self._account() != self.account:
                self._ensure()
            ready = self.signed_in_at is not None and time.monotonic() - self.signed_in_at >= MESSAGES_AFTER
            want = {k for k in self.want if k != 'messages' or ready}
            due = ((self.settings_due or self.settings_send_due) and not self.settings_off) or \
                  (not self.data_off and (self.contacts_send_due or want))
            if not due:
                return
            self.busy = True
        threading.Thread(target=self._run, daemon=True, name='linefacet-sync').start()

    def _run(self):
        try:
            if not self.settings_off:
                if self.settings_due:
                    self.settings_due = False
                    self._settings_get()
                if self.settings_send_due:
                    self.settings_send_due = False
                    self._settings_send()
            if not self.data_off:
                if 'contacts' in self.want:
                    self.want.discard('contacts')
                    self._contacts_download()
                if self.contacts_send_due:
                    self.contacts_send_due = False
                    self._contacts_upload()
                if 'calls' in self.want:
                    self.want.discard('calls')
                    self._download('calls')
                if 'messages' in self.want and self.signed_in_at is not None and \
                        time.monotonic() - self.signed_in_at >= MESSAGES_AFTER:
                    self.want.discard('messages')
                    self._download('messages')
        except Exception as e:
            self.log(f'同步失败：{e}', 'warn')
        finally:
            self.busy = False

    # -- settings
    def _settings_get(self):
        st = self.state
        server = self.server_rev
        since = st.d['settings_rev']
        if since == 0 or (server is not None and server < since):
            since = 0                       # never synced, or the server was reinstalled
            st.d['settings_rev'] = 0
        status, _ = self.phone.client.send_settings({'action': 'get', 'since': since})
        if status == 415:
            self.settings_off = True
        elif not 200 <= status < 300:
            self.log(f'设置同步：读取失败（SIP {status}）', 'warn')
            self.settings_due = status in (0, 403, 408, 500, 503)
            self.pause_until = time.monotonic() + 30

    def _settings_send(self):
        st = self.state
        with self.lock:
            items = [(k, v) for k, v in st.d['settings_pending'].items()]
        for part in chunks([{k: v} for k, v in items]):
            body = {}
            for p in part:
                body.update(p)
            status, _ = self.phone.client.send_settings({'action': 'set', 'items': body})
            if status == 415:
                self.settings_off = True
                return
            if status == 400:
                # a name or value the server refuses (secret, too large…): not sent again and again
                with self.lock:
                    for k in body:
                        st.d['settings_pending'].pop(k, None)
                    st.save()
                self.log(f'设置同步：服务端不接受 {", ".join(body)}', 'warn')
            elif not 200 <= status < 300:
                self.settings_send_due = True   # next round (after login for 403)
                self.pause_until = time.monotonic() + 30
                return
        # the pending marks go when the server's result comes back with the same value or a later time

    # -- data
    def _get(self, kind, since):
        status, answer = self.phone.client.send_sync({'op': 'get', 'kind': kind, 'since': since})
        if status == 415:
            self.data_off = True
            return None
        if status != 200 or not answer.get('ok'):
            self.log(f'同步{NAMES[kind]}失败（SIP {status}）', 'warn')
            self.want.add(kind)
            self.pause_until = time.monotonic() + 30   # not again at once
            return None
        self._clock(answer)
        return answer

    def _pages(self, kind, since):
        """Yields each answer until `more` is false; a reset starts over from 0 (after a server reinstall)."""
        st = self.state
        while True:
            a = self._get(kind, since)
            if a is None:
                return
            if a.get('reset'):
                with self.lock:
                    st.d['next'][kind] = 0
                    if kind == 'contacts':
                        st.d['contacts_done'] = False
                        st.d['contacts'] = {}
                    st.save()
                yield {'reset': True}
                return
            yield a
            since = a.get('next', since)
            if not a.get('more'):
                return
            time.sleep(0.15)                 # calls and other messages go first

    def _contacts_download(self):
        st = self.state
        if not st.d['contacts_done']:
            return self._contacts_first()
        for a in self._pages('contacts', st.d['next']['contacts']):
            if a.get('reset'):
                return self._contacts_first()
            with self.lock:
                self._take_contacts(a.get('items') or [])
                st.d['next']['contacts'] = a.get('next', st.d['next']['contacts'])
                st.save()

    def _take_contacts(self, items):
        """Server items into the snapshot and to the app (ours newer and still pending: kept)."""
        st, changes = self.state, []
        snap, pending = st.d['contacts'], st.d['contacts_pending']
        for it in items:
            if not isinstance(it, dict) or not it.get('id'):
                continue
            cid, at = norm_number(it['id']), it.get('time') or 0
            mine = pending.get(cid)
            if mine and (mine.get('time') or 0) > at:
                continue
            pending.pop(cid, None)
            if it.get('deleted'):
                if cid in snap:
                    del snap[cid]
                    changes.append({'id': cid, 'deleted': True})
            elif isinstance(it.get('value'), dict):
                snap[cid] = {'value': it['value'], 'time': at}
                if self.local_contacts is None or not same_contact(self.local_contacts.get(cid) or {}, it['value']) \
                        or cid not in (self.local_contacts or {}):
                    changes.append({'id': cid, 'value': it['value']})
        self.emit('contacts', changes)

    def _contacts_first(self):
        """First sync: download first; both have a number → the server's, its empty fields filled from ours, sent
        back; only ours → sent with time 0. The app's list is needed (it sends it at start)."""
        st = self.state
        if self.local_contacts is None:
            return                          # starts when the app has handed its list over (contacts_local)
        server, nxt = {}, 0
        for a in self._pages('contacts', 0):
            if a.get('reset'):
                return self._contacts_first()
            for it in a.get('items') or []:
                if isinstance(it, dict) and it.get('id'):
                    server[norm_number(it['id'])] = it
            nxt = a.get('next', nxt)
        if self.data_off:
            return
        with self.lock:
            local, snap, pending, changes, t = self.local_contacts or {}, {}, {}, [], self.now()
            for cid, it in server.items():
                if it.get('deleted') or not isinstance(it.get('value'), dict):
                    continue
                value = dict(it['value'])
                mine = local.get(cid)
                if mine is not None:
                    filled = False
                    for k, v in mine.items():
                        if v and not value.get(k):
                            value[k] = v
                            filled = True
                    if filled:
                        pending[cid] = {'id': cid, 'time': t, 'value': value}
                    if not same_contact(mine, value):
                        changes.append({'id': cid, 'value': value})
                else:
                    changes.append({'id': cid, 'value': value})
                snap[cid] = {'value': value, 'time': it.get('time') or 0}
            for cid, value in local.items():
                if cid not in snap:
                    pending[cid] = {'id': cid, 'time': 0, 'value': value}
                    snap[cid] = {'value': value, 'time': 0}
            st.d.update(contacts=snap, contacts_pending=pending, contacts_done=True)
            st.d['next']['contacts'] = nxt
            st.save()
            self.emit('contacts', changes)
        self._contacts_upload()

    def _contacts_upload(self):
        st = self.state
        with self.lock:
            items = list(st.d['contacts_pending'].values())
        for part in chunks(items):
            status, answer = self.phone.client.send_sync({'op': 'set', 'kind': 'contacts', 'items': part})
            if status == 415:
                self.data_off = True
                return
            if status == 400:
                with self.lock:
                    for it in part:
                        st.d['contacts_pending'].pop(it['id'], None)
                    st.save()
                self.log(f'联系人同步：服务端不接受（{", ".join(i["id"] for i in part)[:80]}）', 'warn')
                continue
            if status != 200 or not answer.get('ok'):
                self.contacts_send_due = True
                self.pause_until = time.monotonic() + 30
                return
            self._clock(answer)
            with self.lock:
                for it in part:
                    mine = st.d['contacts_pending'].get(it['id'])
                    if mine and mine.get('time') == it.get('time'):
                        del st.d['contacts_pending'][it['id']]
                kept = answer.get('kept') or []
                if kept:
                    self._take_contacts(kept)
                if answer.get('base') == st.d['next']['contacts'] and isinstance(answer.get('rev'), int):
                    st.d['next']['contacts'] = answer['rev']
                else:
                    self.want.add('contacts')
                st.save()

    def _download(self, kind):
        st = self.state
        since = st.d['next'][kind]
        if since == 0:
            head = (getattr(self.phone.client, 'sync_heads', None) or {}).get(kind, 0)
            since = max(0, head - 2000)      # a long history: the newest 2000 first
        for a in self._pages(kind, since):
            if a.get('reset'):
                self.want.add(kind)
                return
            items = a.get('items') or []
            with self.lock:
                (self._take_calls if kind == 'calls' else self._take_messages)(items)
                st.d['next'][kind] = a.get('next', st.d['next'][kind])
                st.save()

    def _take_calls(self, items):
        """Calls made anywhere by this extension; one already here (same Call-ID, or the same number and direction
        within 8 seconds) is not added again."""
        h, user = self.phone.history, self._user()
        rows = [r for r in h.every('call') if r.get('account') in (None, '', user)]
        ids = {r.get('call_id') for r in rows if r.get('call_id')}
        added = 0
        for it in items:
            v = it.get('value') if isinstance(it, dict) else None
            if not isinstance(v, dict):
                continue
            direction = '呼出' if v.get('direction') == 'out' else '呼入'
            number, at = str(v.get('number') or ''), v.get('time') or it.get('time') or 0
            if v.get('call_id') and v['call_id'] in ids:
                continue
            if any(r.get('direction') == direction and norm_number(r.get('target')) == norm_number(number)
                   and abs(epoch(r.get('time')) - at) <= 8 for r in rows):
                continue
            seconds = int(v.get('seconds') or 0)
            data = dict(direction=direction, target=number, account=user, call_id=v.get('call_id') or '',
                        state=CALL_STATE.get(v.get('result'), '呼叫失败'), duration=seconds, time=iso(at),
                        synced=True, line=v.get('line') or 'sip', device=v.get('device') or '', sync_id=it.get('id'))
            if v.get('result') == 'answered':
                data['connected'] = iso(at)
            h.put('call', **data)
            ids.add(data['call_id'])
            rows.append(data)
            added += 1
        if added:
            self.phone.emit('refresh')

    def _take_messages(self, items):
        """Earlier messages: no alert, no sound. The id is the message id, so one already here is skipped."""
        h, user = self.phone.history, self._user()
        known = set()
        for r in h.every('message'):
            for k in ('rid', 'mid', 'sync_id'):
                if r.get(k):
                    known.add(r[k])
        added = 0
        for it in items:
            v = it.get('value') if isinstance(it, dict) else None
            mid = str(it.get('id') or '').lower() if isinstance(it, dict) else ''
            if not isinstance(v, dict) or not mid or mid in known:
                continue
            number, state = str(v.get('number') or ''), str(v.get('state') or '')
            incoming = v.get('direction') == 'in'
            f = v.get('file') if isinstance(v.get('file'), dict) else None
            text = str(v.get('text') or '')
            extra = {}
            if f:
                extra['file'] = {k: f[k] for k in ('id', 'name', 'kind', 'mime', 'size', 'duration', 'preview', 'state',
                                                   'width', 'height', 'voice', 'sha256') if k in f}
                text = '[语音]' if f.get('voice') else '[文件] ' + str(f.get('name') or f.get('kind') or '文件')
            read = state not in UNREAD
            if incoming:
                extra.update(rid=mid, read=read, reported=True, source=number, target=user, state='SIP 200 已受理')
            else:
                extra.update(mid=mid, sstate=state or 'sent', receipt=True, read=state == 'read', source=user,
                             target=number, state='SIP 202 已受理')
            h.put('message', call_id=v.get('call_id') or '', account=user, direction='呼入' if incoming else '呼出',
                  text=text, content_type='application/vnd.linefacet.file+json' if f else 'text/plain; charset=utf-8',
                  time=iso(v.get('time') or it.get('time')), synced=True, sync_id=mid, line=v.get('line') or 'sip', **extra)
            known.add(mid)
            added += 1
        if added:
            self.phone.emit('refresh')
