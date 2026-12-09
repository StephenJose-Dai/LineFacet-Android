"""Public HTML directory adapters. No per-call requests or embedded number mappings.

Only known tabular schemas are accepted. Historical regulatory lists are explicitly
labeled as historical and not used to overwrite existing directory records.
"""
import re
from html.parser import HTMLParser


class TableParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.tables=[]; self.depth=0; self.rows=None; self.row=None; self.cell=None
        self.skip=0
    def handle_starttag(self,tag,attrs):
        if tag in ('script','style'):self.skip+=1
        if self.skip:return
        if tag=='table':
            self.depth+=1
            if self.depth==1:self.rows=[]
        elif self.depth==1:
            if tag=='tr':self.row=[]
            elif tag in ('td','th') and self.row is not None:self.cell=[]
            elif tag in ('br','p','div') and self.cell is not None:self.cell.append('\n')
    def handle_endtag(self,tag):
        if tag in ('script','style') and self.skip:self.skip-=1;return
        if self.skip:return
        if self.depth==1:
            if tag in ('td','th') and self.cell is not None and self.row is not None:
                self.row.append(''.join(self.cell).strip());self.cell=None
            elif tag=='tr' and self.row is not None:
                self.rows.append(self.row);self.row=None;self.cell=None
        if tag=='table' and self.depth:
            self.depth-=1
            if self.depth==0:self.tables.append(self.rows or []);self.rows=None
    def handle_data(self,data):
        if self.depth==1 and self.cell is not None and not self.skip:self.cell.append(data)


def parse_public_directory(key,raw):
    from .number_database import YellowPagesData, normalized
    # Public pages may be served in either UTF-8 or legacy Chinese encoding.
    for encoding in ('utf-8-sig','gb18030'):
        try:text=raw.decode(encoding);break
        except UnicodeError:continue
    else:raise ValueError('Unsupported public directory encoding')
    parser=TableParser();parser.feed(text);parser.close()
    names={};details={};rows=0;duplicates=0;conflicts=set();matched=False
    def add(n,name,category):
        nonlocal duplicates
        n=normalized(n);name=' '.join(name.split())
        if not re.fullmatch(r'(?:9\d{4,5}|[48]00\d{7}|0\d{9,11})',n) or not name or len(name)>200:return
        if n in details:
            duplicates+=1
            if details[n]['name']!=name:
                conflicts.add(n);details[n]['ambiguous']=True
                if name not in details[n]['aliases']:details[n]['aliases'].append(name)
            return
        names[n]=name;details[n]={'name':name,'category':category,'aliases':[]}
    for table in parser.tables:
        active=False
        for row in table:
            cells=[''.join(c.split()) for c in row]
            if key=='insurance_boc':
                if len(cells)>=6 and '机构名称' in cells[1] and '合作中止' in cells[4] and '消保指引' in cells[5]:
                    matched=active=True;continue
                if not active or len(cells)!=6 or not cells[0].isdigit() or cells[4]!='至今':continue
                # Restrict extraction to the service hotline field. Do not mine
                # website URLs, business scope, emails or extensions.
                m=re.search(r'服务热线\s*[:：]\s*([^\n；;]+)',row[5])
                if not m:continue
                field=re.split(r'(?:二、|官方网站|公司官微|投诉邮箱)',m.group(1))[0]
                for number in re.findall(r'(?<!\d)(?:[48]00[\d\s-]{7,14}|0[\d\s-]{9,15}|9\d{4,5})(?!\d)',field):
                    add(number,row[1],'保险服务')
                rows+=1
            elif key=='service95_history':
                if len(cells)==3 and cells[0]=='序号' and cells[1]=='号码' and '号码使用主体' in cells[2]:
                    matched=active=True;continue
                if not active or len(cells)!=3 or not cells[0].isdigit() or not re.fullmatch(r'95[356]\d{2,3}',cells[1]):continue
                # A region-dependent or multi-organization allocation must not
                # be represented as a single verified caller identity.
                if '使用范围' in row[2] or '\n' in row[2].strip():continue
                add(cells[1],row[2],'95号码历史目录（2020年）');rows+=1
            else:raise ValueError('Unknown public directory')
    for n in conflicts:names.pop(n,None)
    if not matched or len(names)<20:raise ValueError(f'Public directory format changed or incomplete: {rows} rows, {len(names)} numbers')
    return YellowPagesData(names,details=details,stats={'directory_rows':rows,'number_count':len(names),'duplicate_numbers':duplicates,'ambiguous_number_count':len(conflicts)})
