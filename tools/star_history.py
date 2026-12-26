"""Draw docs/star-history.svg from GitHub's star history endpoint. Standard library only.

Usage: GITHUB_TOKEN=... star_history.py OWNER/REPO [output.svg]
"""
import datetime as dt, json, os, sys, urllib.request
from pathlib import Path

def get(repo,page):
    r=urllib.request.Request(f'https://api.github.com/repos/{repo}/stargazers/history?per_page=30&page={page}',headers={'Accept':'application/vnd.github+json','User-Agent':'linefacet-star-history'})
    if os.environ.get('GITHUB_TOKEN'):r.add_header('Authorization','Bearer '+os.environ['GITHUB_TOKEN'])
    with urllib.request.urlopen(r,timeout=30) as f:return json.load(f)

def daily(weeks):
    """Weekly objects (epoch of Sunday, seven daily counts) -> [(date, cumulative stars)] by day."""
    days={}
    for w in weeks:
        first=dt.datetime.fromtimestamp(w['week'],dt.timezone.utc).date()
        for i,n in enumerate(w['days']):days[first+dt.timedelta(i)]=n
    total=0;out=[]
    for d in sorted(days):
        if d>dt.datetime.now(dt.timezone.utc).date():break
        total+=days[d];out.append((d,total))
    while len(out)>2 and out[0][1]==0 and out[1][1]==0:out.pop(0)
    return out

def scale(top):
    step=1
    while top/step>5:step*=2 if str(step)[0]=='1' else 2.5 if str(step)[0]=='2' else 2
    step=int(step);return step,max(step,-(-top//step)*step)

def svg(repo,points):
    W,H,L,R,T,B=800,400,64,28,64,48
    if not points:points=[(dt.date.today(),0)]
    if len(points)==1:points=[(points[0][0]-dt.timedelta(1),0)]+points
    a,b=points[0][0],points[-1][0];step,top=scale(max(1,points[-1][1]));span=max(1,(b-a).days)
    x=lambda d:L+(W-L-R)*(d-a).days/span
    y=lambda n:H-B-(H-T-B)*n/top
    line=' '.join(f'{x(d):.1f},{y(n):.1f}' for d,n in points)
    o=[f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" role="img" aria-label="{repo} 的 Star 数：{points[-1][1]}">',
       '<style>text{font-family:-apple-system,"Segoe UI","Noto Sans CJK SC","Microsoft YaHei",sans-serif;fill:#57606a;font-size:13px}.t{fill:#1f2328;font-size:18px;font-weight:600}.g{stroke:#d0d7de}.b{fill:#fff;stroke:#d0d7de}@media(prefers-color-scheme:dark){text{fill:#9198a1}.t{fill:#f0f6fc}.g{stroke:#3d444d}.b{fill:#0d1117;stroke:#3d444d}}</style>',
       f'<rect class="b" x=".5" y=".5" width="{W-1}" height="{H-1}" rx="10"/>',f'<text class="t" x="{L}" y="36">Star 历史</text>',f'<text x="{W-R}" y="36" text-anchor="end">★ {points[-1][1]}</text>']
    for n in range(0,top+1,step):o.append(f'<line class="g" x1="{L}" x2="{W-R}" y1="{y(n):.1f}" y2="{y(n):.1f}"/><text x="{L-10}" y="{y(n)+4:.1f}" text-anchor="end">{n}</text>')
    ticks=sorted({a+dt.timedelta(round(span*i/4)) for i in range(5)})
    for i,d in enumerate(ticks):o.append(f'<text x="{x(d):.1f}" y="{H-B+24}" text-anchor="{"start" if i==0 else "end" if i==len(ticks)-1 else "middle"}">{d.isoformat()}</text>')
    o+=[f'<polygon points="{L},{H-B} {line} {W-R},{H-B}" fill="#6950ef" opacity=".14"/>',f'<polyline points="{line}" fill="none" stroke="#6950ef" stroke-width="3" stroke-linejoin="round"/>',f'<circle cx="{x(b):.1f}" cy="{y(points[-1][1]):.1f}" r="4.5" fill="#6950ef"/>','</svg>\n']
    return '\n'.join(o)

def main():
    repo=sys.argv[1];out=Path(sys.argv[2] if len(sys.argv)>2 else 'docs/star-history.svg');weeks=[]
    for page in range(1,101):
        part=get(repo,page);weeks+=part
        if len(part)<30:break
    points=daily(weeks);out.parent.mkdir(parents=True,exist_ok=True);out.write_text(svg(repo,points),encoding='utf-8');print(f'{repo}: {points[-1][1] if points else 0} stars')
if __name__=='__main__':main()
