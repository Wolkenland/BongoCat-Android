#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 aapt2 产出的 base.apk + classes.dex 重新打包（resources.arsc 不压缩，便于 4 字节对齐）。"""
import sys, zipfile

def main():
    base, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
    zin = zipfile.ZipFile(base, 'r')
    zout = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED)
    names = set()
    for item in zin.infolist():
        if item.filename in names:
            continue
        names.add(item.filename)
        data = zin.read(item.filename)
        zi = zipfile.ZipInfo(item.filename, item.date_time)
        zi.external_attr = item.external_attr
        zi.internal_attr = item.internal_attr
        zi.create_system = item.create_system
        if item.filename == 'resources.arsc':
            zi.compress_type = zipfile.ZIP_STORED
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, data)
    if 'classes.dex' not in names:
        with open(dex, 'rb') as f:
            d = f.read()
        zi = zipfile.ZipInfo('classes.dex')
        zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, d)
    zout.close()
    zin.close()
    print('packaged ->', out)

if __name__ == '__main__':
    main()
