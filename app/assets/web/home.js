(function () {
  'use strict';
  var A = window.Android || {};
  var S = { models: [], prefs: {}, selected: '', running: false, canOverlay: true, version: '' };
  var el = function (id) { return document.getElementById(id); };

  /* ---- 悬浮窗模式：拖动移动 / 四角改大小 ---- */
  var OV = /(^|[?&])overlay=1/.test(location.search);
  function drag(node, cb) {
    var lx = 0, ly = 0, on = false;
    node.addEventListener('pointerdown', function (e) {
      on = true; lx = e.clientX; ly = e.clientY;
      try { node.setPointerCapture(e.pointerId); } catch (err) {}
      e.preventDefault();
    });
    node.addEventListener('pointermove', function (e) {
      if (!on) return;
      var dx = e.clientX - lx, dy = e.clientY - ly;
      lx = e.clientX; ly = e.clientY;
      cb(dx, dy);
    });
    node.addEventListener('pointerup', function () { on = false; });
    node.addEventListener('pointercancel', function () { on = false; });
  }
  function initOverlayChrome() {
    if (!OV) return;
    var bar = el('ovbar');
    if (bar) bar.style.display = 'flex';
    var grips = document.querySelectorAll('.ovgrip');
    for (var i = 0; i < grips.length; i++) grips[i].style.display = 'block';
    var x = el('ovclose');
    if (x) x.onclick = function () { try { A.closeSettings(); } catch (e) {} };
    if (bar) drag(bar, function (dx, dy) { try { A.moveBy(dx, dy); } catch (e) {} });
    for (var k = 0; k < grips.length; k++) {
      (function (g) {
        var edge = g.getAttribute('data-edge');
        drag(g, function (dx, dy) { try { A.resizeBy(edge, dx, dy); } catch (e) {} });
      })(grips[k]);
    }
  }

  function render() {
    var pill = el('statusPill');
    if (S.running) { pill.textContent = '桌宠运行中'; pill.className = 'pill on'; }
    else { pill.textContent = '未启动'; pill.className = 'pill'; }
    el('ver').textContent = 'v' + (S.version || '');
    el('permBanner').style.display = S.canOverlay ? 'none' : 'flex';
    if (!S.canOverlay) { el('permBanner').innerHTML = '<span>还没授予「显示在其他应用上层」，桌宠没法浮在桌面上。</span><button id="btnPerm">去授权</button>'; var pb = el('btnPerm'); if (pb) pb.onclick = function(){ try { A.overlaySettings(); } catch(e){} }; }

    var box = el('models');
    box.innerHTML = '';
    var list = S.models || [];
    var cur = null;
    for (var i = 0; i < list.length; i++) {
      var m = list[i];
      if (m.id === S.selected) cur = m;
      var b = document.createElement('button');
      b.className = 'model' + (m.id === S.selected ? ' sel' : '');
      var img = m.thumbUrl
        ? '<img src="' + m.thumbUrl + '" alt="" onerror="this.style.display=\'none\'">'
        : '<div class="ph">🐱</div>';
      b.innerHTML = img
        + '<span class="tag">' + (m.builtin ? '内置' : '导入') + '</span>'
        + '<b></b><small></small>';
      b.querySelector('b').textContent = m.name || m.id;
      b.querySelector('small').textContent = m.subtitle || '';
      if (!m.builtin) {
        var del = document.createElement('span');
        del.className = 'model-del';
        del.textContent = '删';
        del.title = '删除模型';
        /* 注意：del 在 for 循环里是 var，闭包里直接用它只会拿到最后一张卡的按钮，
           所以按钮节点也要当参数传进来（之前就因为这个，点清宵的“删”会显示到千咲那格） */
        del.onclick = (function (id, name, node, btn) {
          return function (ev) {
            ev.stopPropagation();
            if (node._armed) {
              node._armed = false;
              btn.textContent = '删';
              try { A.deleteModel(id); } catch (e) {}
              setTimeout(refresh, 300);
            } else {
              node._armed = true;
              btn.textContent = '确认?';
              setTimeout(function () { node._armed = false; btn.textContent = '删'; }, 3000);
            }
          };
        })(m.id, m.name || m.id, b, del);
        b.appendChild(del);
      }
      b.onclick = (function (id) {
        return function () {
          S.selected = id;
          render();
          try { A.select(id); } catch (e) {}
          setTimeout(refresh, 400);
        };
      })(m.id);
      box.appendChild(b);
    }
    if (!list.length) {
      var hint = document.createElement('div');
      hint.className = 'empty-hint';
      hint.innerHTML = '还没有模型 —— 点下面「导入模型」，选一个 Live2D 的 zip 或 model3.json 目录';
      box.appendChild(hint);
    }
    var add = document.createElement('button');
    add.className = 'model add';
    add.innerHTML = '<span>＋</span>导入模型<small style="color:var(--dim-2);font-size:10px">zip / model3.json 目录</small>';
    add.onclick = function () { try { A.importModel(); } catch (e) {} };
    box.appendChild(add);

    if (cur && cur.thumbUrl) {
      el('heroIcon').src = cur.thumbUrl;
      el('heroIcon').style.display = '';
      try { window.Theme && Theme.accentFrom(cur.thumbUrl); } catch (e) {}
    } else {
      el('heroIcon').style.display = 'none';
    }

    var p = S.prefs || {};
    var sc = Math.round((p.scale || 1) * 100);
    var al = Math.round((p.alpha === undefined ? 1 : p.alpha) * 100);
    el('scale').value = sc; el('scaleVal').textContent = sc + '%';
    el('alpha').value = al; el('alphaVal').textContent = al + '%';
    el('mirror').checked = !!p.mirror;
    el('follow').checked = p.follow !== false;
    el('autoIdle').checked = !!p.autoIdle;
    el('tapReact').checked = p.tapReact !== false;
    el('faceTrack').checked = !!p.faceTrack;
    el('rawTouch').checked = !!p.rawTouch;
    el('perfMode').checked = !!p.perfMode;
    el('shizukuHint').textContent = S.shizuku
      ? 'Shizuku 已授权 · 游戏里也会跟着手指'
      : '需要 Shizuku 正在运行并授权';
    el('passthrough').checked = !!p.passthrough;
    el('lock').checked = !!p.lock;
    el('globalFollow').checked = p.globalFollow !== false;
    var a11y = !!S.a11y;
    var a11yOk = a11y && (S.a11yConnected !== false);
    if (a11y && !a11yOk) {
      el('permBanner').style.display = 'flex';
      el('permBanner').innerHTML = '<span>无障碍服务掉线了（设置里还开着，但服务没跑）。</span><button id="btnA11yFix">去修复</button>';
      var fx = el('btnA11yFix');
      if (fx) fx.onclick = function () { try { A.a11y(); } catch (e) {} };
    }
    el('a11yHint').textContent = a11yOk
      ? '已开启 · 你点哪里，它就看向哪里'
      : (a11y ? '服务掉线了，点右边去重新开启' : '未开启，点「去开启」授权无障碍');
    el('btnA11y').style.display = a11y ? 'none' : 'inline-block';

    var btn = el('btnStart');
    if (S.running) { btn.textContent = '停止桌宠'; btn.className = 'btn primary stop'; }
    else { btn.textContent = '启动桌宠'; btn.className = 'btn primary'; }
  }

  function refresh() {
    try { window.Home.setState(A.state()); } catch (e) { try { A.log('refresh: ' + e); } catch (x) {} }
  }

  /* 服务是异步起来的：按钮/状态先按“跑着/没跑”对一次，对了就停。
     不这么补的话，自启完页面还停在“启动桌宠 / 未启动” */
  var polling = false;
  function pollState(n) {
    if (n <= 0 || S.running) return;
    if (polling) return;
    polling = true;
    setTimeout(function () {
      if (!document.hidden) refresh();
      polling = false;
      if (!S.running) pollState(n - 1);
    }, 700);
  }

  var sT = null, aT = null;
  function bind() {
    el('scale').addEventListener('input', function () {
      var v = +this.value;
      el('scaleVal').textContent = v + '%';
      clearTimeout(sT);
      sT = setTimeout(function () { try { A.setNum('scale', v / 100); } catch (e) {} }, 120);
    });
    el('alpha').addEventListener('input', function () {
      var v = +this.value;
      el('alphaVal').textContent = v + '%';
      clearTimeout(aT);
      aT = setTimeout(function () { try { A.setNum('alpha', v / 100); } catch (e) {} }, 90);
    });
    ['mirror', 'follow', 'autoIdle', 'passthrough', 'lock', 'globalFollow', 'tapReact', 'faceTrack', 'rawTouch', 'perfMode'].forEach(function (k) {
      el(k).addEventListener('change', function () {
        try { A.setFlag(k, this.checked); } catch (e) {}
      });
    });
    el('btnStart').addEventListener('click', function () {
      try {
        if (S.running) A.stop(); else A.start();
      } catch (e) {}
      setTimeout(refresh, 900);
      pollState(8);
    });
    el('btnPanel').onclick = function () { try { A.panel(); } catch (e) {} };
    el('btnImport').onclick = function () { try { A.importModel(); } catch (e) {} };
    el('btnOverlay').onclick = function () { try { A.overlaySettings(); } catch (e) {} };
    el('btnDiag').onclick = function () { try { A.diagNow(); } catch (e) {} };
    el('btnReset').onclick = function () { try { A.reset(); } catch (e) {} };
    var bp = el('btnPerm');
    if (bp) bp.onclick = function () { try { A.overlaySettings(); } catch (e) {} };
    el('btnA11y').onclick = function () { try { A.a11y(); } catch (e) {} };
  }

  window.Home = {
    setState: function (json) {
      try { S = JSON.parse(json); } catch (e) { return; }
      try { window.Theme && Theme.applyState(S); } catch (e) {}
      render();
    },
    refresh: refresh,
    back: function () {}
  };

  initOverlayChrome();
  bind();
  refresh();
  pollState(6);
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden) refresh();
  });
})();
