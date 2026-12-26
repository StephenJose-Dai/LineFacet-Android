import datetime as dt, hashlib, json, sys, tempfile, unittest
from pathlib import Path
from unittest import mock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
import release, star_history

class Release(unittest.TestCase):
    def test_version_codes_increase(self):
        order=['V25.12.3109','26.1.0101','V26.12.0902','V26.12.2602-android','V26.12.2603','V26.12.080935','V27.1.0101']
        codes=[release.version_code(v) for v in order];self.assertEqual(codes,sorted(set(codes)));self.assertLess(release.version_code('V99.12.999999'),2100000000)
        for bad in ('','1.0','V26.13.0101','V26.0.1','V26.12.1234567','V26.12.1;x','V26.12.２６'):
            with self.assertRaises(ValueError):release.version_code(bad)
    def test_check_requires_newer_version(self):
        with mock.patch('sys.stdout'),mock.patch('sys.stderr'):
            self.assertEqual(release.main(['check','V26.12.2604','--latest','V26.12.2603']),0)
            self.assertEqual(release.main(['check','V26.12.2603','--latest','V26.12.2603']),1)
            self.assertEqual(release.main(['check','V26.12.2603','--latest','']),0)
    def test_package(self):
        with tempfile.TemporaryDirectory() as td:
            root=Path(td)
            for i,flavor in enumerate(release.PACKAGES):
                d=root/'apk'/flavor/'release';d.mkdir(parents=True);(d/f'app-{flavor}-release.apk').write_bytes(bytes([i])*(release.PIECE*2+i))
            notes=release.package('V26.12.2603',r'## 新增\n- 在线更新\n\n## 修复\n- 短信状态',"o/r",root/'apk',root/'dist/files')
            info=json.loads((root/'dist/files/update.json').read_text(encoding='utf-8'))
            self.assertEqual(info['notes'],'## 新增\n- 在线更新\n\n## 修复\n- 短信状态');self.assertIn(info['notes'],notes.read_text(encoding='utf-8'))
            self.assertEqual([f['abi'] for f in info['files']],['arm64-v8a','armeabi-v7a','universal','x86_64','x86'])
            sums=(root/'dist/files/SHA256SUMS.txt').read_text().splitlines();self.assertEqual(len(sums),5)
            for f,line in zip(info['files'],sums):
                data=(root/'dist/files'/f['name']).read_bytes();digest=hashlib.sha256(data).hexdigest()
                self.assertEqual(line,f"{digest}  {f['name']}");self.assertEqual((f['size'],f['sha256']),(len(data),digest));self.assertIn(digest,notes.read_text(encoding='utf-8'))
                self.assertEqual(len(f['pieces']),(len(data)+release.PIECE-1)//release.PIECE)
            (root/'apk/x86/release/app-x86-release.apk').rename(root/'apk/x86/release/app-x86-release-unsigned.apk')
            with self.assertRaises(ValueError):release.package('V26.12.2603','x','o/r',root/'apk',root/'d2')
    def test_star_chart(self):
        sunday=int(dt.datetime(2026,9,6,tzinfo=dt.timezone.utc).timestamp())
        points=star_history.daily([{'week':sunday+604800,'total':3,'days':[0,3,0,0,0,0,0]},{'week':sunday,'total':2,'days':[0,0,2,0,0,0,0]}])
        self.assertEqual(points[-1][1],5);self.assertEqual(points[-1][0],dt.date(2026,9,19));self.assertIn('★ 5',star_history.svg('o/r',points))
        self.assertIn('★ 0',star_history.svg('o/r',[]))
if __name__=='__main__':unittest.main()
