"""Number attribution from downloaded databases and standards-based metadata.

No individual service-number/company mappings are embedded here. Public service
numbers are resolved from the imported yellow-pages database or an explicitly
configured optional online endpoint. Mobile carrier/geography are original allocation data,
not proof of the current carrier after number portability.
"""
import re
from .number_database import phone_lookup, yellow_lookup, yellow_lookup_detail, normalized


def clean_sms_name(name):
    return re.sub(r'（签名推断）$', '', str(name))


def normalized_number(raw):
    return normalized(raw)


def service_name(raw):
    """Return a public-directory name only when a downloaded dataset has it."""
    n = normalized_number(raw)
    name=yellow_lookup(n) if n else ''
    detail=yellow_lookup_detail(n) if name else None
    return name+'（2020年历史目录）' if detail and detail.get('historical') else name


def recognized_name(raw, contacts=(), directory=()):
    n = normalized_number(raw)
    if not n:
        return ''
    for rows in (contacts, directory):
        for _, row in rows:
            if normalized_number(row.get('number', '')) == n and str(row.get('name', '')).strip():
                return str(row['name']).strip()
    return service_name(n)


def number_carrier(raw):
    """Resolve original allocation operator from local data, then libphonenumber."""
    n = normalized_number(raw)
    if not re.fullmatch(r'1\d{10}', n):
        return ''
    entry = phone_lookup(n)
    if entry and entry[0]:
        return entry[0]
    try:
        import phonenumbers
        from phonenumbers import carrier
        parsed = phonenumbers.parse(n, 'CN')
        if phonenumbers.is_valid_number(parsed):
            value = carrier.name_for_number(parsed, 'zh')
            if value:
                return value
    except Exception:
        pass
    return ''


def number_location(raw, language='zh-CN'):
    """Offline original geographic allocation; never the caller's live location."""
    n = normalized_number(raw)
    if not n:
        return ''
    if language != 'en-US':
        entry = phone_lookup(n)
        if entry and entry[1]:
            return entry[1]
    try:
        import phonenumbers
        from phonenumbers import geocoder
        parsed = phonenumbers.parse(n, 'CN')
        if not phonenumbers.is_valid_number(parsed):
            return ''
        lang = 'en' if language == 'en-US' else 'zh'
        value = geocoder.description_for_number(parsed, lang).strip()
        if value == geocoder.country_name_for_number(parsed, lang).strip():
            return ''
        if value and parsed.country_code == 86 and lang == 'zh':
            value = re.sub(r'^(河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南|广东|海南|四川|贵州|云南|陕西|甘肃|青海|台湾)省', r'\1', value)
            value = re.sub(r'市$', '', value)
        return value
    except Exception:
        return ''


def number_display(raw, language='zh-CN'):
    """Describe only what the installed datasets actually support."""
    from .i18n import translate
    n = normalized_number(raw)
    if not n:
        return translate(language, '号码无效')
    public = service_name(n)
    if public:
        return translate(language, public) + ' · ' + translate(language, '公共号码库')
    if re.fullmatch(r'1\d{10}', n):
        carrier = number_carrier(n) or translate(language, '运营商待确认')
        location = number_location(n, language) or translate(language, '归属地待确认')
        return translate(language, carrier) + ' · ' + translate(language, location)
    return translate(language, '非普通手机号') + ' · ' + translate(language, '本地公共号码库未收录')
