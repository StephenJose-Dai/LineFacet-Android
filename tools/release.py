"""Release helper used by GitHub Actions. Standard library only.

  release.py check VERSION [--latest TAG]       validate a version, print its versionCode
  release.py package --version V --notes TEXT --repo OWNER/REPO --apks DIR --out DIR
"""
import argparse, datetime, hashlib, json, re, shutil, sys
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
PIECE=1<<20
# flavor in app/build.gradle -> (ABI name, description)
PACKAGES={
    'arm64':('arm64-v8a','ARM v8（64 位），近年的手机和平板，**推荐**'),
    'armv7':('armeabi-v7a','ARM v7（32 位），较旧的手机'),
    'universal':('universal','通用版，适合所有设备，体积最大'),
    'x64':('x86_64','x64，64 位模拟器和 x86 平板'),
    'x86':('x86','x86，32 位模拟器和旧 x86 平板'),
}
VERSION=re.compile(r'[Vv]?(\d{2})\.(\d{1,2})\.(\d{1,6})(?:-[A-Za-z0-9]+)?',re.ASCII)

def version_code(version):
    """Must match versionCodeOf in app/build.gradle and UpdateInfo.code()."""
    m=VERSION.fullmatch(version)
    if not m or not 1<=int(m[2])<=12:raise ValueError(f'版本号“{version}”格式不对，应为 年.月.编号，例如 26.12.262316')
    return (int(m[1])*12+int(m[2]))*1000000+int(m[3])

def clean_notes(text):
    """The Actions form has single-line boxes, so \\n is accepted as a line break."""
    text='\n'.join(line.rstrip() for line in text.replace('\\n','\n').replace('\r','').split('\n')).strip()
    if not text:raise ValueError('更新内容不能为空')
    return text

def mirrors():
    lines=(ROOT/'update-mirrors.txt').read_text(encoding='utf-8').splitlines()
    return [s.strip() for s in lines if s.strip() and not s.strip().startswith('#')]

def describe(path):
    whole=hashlib.sha256();pieces=[]
    with open(path,'rb') as f:
        while block:=f.read(PIECE):whole.update(block);pieces.append(hashlib.sha256(block).hexdigest())
    return whole.hexdigest(),pieces

def package(version,notes,repo,apks,out):
    code=version_code(version);notes=clean_notes(notes);out=Path(out);out.mkdir(parents=True,exist_ok=True);files=[];rows=[]
    for flavor,(abi,about) in PACKAGES.items():
        found=list(Path(apks).glob(f'{flavor}/release/*.apk'))
        if len(found)!=1 or 'unsigned' in found[0].name:raise ValueError(f'{flavor} 应有一个已签名的安装包，实际找到：{[p.name for p in found]}')
        name=f'LineFacet-Android_{version}_{abi}.apk';target=out/name;shutil.copyfile(found[0],target);digest,pieces=describe(target);size=target.stat().st_size
        files.append(dict(abi=abi,name=name,size=size,sha256=digest,pieceSize=PIECE,pieces=pieces));rows.append((name,about,size,digest))
    (out/'SHA256SUMS.txt').write_text(''.join(f'{d}  {n}\n' for n,_,_,d in rows),encoding='utf-8',newline='\n')
    (out/'update.json').write_text(json.dumps(dict(schema=1,version=version,versionCode=code,date=datetime.date.today().isoformat(),notes=notes,mirrors=mirrors(),files=files),ensure_ascii=False,separators=(',',':')),encoding='utf-8')
    base=f'https://github.com/{repo}/releases/download/{version}/'
    body=['## 更新内容','',notes,'','## 下载','','| 安装包 | 适用设备 | 大小 |','|---|---|---|']
    body+=[f'| [{n}]({base}{n}) | {about} | {size/1048576:.1f} MB |' for n,about,size,_ in rows]
    body+=['','不确定选哪个时，先试 `arm64-v8a`，提示无法安装再用 `universal`。需要 Android 7.0 或更高版本。','','## SHA-256 校验','','```']
    body+=[f'{d}  {n}' for n,_,_,d in rows]
    body+=['```','','下载安装包和 `SHA256SUMS.txt` 到同一目录后，可执行 `sha256sum -c --ignore-missing SHA256SUMS.txt`（Linux），或在 Windows PowerShell 执行 `Get-FileHash 文件名`，再与上面的值比对。','']
    notes_file=out.parent/'release-notes.md';notes_file.write_text('\n'.join(body),encoding='utf-8');return notes_file

def main(argv=None):
    p=argparse.ArgumentParser();s=p.add_subparsers(dest='command',required=True)
    c=s.add_parser('check');c.add_argument('version');c.add_argument('--latest',default='')
    k=s.add_parser('package')
    for name in ('version','notes','repo','apks','out'):k.add_argument('--'+name,required=True)
    a=p.parse_args(argv)
    try:
        if a.command=='check':
            code=version_code(a.version)
            if a.latest:
                try:last=version_code(a.latest)
                except ValueError:last=0
                if code<=last:raise ValueError(f'版本号 {a.version} 必须比已发布的 {a.latest} 更新，否则用户收不到更新')
            print(code)
        else:print(package(a.version,a.notes,a.repo,a.apks,a.out))
    except ValueError as e:
        print(f'::error::{e}',file=sys.stderr);return 1
    return 0
if __name__=='__main__':sys.exit(main())
