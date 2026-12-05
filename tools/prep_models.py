#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把桌宠模型整理成 BongoCat 手机版可用的 assets（自动补全 Expressions / Motions 索引）。

- 把中文文件名改成 ASCII 文件名（避免 apk / WebView 路径编码问题），
  中文原名写进 _catalog.json 作为界面显示名。
- 原始 model3.json（DS 模型来自 VTube Studio，不带表情/动作索引）会被补全为
  *_bcm.model3.json。
"""
import json, os, re, shutil, sys, zipfile, glob

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, 'app', 'assets', 'models')
DS_MOUSE = '/sdcard/大肥鱼/work/mouse'
DS_FACE_ZIP = '/sdcard/大肥鱼/work/whale_pkg/DS面捕版.zip'
DS_FACE_DIR = '/sdcard/大肥鱼/work/face'
BONGO = '/tmp/bongocat/resources/assets/models'

INDEX = []

# 《按键表》里的热键，按表情/动作名对回模型文件，面板上做成徽标（对应原版“快捷键绑定行为”）
HOTKEYS = {
    '头顶鲸': 'Alt+1', '鲸鱼': 'Alt+1', '单边马尾': 'Alt+2', '发型切换': 'Alt+2',
    '头箍': 'Alt+3', '深色桌布': 'Alt+4',
    '鲸鱼放桌上': 'Del+1', '蛋包饭': 'Del+2', '番茄酱': 'Del+3',
    '自拍': 'Del+4', '自拍简单': 'Del+6', '手机换色': 'Del+4',
    '喵喵手~喵~动画': 'Del+7', '双手比耶': 'Del+9', '爱心眼': 'Alt+E',
    '吐舌': 'Ctrl+M', '巴菲': '×+3', '魔爪': '×+4', '魔爪换色': '×+5',
    '吹泡泡糖': 'Ctrl+PageUp',
    '悲伤': 'Alt+Q', '星星眼': 'Alt+W', '呆呆眼': 'Alt+R', '闭眼口水': 'Alt+T',
    '哭': 'Alt+Y', '开心兴奋': 'Alt+U', '晕晕': 'Alt+Q', '生气': 'Alt+O',
    '调皮': 'Alt+P', '阴暗': 'Alt+S', '脸红': 'Alt+D', '问号': 'Alt+F',
    '流汗': 'Alt+G', '感叹号': 'Alt+H', '圆眼镜': 'Alt+J', '方眼镜': 'Alt+K',
    '椭圆眼镜': 'Alt+L', '墨镜': 'Alt+Z', '情绪花花': 'Alt+X', '心跳': 'Alt+C',
    '猫猫贴纸': 'Alt+V', '兔兔贴纸': 'Alt+B', '蝴蝶结贴纸': 'Alt+N', '吐魂': 'Alt+M',
    '挤': 'Del+2', '撤回': 'Alt+8', '橡皮': 'Alt+9', '画笔': 'Alt+0',
    '点菜按下': 'Alt+5', '手机换色2': 'Del+4',
}


def rm(p):
    if os.path.isdir(p):
        shutil.rmtree(p)
    elif os.path.exists(p):
        os.remove(p)


def ensure_dir(p):
    os.makedirs(p, exist_ok=True)


def copy_file(src, dst):
    ensure_dir(os.path.dirname(dst))
    shutil.copy2(src, dst)


def slug(idx, prefix):
    return '%s%03d' % (prefix, idx)


def prepare_ds(src, out_id, display, subtitle, accent):
    """DS 鲸鱼娘：VTS 模型，表情/动作是散装文件，需要自动发现。"""
    dst = os.path.join(ASSETS, out_id)
    rm(dst)
    ensure_dir(dst)
    model = json.load(open(os.path.join(src, 'c_0120.model3.json'), encoding='utf-8'))
    refs = model['FileReferences']

    copy_file(os.path.join(src, refs['Moc']), os.path.join(dst, 'model.moc3'))
    copy_file(os.path.join(src, refs['Physics']), os.path.join(dst, 'physics3.json'))
    if 'DisplayInfo' in refs:
        copy_file(os.path.join(src, refs['DisplayInfo']), os.path.join(dst, 'cdi3.json'))
    tex_out = []
    for i, t in enumerate(refs['Textures']):
        name = 'texture_%02d.png' % i
        copy_file(os.path.join(src, t), os.path.join(dst, 'tex', name))
        tex_out.append('tex/' + name)

    # 表情：根目录全部 *.exp3.json
    exprs = []
    exps = sorted([f for f in glob.glob(os.path.join(src, '*.exp3.json'))])
    for i, f in enumerate(exps):
        label = os.path.basename(f)[:-len('.exp3.json')]
        file = slug(i, 'e') + '.exp3.json'
        copy_file(f, os.path.join(dst, file))
        exprs.append({'name': label, 'file': file, 'hotkey': HOTKEYS.get(label, '')})

    # 动作：motions/ 子目录
    motions = []
    idle_file = None
    mfiles = sorted(glob.glob(os.path.join(src, 'motions', '*.motion3.json')))
    k = 0
    for f in mfiles:
        label = os.path.basename(f)[:-len('.motion3.json')]
        raw = os.path.basename(f)[:-len('.motion3.json')]
        label = {'chuipaopao': '吹泡泡糖'}.get(raw, raw)
        if raw == 'idle':
            idle_file = 'idle.motion3.json'
            copy_file(f, os.path.join(dst, idle_file))
            continue
        file = slug(k, 'm') + '.motion3.json'
        k += 1
        copy_file(f, os.path.join(dst, file))
        motions.append({'name': label, 'file': file, 'group': 'Tap', 'index': len(motions), 'hotkey': HOTKEYS.get(label, '')})

    refs2 = {
        'Moc': 'model.moc3',
        'Textures': tex_out,
        'Physics': 'physics3.json',
        'DisplayInfo': 'cdi3.json',
        'Expressions': [{'Name': e['name'], 'File': e['file']} for e in exprs],
        'Motions': {},
    }
    if idle_file:
        refs2['Motions']['Idle'] = [{'File': idle_file, 'FadeInTime': 0.3, 'FadeOutTime': 0.3}]
    if motions:
        refs2['Motions']['Tap'] = [{'File': m['file'], 'FadeInTime': 0.3, 'FadeOutTime': 0.3}
                                   for m in motions]
    out_model = {'Version': 3, 'FileReferences': refs2, 'Groups': model.get('Groups', []),
                 'HitAreas': []}
    json.dump(out_model, open(os.path.join(dst, 'model3.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)

    # 缩略图
    for cand in ('icon.png', 'cover.png'):
        p = os.path.join(src, cand)
        if os.path.isfile(p):
            copy_file(p, os.path.join(dst, 'thumb.png'))
            break

    cat = {
        'id': out_id,
        'name': display,
        'subtitle': subtitle,
        'accent': accent,
        'model': 'model3.json',
        'thumb': 'thumb.png',
        'expressions': exprs,
        'motions': motions,
        'idle': bool(idle_file),
        'builtin': True,
    }
    json.dump(cat, open(os.path.join(dst, '_catalog.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)
    INDEX.append({k: cat[k] for k in ('id', 'name', 'subtitle', 'accent', 'thumb', 'builtin')})
    print('DS  ->', out_id, 'expressions:', len(exprs), 'motions:', len(motions), 'idle:', bool(idle_file))


def prepare_bongo(src, out_id, display, subtitle, accent, motion_labels):
    """BongoCat 内置猫（MIT 资源）：保留官方 model3.json，去掉声音字段。"""
    dst = os.path.join(ASSETS, out_id)
    rm(dst)
    ensure_dir(dst)
    model = json.load(open(os.path.join(src, 'cat.model3.json'), encoding='utf-8'))
    refs = model['FileReferences']

    copy_file(os.path.join(src, refs['Moc']), os.path.join(dst, 'model.moc3'))
    if refs.get('Physics'):
        copy_file(os.path.join(src, refs['Physics']), os.path.join(dst, 'physics3.json'))
    if refs.get('DisplayInfo'):
        copy_file(os.path.join(src, refs['DisplayInfo']), os.path.join(dst, 'cdi3.json'))
    tex_out = []
    for i, t in enumerate(refs['Textures']):
        name = 'texture_%02d.png' % i
        copy_file(os.path.join(src, t), os.path.join(dst, 'tex', name))
        tex_out.append('tex/' + name)

    exprs = []
    for i, e in enumerate(refs.get('Expressions', [])):
        file = slug(i, 'e') + '.exp3.json'
        copy_file(os.path.join(src, e['File']), os.path.join(dst, file))
        exprs.append({'name': '表情 %d' % (i + 1), 'file': file, 'hotkey': ''})

    motions = []
    refs2 = {'Moc': 'model.moc3', 'Textures': tex_out,
             'Expressions': [{'Name': e['name'], 'File': e['file']} for e in exprs],
             'Motions': {}}
    if refs.get('Physics'):
        refs2['Physics'] = 'physics3.json'
    if refs.get('DisplayInfo'):
        refs2['DisplayInfo'] = 'cdi3.json'
    k = 0
    for group, items in refs.get('Motions', {}).items():
        out = []
        for idx_in_group, it in enumerate(items):
            label = motion_labels[k] if k < len(motion_labels) else ('动作 %d' % (k + 1))
            file = slug(k, 'm') + '.motion3.json'
            k += 1
            copy_file(os.path.join(src, it['File']), os.path.join(dst, file))
            out.append({'File': file, 'FadeInTime': 0.2, 'FadeOutTime': 0.2})
            # 分组名和组内索引必须和 model3 一致，否则 motion() 会抛异常
            motions.append({'name': label, 'file': file, 'group': group,
                            'index': idx_in_group, 'hotkey': HOTKEYS.get(label, '')})
        refs2['Motions'][group] = out
    out_model = {'Version': 3, 'FileReferences': refs2,
                 'Groups': model.get('Groups', []), 'HitAreas': []}
    json.dump(out_model, open(os.path.join(dst, 'model3.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)

    for cand in ('resources/cover.png', 'cover.png', 'icon.png'):
        p = os.path.join(src, cand)
        if os.path.isfile(p):
            copy_file(p, os.path.join(dst, 'thumb.png'))
            break
    cat = {'id': out_id, 'name': display, 'subtitle': subtitle, 'accent': accent,
           'model': 'model3.json', 'thumb': 'thumb.png',
           'expressions': exprs, 'motions': motions, 'idle': False, 'builtin': True}
    json.dump(cat, open(os.path.join(dst, '_catalog.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)
    INDEX.append({k: cat[k] for k in ('id', 'name', 'subtitle', 'accent', 'thumb', 'builtin')})
    print('CAT ->', out_id, 'expressions:', len(exprs), 'motions:', len(motions))



DEEPSEEK_ZIP = '/root/.dsh/attachments/v1/files/66/66e3a77c355c3eb0b997c917f8926ef079b25a245bb997aad47950b695732192/Deepseek-standard-mode-v1.1.0.zip'


def prepare_deepseek():
    """DeepSeek 蓝色大肥鱼（BongoCat 自定义角色，Cubism 6 导出）。

    moc3 版本字节是 6，而内置的 Cubism Web Core 4.2.2 最高只认 4；
    实测把版本字节降成 4 后 Core 能正确解析（参数/图层/画布都正常），
    所以这里做一个降版本副本，并注明原版本。
    """
    import subprocess, tempfile
    src = 'Deepseek桌宠/img/standard/cat_model/'
    dst = os.path.join(ASSETS, 'deepseek')
    rm(dst)
    ensure_dir(dst)
    z = zipfile.ZipFile(DEEPSEEK_ZIP)

    moc = bytearray(z.read(src + 'deepseek.moc3'))
    moc_ver = moc[4]
    if moc_ver > 4:
        moc[4] = 4
    open(os.path.join(dst, 'model.moc3'), 'wb').write(moc)

    copy_file_bytes = lambda name, out: open(os.path.join(dst, out), 'wb').write(z.read(src + name))
    copy_file_bytes('deepseek.physics3.json', 'physics3.json')
    copy_file_bytes('deepseek.cdi3.json', 'cdi3.json')

    # 贴图保留原图（不缩放），保证清晰度
    tex = z.read(src + 'deepseek.4096/texture_00.png')
    open(os.path.join(dst, 'texture_00.png'), 'wb').write(tex)

    exprs = []
    for name, label in [('Bowl', '盆'), ('Glasses', '眼镜'),
                        ('StickyNotes', '便签'), ('Egg', '彩蛋')]:
        open(os.path.join(dst, name + '.exp3.json'), 'wb').write(
            z.read(src + name + '.exp3.json'))
        exprs.append({'name': label, 'file': name + '.exp3.json', 'hotkey': ''})

    motions = []
    for i, (name, label) in enumerate([('Hello', '打招呼'), ('Heart', '冒爱心'),
                                       ('Surprised', '惊讶'), ('Sweat', '流汗')]):
        open(os.path.join(dst, name + '.motion3.json'), 'wb').write(
            z.read(src + name + '.motion3.json'))
        sound = {'Hello': 'Hello.mp3', 'Surprised': 'Bingbingbing.mp3'}.get(name, '')
        motions.append({'name': label, 'file': name + '.motion3.json',
                        'group': 'CAT_motion_lock', 'index': i, 'hotkey': '',
                        'sound': sound})

    model = {
        'Version': 3,
        'FileReferences': {
            'Moc': 'model.moc3',
            'Textures': ['texture_00.png'],
            'Physics': 'physics3.json',
            'DisplayInfo': 'cdi3.json',
            'Expressions': [{'Name': e['name'], 'File': e['file']} for e in exprs],
            'Motions': {
                'CAT_motion_lock': [
                    {'File': 'Hello.motion3.json', 'Sound': 'Hello.mp3',
                     'FadeInTime': 0, 'FadeOutTime': 0},
                    {'File': 'Heart.motion3.json', 'FadeInTime': 0, 'FadeOutTime': 0},
                    {'File': 'Surprised.motion3.json', 'Sound': 'Bingbingbing.mp3',
                     'FadeInTime': 0, 'FadeOutTime': 0},
                    {'File': 'Sweat.motion3.json', 'FadeInTime': 0, 'FadeOutTime': 0},
                ]
            },
        },
        'Groups': [{'Target': 'Parameter', 'Name': 'EyeBlink',
                    'Ids': ['ParamEyeLOpen', 'ParamEyeROpen']}],
        'HitAreas': [],
    }
    json.dump(model, open(os.path.join(dst, 'model3.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)

    for snd in ['Hello.mp3', 'Bingbingbing.mp3']:
        try:
            open(os.path.join(dst, snd), 'wb').write(z.read(src + snd))
        except Exception:
            pass

    cover = z.read(src + 'resources/cover.png')
    open(os.path.join(dst, 'thumb.png'), 'wb').write(cover)

    cat = {
        'id': 'deepseek', 'name': 'DeepSeek 蓝色大肥鱼',
        'subtitle': 'BongoCat 自定义角色 · 赤风RED / EmoteLab',
        'accent': '#4d6bfe', 'model': 'model3.json', 'thumb': 'thumb.png',
        'expressions': exprs, 'motions': motions, 'idle': False,
        'builtin': True, 'mocVersion': moc_ver,
    }
    json.dump(cat, open(os.path.join(dst, '_catalog.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)
    INDEX.append({k: cat[k] for k in ('id', 'name', 'subtitle', 'accent', 'thumb', 'builtin')})
    print('DEEPSEEK -> deepseek (moc3 v%d -> v4) expressions: %d motions: %d'
          % (moc_ver, len(exprs), len(motions)))



QIANXIAO_ZIP = ('/root/.dsh/attachments/v1/files/90/'
                '9077f26bba5a6bc2abd03c98141cd5784370d3dd0d6b1a5f2878e38043a25257/千咲-带表情版.zip')
QX_COVER = '/tmp/qx_cover.png'

QX_PAIRS = {
    'jpxs': 'jpcx', 'jpcx': 'jpxs',
    'mmcx': 'mmxs', 'mmxs': 'mmcx',
    'ejcx': 'ejxs', 'ejxs': 'ejcx',
    'yjcx': 'yjxs', 'yjxs': 'yjcx',
    'dyj': 'zyj', 'zyj': 'dyj',
    'xxcx': 'xxxs', 'xxxs': 'xxcx',
    'bmcx': 'bmxs', 'bmxs': 'bmcx',
    'bzcx': 'bzxs', 'bzxs': 'bzcx',
    'lhcx': 'lhxs', 'lhxs': 'lhcx',
    'lheicx': 'lheixs', 'lheixs': 'lheicx',
    'ywcx': 'ywxs', 'ywxs': 'ywcx',
}

QX_MOTION_NAMES = {
    'jpxs': '键盘消失', 'jpcx': '键盘出现',
    'mmcx': '猫咪形态', 'mmxs': '猫咪形态消失',
    'ejcx': '耳机出现', 'ejxs': '耳机消失',
    'yjcx': '眼镜出现', 'dyj': '戴眼镜', 'zyj': '摘眼镜', 'yjxs': '眼镜消失',
    'xxcx': '星星出现', 'xxxs': '星星消失',
    'bmcx': '抱猫出现', 'bmxs': '抱猫消失',
    'bzcx': '波仔出现', 'bzxs': '波仔消失',
    'fs': '吹风扇', 'cbq': '吃百奇',
    'lhcx': '脸红出现', 'lhxs': '脸红消失',
    'lheicx': '脸黑出现', 'lheixs': '脸黑消失',
    'ywcx': '疑问出现', 'ywxs': '疑问消失',
    'yy1': '语音 1', 'yy2': '语音 2', 'yy3': '语音 3',
}


def prepare_qianxiao():
    """千咲（BongoCat 自定义角色，带表情版）：贴图 8192 降到 2048。"""
    import subprocess, tempfile
    src = 'A-千咲/img/standard/cat_model/'
    dst = os.path.join(ASSETS, 'qianxiao')
    rm(dst)
    ensure_dir(dst)
    z = zipfile.ZipFile(QIANXIAO_ZIP)

    for a, b in [('cat.moc3', 'model.moc3'),
                 ('cat.physics3.json', 'physics3.json'),
                 ('cat.cdi3.json', 'cdi3.json')]:
        open(os.path.join(dst, b), 'wb').write(z.read(src + a))

    # 贴图保留原图（8192），保证清晰度
    tex = z.read(src + 'cat.8192/texture_00.png')
    open(os.path.join(dst, 'texture_00.png'), 'wb').write(tex)

    model = json.loads(z.read(src + 'cat.model3.json').decode('utf-8-sig'))
    # 资源包 config.json 里按键顺序对应的真实表情名（model3 里的顺序标错了）
    QX_EXPR_NAMES = ['默认', '高光消失', '哭泣眼', '眯眯眼', '呆呆眼', '生气眼']
    exprs = []
    for i, e in enumerate(model['FileReferences'].get('Expressions', [])):
        name = QX_EXPR_NAMES[i] if i < len(QX_EXPR_NAMES) else e['Name']
        f = e['File']
        open(os.path.join(dst, f), 'wb').write(z.read(src + f))
        exprs.append({'name': name, 'file': f, 'hotkey': ''})

    motions = []
    files = []
    for grp, arr in (model['FileReferences'].get('Motions') or {}).items():
        for item in arr:
            files.append(item['File'])
    seen = set()
    all_files = []
    for f in files:
        if f in seen: continue
        seen.add(f)
        open(os.path.join(dst, f), 'wb').write(z.read(src + f))
        all_files.append(f)
    keep = {
        'jpxs': ('隐藏键盘', 'jpcx'),
        'mmcx': ('猫咪形态', 'mmxs'),
        'ejcx': ('耳机', 'ejxs'),
        'yjcx': ('眼镜', 'yjxs'),
        'dyj': ('戴眼镜', 'zyj'),
        'xxcx': ('星星', 'xxxs'),
        'bmcx': ('抱猫', 'bmxs'),
        'bzcx': ('波仔', 'bzxs'),
        'lhcx': ('脸红', 'lhxs'),
        'lheicx': ('脸黑', 'lheixs'),
        'ywcx': ('疑问', 'ywxs'),
        'fs': ('吹风扇', ''),
        'cbq': ('吃百奇', ''),
        'yy1': ('语音 1', ''),
        'yy2': ('语音 2', ''),
        'yy3': ('语音 3', ''),
    }
    for i, f in enumerate(all_files):
        code = f.replace('.motion3.json', '')
        if code not in keep: continue
        label, opp = keep[code]
        try:
            md = json.loads(z.read(src + f).decode('utf-8-sig'))
        except Exception:
            md = {}
        dur = float(md.get('Meta', {}).get('Duration', 2.0))
        pids = [cv.get('Id') for cv in md.get('Curves', [])
                if cv.get('Target') == 'Parameter' and cv.get('Id')]
        motions.append({'name': label, 'file': f, 'group': 'CAT_motion_lock',
                        'index': i, 'hotkey': '', 'duration': dur, 'params': pids,
                        'opposite': (opp + '.motion3.json') if opp else '',
                        'hold': bool(opp)})

    out_model = {
        'Version': 3,
        'FileReferences': {
            'Moc': 'model.moc3',
            'Textures': ['texture_00.png'],
            'Physics': 'physics3.json',
            'DisplayInfo': 'cdi3.json',
            'Expressions': [{'Name': e['name'], 'File': e['file']} for e in exprs],
            'Motions': {'CAT_motion_lock': [
                {'File': f, 'FadeInTime': 0, 'FadeOutTime': 0}
                for f in all_files]},
        },
        'Groups': model.get('Groups') or [],
        'HitAreas': [],
    }
    json.dump(out_model, open(os.path.join(dst, 'model3.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)

    if os.path.exists(QX_COVER):
        shutil.copyfile(QX_COVER, os.path.join(dst, 'thumb.png'))

    cat = {
        'id': 'qianxiao', 'name': '千咲',
        'subtitle': 'BongoCat 自定义角色 · 带表情版',
        'accent': '#e58fb8', 'model': 'model3.json', 'thumb': 'thumb.png',
        'expressions': exprs, 'motions': motions, 'idle': False, 'builtin': True,
        'exprExclusive': True, 'fps': 30, 'res': 3, 'ySign': -1,
    }
    json.dump(cat, open(os.path.join(dst, '_catalog.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)
    INDEX.append({k: cat[k] for k in ('id', 'name', 'subtitle', 'accent', 'thumb', 'builtin')})
    print('QIANXIAO -> qianxiao expressions: %d motions: %d' % (len(exprs), len(motions)))


def main():
    ensure_dir(ASSETS)
    if os.path.isdir(DS_FACE_DIR):
        rm(DS_FACE_DIR)
    ensure_dir(DS_FACE_DIR)
    with zipfile.ZipFile(DS_FACE_ZIP) as z:
        z.extractall(DS_FACE_DIR)

    if os.environ.get('BUILTIN_MODELS') != '1':
        json.dump({'models': []}, open(os.path.join(ASSETS, 'index.json'), 'w', encoding='utf-8'))
        print('builtin models: disabled (set BUILTIN_MODELS=1 to build)')
        return

    prepare_ds(DS_MOUSE, 'ds_mouse', 'DS 鲸鱼娘 · 鼠控版',
               'B站 @氵六青 · 视线跟随手指', '#3fa9f5')
    prepare_ds(DS_FACE_DIR, 'ds_face', 'DS 鲸鱼娘 · 面捕版',
               'B站 @氵六青 · 面捕调校版（手机暂无人脸追踪）', '#7fd1ff')
    prepare_bongo(os.path.join(BONGO, 'standard'), 'bongo_cat', 'Bongo Cat',
                  '原生桌面猫 · MIT 资源', '#e8b04b', ['敲键盘', '甩尾巴'])
    prepare_bongo(os.path.join(BONGO, 'keyboard'), 'bongo_keyboard', '键盘猫',
                  'BongoCat 官方键盘猫', '#c98a3a', ['敲键盘', '甩尾巴'])
    prepare_deepseek()
    prepare_qianxiao()
    prepare_bongo(os.path.join(BONGO, 'gamepad'), 'bongo_gamepad', '手柄猫',
                  'BongoCat 官方手柄猫', '#8b8be0', ['握住手柄', '甩尾巴'])

    json.dump({'models': INDEX}, open(os.path.join(ASSETS, 'index.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, indent=1)
    print('total models:', len(INDEX))


if __name__ == '__main__':
    main()
