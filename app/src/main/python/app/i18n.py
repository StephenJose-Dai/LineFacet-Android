"""Explicit translations for UI strings; never translate stored user content."""
import json
from functools import lru_cache
from pathlib import Path
LANGUAGES = {'zh-CN':'简体中文','zh-TW':'繁體中文','en-US':'English'}
ROOT = Path(__file__).resolve().parent.parent / 'resources' / 'locales'

def normalize_language(value):
    return value if isinstance(value,str) and value in LANGUAGES else 'zh-CN'

@lru_cache(maxsize=3)
def catalog(language):
    return json.loads((ROOT / (normalize_language(language)+'.json')).read_text(encoding='utf-8'))

def translate(language, source):
    return catalog(normalize_language(language)).get(source, source)

def localized_matches(language, query, groups, descriptions):
    terms = str(query).casefold().split()
    return tuple(name for group,names in groups for name in names
        if all(term in ' '.join((group,name,descriptions[name],translate(language,group),translate(language,name),translate(language,descriptions[name]))).casefold() for term in terms))

@lru_cache(maxsize=1)
def _regions():
    return json.loads((ROOT / 'regions.json').read_text(encoding='utf-8'))

def region_name(language, iso, fallback):
    return _regions().get(iso, {}).get(normalize_language(language), fallback)

def option_rows(language, values):
    """Display localized labels with stable internal data, even when labels collide."""
    return [(translate(language, value), value) for value in values]

# Only use this helper on developer-generated diagnostics, never on messages or contacts.
def translate_error(language, source):
    source=str(source)
    mapping=catalog(normalize_language(language))
    if source in mapping:return mapping[source]
    # Only complete, explicitly defined prefixes may be localized. Preserve external detail.
    for prefix in _error_prefixes():
        if source.startswith(prefix):return mapping.get(prefix,prefix)+source[len(prefix):]
    return source

@lru_cache(maxsize=1)
def _error_prefixes():
    return tuple(sorted((k for k in catalog('zh-CN') if len(k)>3 and k.endswith(('：',': '))),key=len,reverse=True))

# Table columns containing application-defined values. Names, numbers, addresses,
# arbitrary notes, SIP URIs, message bodies, and user-defined tariffs remain raw.
SEMANTIC_HEADERS=frozenset(('方向','状态','连接状态','通话状态','类型','原因','模式','计费模式','调度策略','策略','失败切换','健康探测','探测状态','密码','最近续费结果','计价方式','来源','同步错误','运营商','电话 / 短信','黑名单 / 白名单','异常类型','核对说明'))

def semantic_columns(language, headers):
    return frozenset(i for i,h in enumerate(headers) if h in SEMANTIC_HEADERS or any(h==translate(language,k) for k in SEMANTIC_HEADERS))

def display_cell(language, columns, index, value):
    return translate_error(language,value) if index in columns else str(value)
