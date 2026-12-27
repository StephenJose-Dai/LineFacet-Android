"""The user's own rules against unwanted calls and messages, as sent by Blocker.java."""
import re


def key(peer):
    """Equal for all ways to write one number. Must match Numbers.key()."""
    s = re.sub(r'(?i)^sips?:', '', (peer or '').strip())
    if s.find('@') > 0:
        s = s.split('@')[0]
    s = re.sub(r'[\s()（）\u00a0\u2010-\u2015-]', '', s).replace('＋', '+')
    if re.fullmatch(r'00[1-9][0-9]{6,}', s):
        s = '+' + s[2:]
    if re.fullmatch(r'\+86[0-9*]{3,}', s):
        s = s[3:]
        if re.fullmatch(r'(10[0-9]|(?!400|800)[2-9][0-9]{2})[0-9]{7,8}', s):  # landline: +86 21 is 021 at home
            s = '0' + s
    elif re.fullmatch(r'861[3-9][0-9]{9}', s):
        s = s[2:]
    return s[1:] if re.fullmatch(r'01[3-9][0-9]{9}', s) else s


def _listed(rules, number):
    return any(re.fullmatch('.*'.join(map(re.escape, r.split('*'))), number) for r in rules.get('numbers', ()))


def call(rules, caller):
    """Why this call is refused, or ''. A number on the list is refused even if it is a contact."""
    if not rules.get('on') or not rules.get('calls'):
        return ''
    number = key(caller)
    if number.lower() in ('', 'anonymous', 'unknown', 'unavailable', 'restricted', 'private', 'withheld'):
        return '隐藏号码' if rules.get('hidden') or rules.get('strangers') else ''
    if _listed(rules, number):
        return '黑名单'
    return '不在联系人中' if rules.get('strangers') and number not in rules.get('contacts', ()) else ''


def text(rules, sender, body):
    """Why this message is put aside, or ''. Words do not apply to contacts."""
    if not rules.get('on') or not rules.get('sms'):
        return ''
    number = key(sender)
    if _listed(rules, number):
        return '黑名单'
    if number in rules.get('contacts', ()):
        return ''
    body = body.lower()
    word = next((w for w in rules.get('words', ()) if w and w.lower() in body), '')
    return f'关键词“{word}”' if word else ''
