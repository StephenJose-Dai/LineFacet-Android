# 文案多语言生成脚本

`gen_i18n.py` 扫描 Java（`app/src/main/java`）与 Python 引擎（`app/src/main/python`）里的中文字符串字面量，
用 OpenCC（`s2t`）生成繁体短语词表、简→繁逐字兜底表和英文词条骨架，输出到 `app/src/main/assets/i18n/`：

- `tw.tsv`      简体→繁体 短语词表
- `tw_chars.tsv` 简→繁 逐字兜底（动态文本也能转繁体）
- `en.tsv`      英文词典（空值=未翻译，运行时回退中文）

英文是人工翻译，脚本只建骨架并**保留已填的英文**。新增/改动中文后重新运行：

```bash
pip install opencc-python-reimplemented --break-system-packages
python3 -I tools/gen_i18n.py app/src/main/java app/src/main/assets/i18n app/src/main/python
```
