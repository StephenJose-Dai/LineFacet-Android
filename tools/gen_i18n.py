import os, re, sys, opencc

ROOT = sys.argv[1] if len(sys.argv) > 1 else 'app/src/main/java'
OUT = sys.argv[2] if len(sys.argv) > 2 else 'app/src/main/assets/i18n'
# Optional third arg: the Python engine root, scanned so engine status/detail
# strings also get Traditional (char fallback) and an English slot.
PYROOT = sys.argv[3] if len(sys.argv) > 3 else 'app/src/main/python'
os.makedirs(OUT, exist_ok=True)
cc = opencc.OpenCC('s2t')

cjk = re.compile(r'[\u4e00-\u9fff\u3400-\u4dbf]')
lit = re.compile(r'"((?:[^"\\]|\\.)*)"')

def py_strings(path):
    """Real string-literal constants from a Python file (ast-based, skips f-strings)."""
    import ast
    try:
        tree = ast.parse(open(path, encoding='utf-8').read())
    except Exception:
        return
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, str):
            yield node.value

def unescape(s):
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c == '\\' and i + 1 < len(s):
            n = s[i+1]
            out.append({'n':'\n','t':'\t','r':'\r','"':'"','\\':'\\',"'":"'"}.get(n, n))
            i += 2
        else:
            out.append(c); i += 1
    return ''.join(out)

def esc(s):
    return s.replace('\\','\\\\').replace('\n','\\n').replace('\t','\\t').replace('\r','\\r')

keys = []
seen = set()
for dp, _, fs in os.walk(ROOT):
    for f in fs:
        if not f.endswith('.java'): continue
        txt = open(os.path.join(dp, f), encoding='utf-8').read()
        for m in lit.finditer(txt):
            raw = m.group(1)
            s = unescape(raw)
            if cjk.search(s) and s not in seen:
                seen.add(s); keys.append(s)

# Also scan the Python engine so its user-facing status/detail strings translate.
if PYROOT and os.path.isdir(PYROOT):
    for dp, _, fs in os.walk(PYROOT):
        if '__pycache__' in dp:
            continue
        for f in fs:
            if not f.endswith('.py'):
                continue
            for s in py_strings(os.path.join(dp, f)):
                # Skip scaffolding never shown as plain UI text: regex patterns,
                # printf/format templates, and anything spanning multiple lines.
                if '{' in s or '\\d' in s or '%s' in s or '%d' in s or '\n' in s:
                    continue
                if '|' in s and ('(' in s or '^' in s):  # looks like a regex alternation
                    continue
                if cjk.search(s) and s not in seen:
                    seen.add(s); keys.append(s)

with open(os.path.join(OUT, 'tw.tsv'), 'w', encoding='utf-8') as tw:
    for s in keys:
        tw.write(esc(s) + '\t' + esc(cc.convert(s)) + '\n')

# Whole CJK Unified Ideographs block, so dynamic text (server messages, names) converts too.
chars = [chr(c) for c in range(0x4E00, 0xA000)]
with open(os.path.join(OUT, 'tw_chars.tsv'), 'w', encoding='utf-8') as cf:
    for ch in chars:
        t = cc.convert(ch)
        if t != ch:
            cf.write(ch + '\t' + t + '\n')

# English skeleton (value left empty = fall back to Chinese until translated)
enpath = os.path.join(OUT, 'en.tsv')
existing = {}
if os.path.exists(enpath):
    for line in open(enpath, encoding='utf-8'):
        if '\t' in line:
            k, v = line.rstrip('\n').split('\t', 1)
            existing[k] = v
with open(enpath, 'w', encoding='utf-8') as en:
    for s in keys:
        k = esc(s)
        en.write(k + '\t' + existing.get(k, '') + '\n')

print('strings:', len(keys), '| differing chars:', sum(1 for ch in chars if cc.convert(ch) != ch))
