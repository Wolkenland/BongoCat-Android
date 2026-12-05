(function () {
  'use strict';
  var A = window.Android || {};
  var S = { models: [], prefs: {}, selected: '', hidden: false, a11y: false };
  var tab = 'expr';
  var query = '';
  var lastScroll = 0;
  var pinned = {};          // file -> true：长按固定住的动作
  var motionByFile = {};    // file -> 动作定义（含 opposite）
  var closingSet = {};      // file -> true：这个是某个“出现”动作的“关闭/消失”动作

  function el(id) { return document.getElementById(id); }

  function mk(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }
  function makeChip(label, hotkey, onClick) {
    var b = mk('button', 'chip', label || '');
    if (hotkey) b.appendChild(mk('i', '', hotkey));
    b.onclick = function () { try { onClick(b); } catch (e) {} };
    return b;
  }
  function flash(node) {
    if (!node) return;
    node.classList.add('flash');
    setTimeout(function () { node.classList.remove('flash'); }, 160);
  }
  function current() {
    var list = S.models || [];
    for (var i = 0; i < list.length; i++) if (list[i].id === S.selected) return list[i];
    return list[0] || { name: '桌宠', expressions: [], motions: [] };
  }
  function p(key, def) {
    var v = S.prefs ? S.prefs[key] : undefined;
    return (v === undefined || v === null) ? def : v;
  }
  function load() {
    try {
      var st = JSON.parse(A.state() || '{}');
      S = st;
      if (!S.models) S.models = [];
      if (!S.prefs) S.prefs = {};
      render();
    } catch (e) { try { A.log('panel load fail ' + e); } catch (err) {} }
  }


  function render() {
    var m = current();
    try {
      if (window.Theme) {
        Theme.applyState(S);
        if (m.thumbUrl) Theme.accentFrom(m.thumbUrl);
      }
    } catch (e) {}
    var list = document.querySelectorAll('.nav-item');
    for (var i = 0; i < list.length; i++) {
      list[i].className = list[i].getAttribute('data-tab') === tab ? 'nav-item active' : 'nav-item';
    }
    var lock = !!p('lock', false);
    el('btnLock').textContent = lock ? '位置已锁' : '位置未锁';
    el('btnLock').className = lock ? 'chipbtn on' : 'chipbtn';
    el('btnHide').textContent = S.hidden ? '显示' : '隐藏';
    el('footNote').textContent = (m.name || '桌宠') + ' · '
      + ((m.expressions || []).length) + ' 表情 / ' + ((m.motions || []).length) + ' 动作';

    var body = el('body');
    body.innerHTML = '';
    /* 每次换页/换标签让内容重新浮一下 */
    body.classList.remove('enter');
    void body.offsetWidth;
    body.classList.add('enter');
    if (tab === 'expr') grid(body, m, 'expr');
    else if (tab === 'motion') grid(body, m, 'motion');
    else if (tab === 'display') display(body);
    else model(body, m);
  }

  function grid(body, m, kind) {
    var activeMap = {};
    var activeM = '';
    var activeList = [];
    if (kind === 'motion') {
      try { activeList = JSON.parse(A.activeEffects() || '[]'); } catch (e) {}
    }
    if (kind === 'expr') {
      try { JSON.parse(A.activeExprs() || '[]').forEach(function (f) { activeMap[f] = true; }); } catch (e) {}
      /* 表情改成一律单选，原来那行说明也去掉了 */
    }
    var input = mk('input', 'search');
    input.placeholder = kind === 'expr' ? '搜索表情（脸红 / 爱心 / 星星眼…）' : '搜索动作';
    input.value = query;
    input.oninput = function () { query = this.value.trim(); paint(); };
    body.appendChild(input);

    if (kind === 'motion') {
      motionByFile = {};
      closingSet = {};
      var allM = m.motions || [];
      for (var a = 0; a < allM.length; a++) {
        if (allM[a].file) motionByFile[allM[a].file] = allM[a];
      }
      for (var b = 0; b < allM.length; b++) {
        if (allM[b].opposite) closingSet[allM[b].opposite] = true;
      }
      try { JSON.parse(A.activeEffects() || '[]').forEach(function (f) { pinned[f] = true; }); } catch (e) {}
      /* 一次性动画（吹风扇 / 吃百奇 / 语音）没有对应的“消失”，不该被固定住：
         以前误固定住的蓝色在这儿顺手清掉 */
      for (var f2 in pinned) {
        var mm2 = motionByFile[f2];
        if (!mm2 || !mm2.opposite) {
          delete pinned[f2];
          try { A.toggleEffect(f2, false, true, false); } catch (e) {}
        }
      }
    }

    var g = mk('div', 'grid');
    body.appendChild(g);
    paint();

    function paint() {
      g.innerHTML = '';
      var items = (kind === 'expr' ? m.expressions : m.motions) || [];
      var shown = 0;
      for (var i = 0; i < items.length; i++) {
        (function (item) {
          var name = item.name || item.file || '';
          if (query && name.toLowerCase().indexOf(query.toLowerCase()) < 0) return;
          shown++;
          var chip = makeChip(name, item.hotkey || '', function (node) {
            /* 点一下不做事：表情和动作一样，长按 0.5 秒才切 */
          });
          chip.setAttribute('data-file', item.file || '');
          chip.setAttribute('data-kind', kind);
          if (kind === 'expr') {
            if (activeMap[item.file]) chip.classList.add('active');
            bindExprHold(chip, item);
          }
          if (kind === 'motion') {
            if (item.file && pinned[item.file]) {
              chip._pinned = true;
              chip.classList.add('active');
            }
            bindHold(chip, item);
          }
          g.appendChild(chip);
        })(items[i]);
      }
      if (!shown) g.appendChild(mk('div', 'empty', '没有匹配的' + (kind === 'expr' ? '表情' : '动作')));
    }
  }

  /* 动作格子分三类：
       出现（有配对）  按住预览 · 长按 0.5 秒固定住（常亮）
       关闭（有配对）  长按 0.5 秒才关（防误触）
       一次性动画      点一下播一遍（吹风扇 / 吃百奇 / 语音），不常亮、也不需要关 */
  var LONG_PRESS_MS = 500;
  var MOVE_TOLERANCE = 18;

  function motionMode(item) {
    if (!item || !item.file) return 'none';
    if (closingSet[item.file]) return 'close';
    if (item.opposite && item.hold !== false) return 'pin';
    return 'once';
  }

  function motionOf(file) { return motionByFile[file] || null; }

  function chipMarksUpdated() {
    var list = document.querySelectorAll('.chip[data-kind="motion"]');
    for (var i = 0; i < list.length; i++) {
      var f = list[i].getAttribute('data-file');
      var on = !!pinned[f];
      list[i]._pinned = on;
      if (on) list[i].classList.add('active');
      else list[i].classList.remove('active');
    }
  }

  function unpinFile(file) {
    if (!file) return;
    delete pinned[file];
    try { A.toggleEffect(file, false, true, false); } catch (e) {}
    chipMarksUpdated();
  }

  /* 这个“关闭”动作对应哪个固定住的“出现” */
  function pinnedTargetOf(file) {
    for (var f in pinned) {
      var m = motionOf(f);
      if (m && m.opposite === file) return f;
    }
    return null;
  }

  function pinFile(file) {
    pinned[file] = true;
    try { A.toggleEffect(file, true, true, false); } catch (e) {}
    chipMarksUpdated();
  }

  function doClose(item) {
    var target = pinnedTargetOf(item.file);
    if (target) unpinFile(target);           /* native 会顺着播这个“关闭”动作 */
    else { try { A.toggleEffect(item.file, true, false, true); } catch (e) {} }  /* 只播一遍 */
  }

  function motionDown(chip, item) {
    if (!item.file) return;
    var mode = motionMode(item);
    chip._mode = mode;
    chip._ds = Date.now();
    chip._moved = false;
    chip._long = false;
    chip._pinnedWasDown = !!pinned[item.file];

    if (mode === 'once') {                   /* 一次性动画：按下就播，播完自己收 */
      chip._ds = 0;
      try { A.toggleEffect(item.file, true, false, true); } catch (e) {}
      return;
    }

    if (mode === 'close') {                  /* 关闭也要长按，防误触 */
      chip.classList.add('holding');
      clearTimeout(chip._lt);
      chip._lt = setTimeout(function () {
        if (chip._moved || !chip._ds) return;
        chip._long = true;
        chip.classList.remove('holding');
        doClose(item);
      }, LONG_PRESS_MS);
      return;
    }

    /* 已经固定住的「出现」：按它自己不做任何事，只能靠对应的「消失」关 */
    if (chip._pinnedWasDown) {
      chip._ds = 0;
      return;
    }

    chip.classList.add('holding');
    try { A.toggleEffect(item.file, true, false, false); } catch (e) {}
    clearTimeout(chip._lt);
    chip._lt = setTimeout(function () {
      if (chip._moved || !chip._ds) return;
      chip._long = true;
      chip.classList.remove('holding');
      pinFile(item.file);
    }, LONG_PRESS_MS);
  }

  function motionUp(chip, item) {
    if (!item.file) return;
    clearTimeout(chip._lt);
    var wasDown = !!chip._ds;
    var isLong = !!chip._long;
    var moved = !!chip._moved;
    var mode = chip._mode || motionMode(item);
    chip._ds = 0;
    chip._moved = false;
    chip._mode = '';
    chip.classList.remove('holding');

    if (mode !== 'pin') return;              /* once / close 松手不再做别的 */
    if (moved || isLong || !wasDown) return;
    try { A.toggleEffect(item.file, false, false, false); } catch (e) {}   /* 预览结束 */
  }

  function bindHold(chip, item) {
    chip.addEventListener('touchstart', function (e) {
      var t = e.touches && e.touches[0];
      if (t) { chip._sx = t.clientX; chip._sy = t.clientY; }
      motionDown(chip, item);
    });
    chip.addEventListener('touchmove', function (e) {
      if (!chip._ds) return;
      var t = e.touches && e.touches[0];
      if (!t) return;
      if (Math.abs(t.clientY - (chip._sy || 0)) > MOVE_TOLERANCE
          || Math.abs(t.clientX - (chip._sx || 0)) > MOVE_TOLERANCE) {
        chip._moved = true;
        chip._ds = 0;
        clearTimeout(chip._lt);
        chip.classList.remove('holding');
        if (chip._mode === 'pin') {
          try { A.toggleEffect(item.file, false, false, false); } catch (e) {}
        }
      }
    });
    chip.addEventListener('touchend', function (e) {
      if (e.cancelable) e.preventDefault();
      motionUp(chip, item);
    });
    chip.addEventListener('touchcancel', function () {
      clearTimeout(chip._lt);
      var mode = chip._mode;
      chip._ds = 0;
      chip._mode = '';
      chip.classList.remove('holding');
      if (mode === 'pin' && !pinned[item.file]) {
        try { A.toggleEffect(item.file, false, false, false); } catch (e) {}
      }
    });
    chip.addEventListener('contextmenu', function (e) { e.preventDefault(); });
  }

  /* 表情：长按 0.5 秒才切换，点一下不做事（防误触） */
  function bindExprHold(chip, item) {
    chip.addEventListener('touchstart', function (e) {
      var t = e.touches && e.touches[0];
      if (t) { chip._sx = t.clientX; chip._sy = t.clientY; }
      chip._moved = false;
      chip._ds = Date.now();
      chip.classList.add('holding');
      clearTimeout(chip._lt);
      chip._lt = setTimeout(function () {
        if (chip._moved || !chip._ds) return;
        chip._ds = 0;
        chip.classList.remove('holding');
        try {
          A.toggleExpr(item.file);
          repaintExprs();
        } catch (e) {}
      }, LONG_PRESS_MS);
    });
    chip.addEventListener('touchmove', function (e) {
      if (!chip._ds) return;
      var t = e.touches && e.touches[0];
      if (!t) return;
      if (Math.abs(t.clientY - (chip._sy || 0)) > MOVE_TOLERANCE
          || Math.abs(t.clientX - (chip._sx || 0)) > MOVE_TOLERANCE) {
        chip._moved = true;
        chip._ds = 0;
        clearTimeout(chip._lt);
        chip.classList.remove('holding');
      }
    });
    chip.addEventListener('touchend', function (e) {
      if (e.cancelable) e.preventDefault();
      chip._ds = 0;
      clearTimeout(chip._lt);
      chip.classList.remove('holding');
    });
    chip.addEventListener('touchcancel', function () {
      chip._ds = 0;
      clearTimeout(chip._lt);
      chip.classList.remove('holding');
    });
    chip.addEventListener('contextmenu', function (e) { e.preventDefault(); });
  }

  /* 表情单选：切完按后台真实状态重画，被自动关掉的格子一起灭掉 */
  function repaintExprs() {
    var on = {};
    try { JSON.parse(A.activeExprs() || '[]').forEach(function (f) { on[f] = true; }); } catch (e) {}
    var list = document.querySelectorAll('.chip[data-kind="expr"]');
    for (var i = 0; i < list.length; i++) {
      var f = list[i].getAttribute('data-file');
      list[i].classList.toggle('active', !!on[f]);
    }
  }

  function row(label, hint) {
    var r = mk('div', 'win-row');
    var t = mk('div', 't');
    t.appendChild(mk('b', '', label));
    if (hint) t.appendChild(mk('small', '', hint));
    r.appendChild(t);
    return r;
  }

  function toggleRow(label, hint, key, value, onChange) {
    var r = row(label, hint);
    var sw = document.createElement('input');
    sw.type = 'checkbox';
    sw.className = 'sw';
    sw.checked = !!value;
    sw.onchange = function () {
      try { A.set(key, '' + sw.checked); } catch (e) {}
      if (onChange) onChange(sw.checked);
    };
    r.appendChild(sw);
    return r;
  }

  function sliderRow(label, hint, key, value, min, max) {
    var r = row(label, hint);
    var wrap = mk('div', 'row-r');
    var s = document.createElement('input');
    s.type = 'range';
    s.min = min; s.max = max;
    s.value = Math.round(value * 100);
    var v = mk('span', 'val', s.value + '%');
    s.oninput = function () {
      v.textContent = this.value + '%';
      clearTimeout(s._t);
      s._t = setTimeout(function () { try { A.set(key, '' + (s.value / 100)); } catch (e) {} }, 120);
    };
    wrap.appendChild(s);
    wrap.appendChild(v);
    r.appendChild(wrap);
    return r;
  }

  function section(title) {
    var s = mk('div', 'sect');
    s.appendChild(mk('div', 'sect-title', title));
    return s;
  }

  function openA11y() {
    try { A.action('a11y'); } catch (e) {}
  }

  function display(body) {
    var s1 = section('模型设置');
    s1.appendChild(toggleRow('镜像模式', '把桌宠左右翻转', 'mirror', p('mirror', false)));
    body.appendChild(s1);

    var s2 = section('窗口设置');
    s2.appendChild(toggleRow('锁定位置', '锁住后拖不动，避免打游戏时误拖', 'lock', p('lock', false), function (v) {
      el('btnLock').textContent = v ? '位置已锁' : '位置未锁';
      el('btnLock').className = v ? 'chipbtn on' : 'chipbtn';
    }));
    s2.appendChild(toggleRow('性能模式', '切换为低分辨率、关物理演算，换取更流畅（会切换后重载桌宠）', 'perfMode', p('perfMode', false)));
    s2.appendChild(toggleRow('窗口穿透', '桌宠只当装饰不挡操作；开启后拖 ✥ 握把可移动，双击 ✥ 打开本面板', 'passthrough', p('passthrough', false)));
    s2.appendChild(sliderRow('窗口尺寸', '桌宠在屏幕上占多大', 'scale', p('scale', 1), 30, 220));
    s2.appendChild(sliderRow('不透明度', '摸鱼时调低一点', 'alpha', p('alpha', 1), 15, 100));
    body.appendChild(s2);

    var s3 = section('视线');
    s3.appendChild(toggleRow('视线跟随手指', '手指在桌宠上时，眼睛跟着动', 'follow', p('follow', true)));
    var a11y = !!S.a11y;
    var r = toggleRow('全局视线跟随', a11y
      ? '你点哪个 App 的哪里，它就看向哪里'
      : '未开启：点右边「去开启」授权无障碍', 'globalFollow', p('globalFollow', true), function (v) {
      if (v && !S.a11y) openA11y();
    });
    if (!a11y) {
      var btn = mk('button', 'miniBtn', '去开启');
      btn.style.marginLeft = '8px';
      btn.onclick = openA11y;
      r.appendChild(btn);
    }
    s3.appendChild(r);
    body.appendChild(s3);

    var s5 = section('面捕（前置摄像头）');
    s5.appendChild(toggleRow('开启面捕', '用前置摄像头追踪你的脸；会占用摄像头，画面不保存', 'faceTrack', p('faceTrack', false)));
    s5.appendChild(toggleRow('精确触摸跟随（Shizuku）', '游戏里也能逐点跟手，需要 Shizuku 授权', 'rawTouch', p('rawTouch', false)));
    s5.appendChild(toggleRow('面捕左右反向', '如果脸往右它却看左，打开这个', 'faceMirrorH', p('faceMirrorH', true)));
    s5.appendChild(toggleRow('面捕上下反向', '如果头往下它却抬头，打开这个', 'faceMirrorV', p('faceMirrorV', false)));
    body.appendChild(s5);

    var s4 = section('行为');
    s4.appendChild(toggleRow('单击桌宠卖萌', '点它会随机做一个动作', 'tapReact', p('tapReact', true)));
    s4.appendChild(toggleRow('自动换表情 / 动作', '隔一段时间自动换；关掉就保持你选的那个', 'autoIdle', p('autoIdle', false)));
    body.appendChild(s4);
  }

  function model(body, m) {
    var s = section('切换模型');
    var g = mk('div', 'grid');
    g.style.gridTemplateColumns = 'repeat(2, 1fr)';
    (S.models || []).forEach(function (mm) {
      var chip = makeChip(mm.name || mm.id, mm.builtin ? '内置' : '导入', function (node) {
        flash(node);
        try { A.action('model:' + mm.id); } catch (e) {}
        setTimeout(load, 900);
      });
      if (mm.id === S.selected) chip.classList.add('active');
      g.appendChild(chip);
    });
    s.appendChild(g);
    body.appendChild(s);

    var s2 = section('当前模型');
    s2.appendChild(mk('div', 'win-row', (m.name || '') + ' · ' + ((m.expressions || []).length)
      + ' 表情 / ' + ((m.motions || []).length) + ' 动作'));
    body.appendChild(s2);

    var s3 = section('模型管理');
    (S.models || []).forEach(function (mm) {
      var row = mk('div', 'win-row');
      var t = mk('div', 't');
      t.appendChild(mk('b', '', mm.name || mm.id));
      t.appendChild(mk('small', '', mm.builtin ? '内置模型（不可删除）' : '导入模型'));
      row.appendChild(t);
      if (!mm.builtin) {
        var del = mk('button', 'chipbtn danger', '删除');
        del.onclick = function () {
          if (del._armed) {
            del._armed = false;
            try { A.deleteModel(mm.id); } catch (e) {}
            setTimeout(function () { load(); }, 400);
          } else {
            del._armed = true;
            del.textContent = '确认删除？';
            setTimeout(function () { del._armed = false; del.textContent = '删除'; }, 3000);
          }
        };
        row.appendChild(del);
      }
      s3.appendChild(row);
    });
    if (!(S.models || []).length) {
      s3.appendChild(mk('div', 'win-row', '还没有模型，点下方「导入模型」添加（zip / model3.json 目录）'));
    }
    body.appendChild(s3);
  }

  function bind() {
    var list = document.querySelectorAll('.nav-item');
    for (var i = 0; i < list.length; i++) {
      list[i].onclick = function () {
        tab = this.getAttribute('data-tab');
        query = '';
        render();
      };
    }
    el('body').addEventListener('scroll', function () { lastScroll = Date.now(); }, true);
    el('close').onclick = function () { try { A.action('close'); } catch (e) {} };
    el('btnLock').onclick = function () {
      var v = !p('lock', false);
      try { A.set('lock', '' + v); } catch (e) {}
      S.prefs = S.prefs || {};
      S.prefs.lock = v;
      render();
      try { A.toast(v ? '位置已锁定' : '位置已解锁'); } catch (e) {}
    };
    el('btnResetAll').onclick = function () {
      try { A.resetAll(); } catch (e) {}
      render();
    };
    el('btnReset').onclick = function () {
      try { A.action('reset'); } catch (e) {}
      try { A.toast('表情已全部关闭'); } catch (e) {}
      if (tab === 'expr') render();
    };
    el('btnSettings').onclick = function () { try { A.action('settings'); } catch (e) {} };
    el('btnHide').onclick = function () {
      try {
        if (S.hidden) { A.action('show'); S.hidden = false; }
        else { A.action('hide'); S.hidden = true; }
        el('btnHide').textContent = S.hidden ? '显示' : '隐藏';
      } catch (e) {}
    };
    el('btnExit').onclick = function () {
      var b = el('btnExit');
      if (b.getAttribute('data-armed') === '1') { try { A.action('exit'); } catch (e) {} return; }
      b.setAttribute('data-armed', '1');
      b.textContent = '再点一次';
      setTimeout(function () { b.removeAttribute('data-armed'); b.textContent = '退出'; }, 2500);
    };
  }

  bind();
  load();
  try { A.log('panel rendered, models=' + (S.models || []).length + ' tab=' + tab); } catch (e) {}
})();
