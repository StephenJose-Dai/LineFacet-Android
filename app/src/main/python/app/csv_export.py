"""Spreadsheet-safe atomic CSV exports of untrusted communication text."""
import csv
import os
import tempfile
from pathlib import Path


def safe_cell(value):
    if isinstance(value, str) and (value.startswith(('\t','\r','\n',"'")) or value.lstrip().startswith(('=','+','-','@'))):
        return "'" + value
    return value


def write_csv(path, headers, rows):
    target = Path(path)
    fd, tmp = tempfile.mkstemp(prefix='.nexus-csv-', suffix='.part', dir=target.parent)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8-sig', newline='') as f:
            writer = csv.writer(f)
            writer.writerow(headers)
            for row in rows:
                writer.writerow([safe_cell(v) for v in row])
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, target)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
