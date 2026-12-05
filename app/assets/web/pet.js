(function () {
  'use strict';

  var A = window.Android || {};
  var meta = {};
  try { meta = JSON.parse(A.model() || '{}'); } catch (e) { meta = {}; }

  var app = null, model = null, ready = false, frames = 0;
  var exprState = {};   // file -> { params:[], w:0, target:1 }  （多表情叠加，VTS 式开关）
  // 手 / 指针（桌面版 BongoCat 用 ParamMouseX/Y 让猫爪跟鼠标）
  var cap = { mouse: false, mouseLeft: false };
  var pTx = 0, pTy = 0, pX = 0, pY = 0;
  var pressUntil = 0, scrollImp = 0, nodImp = 0, pressDip = 0;
  var mirror = !!meta.mirror;
  var follow = meta.follow !== false;
  var autoIdle = meta.autoIdle !== false;
  var alpha = (typeof meta.alpha === 'number') ? meta.alpha : 1;
  var randTimer = null, exprClearTimer = null;

  function log(s) { try { A.log(String(s)); } catch (e) {} }
  window.onerror = function (m, u, l) { log('JSERR ' + m + ' @' + u + ':' + l); };

  function env() {
    var o = { ua: navigator.userAgent, dpr: window.devicePixelRatio || 1,
      w: window.innerWidth, h: window.innerHeight, core: -1, webgl: false };
    try {
      var c = document.createElement('canvas');
      var gl = c.getContext('webgl') || c.getContext('experimental-webgl');
      o.webgl = !!gl;
      if (gl) {
        var d = gl.getExtension('WEBGL_debug_renderer_info');
        o.gl = d ? gl.getParameter(d.UNMASKED_RENDERER_WEBGL) : String(gl.getParameter(gl.RENDERER));
      }
      if (typeof Live2DCubismCore !== 'undefined') o.core = Live2DCubismCore.Version.csmGetVersion();
      o.pixi = (typeof PIXI !== 'undefined') ? PIXI.VERSION : 'none';
      o.l2d = (typeof PIXI !== 'undefined' && PIXI.live2d) ? 'yes' : 'no';
    } catch (e) { o.err = String(e); }
    return o;
  }
  var ENV = env();
  log('env ' + JSON.stringify(ENV));

  function showError(msg) {
    var e = document.getElementById('err');
    if (!e) return;
    e.textContent = 'Live2D 渲染失败\n' + msg;
    e.style.display = 'flex';
  }

  function clamp(v) { return v < -1 ? -1 : v > 1 ? 1 : v; }

  function exprBase() {
    var u = meta.modelUrl || '';
    var i = u.lastIndexOf('/');
    return i >= 0 ? u.substring(0, i + 1) : '';
  }

  var soundCache = {};
  function playSound(name) {
    if (!name) return;
    try {
      var a = soundCache[name];
      if (!a) { a = new Audio(exprBase() + name); a.preload = 'auto'; soundCache[name] = a; }
      a.currentTime = 0;
      a.volume = 0.85;
      var p = a.play();
      if (p && p.catch) p.catch(function () {});
    } catch (e) { log('sound fail ' + e); }
  }

  function tickImpulses() {
    scrollImp *= 0.86;
    if (Math.abs(scrollImp) < 0.05) scrollImp = 0;
    nodImp *= 0.88;
    if (Math.abs(nodImp) < 0.02) nodImp = 0;
  }

  function tickWeights() {
    for (var f in exprState) {
      var st = exprState[f];
      st.w += (st.target - st.w) * 0.22;
      if (st.target === 0 && st.w < 0.003) delete exprState[f];
    }
  }

  function detectCaps() {
    try {
      var core = model.internalModel.coreModel;
      function has(id) { return core.getParameterIndex(id) >= 0; }
      cap.mouse = has('ParamMouseX') && has('ParamMouseY');
      // 实测：ParamMouseX/Y 驱动 ArtMeshLayer2/3/4/5（就是跟鼠标的那只手）；
      // CatParamLeftHandDown 才是“把手淡出”的开关，点击时不要碰它。
      cap.mouseLeft = has('ParamMouseLeftDown');
      log('caps mouse=' + cap.mouse + ' mouseLeft=' + cap.mouseLeft);
    } catch (e) { log('caps fail ' + e); }
  }

  function rng(v, lo, hi) { return v < lo ? lo : v > hi ? hi : v; }

  // 动态性能：滑动时降分辨率/关物理，停手后恢复高清
  var perfTimer = 0, origPhysicsEval = null, perfOn = false;
  function applyPerf(on) {
    if (!app || perfOn === on) return;
    perfOn = on;
    try {
      var baseRes = meta.res || 2;   // 性能模式不降分辨率，只降帧率/关物理
      var target = baseRes;
      if (Math.abs(app.renderer.resolution - target) > 0.01) {
        app.renderer.resolution = target;
        app.renderer.resize(Math.max(1, window.innerWidth), Math.max(1, window.innerHeight));
        fit();
      }
    } catch (e) {}
    try {
      var ph = model && model.internalModel && model.internalModel.physics;
      if (ph) {
        if (!origPhysicsEval) origPhysicsEval = ph.evaluate;
        ph.evaluate = on ? function () {} : origPhysicsEval;
      }
    } catch (e) {}
    try { app.ticker.maxFPS = on ? 24 : (meta.fps || 60); } catch (e) {}
  }
  var physTimer = 0, physOff = false, origEval = null;
  function physicsIdle(on) {
    try {
      var ph = model && model.internalModel && model.internalModel.physics;
      if (!ph) return;
      if (!origEval) origEval = ph.evaluate;
      if (on === physOff) return;
      physOff = on;
      ph.evaluate = on ? function () {} : origEval;
    } catch (e) {}
  }
  function touchActivity() {
    // 滑动期间不再关物理：避免头发/手臂动画中断，也避免手臂位置被物理影响而产生“反向”错觉
    if (meta.perfLock) applyPerf(true);
  }
  function perfLocked(on) { meta.perfLock = !!on; applyPerf(!!on); }

  function applyPointer() {
    if (!model) return;
    var core;
    try { core = model.internalModel.coreModel; } catch (e) { return; }
    if (!core) return;
    pX += (pTx - pX) * 0.25;
    pY += (pTy - pY) * 0.25;
    if (pressDip > 0.2) pressDip *= 0.78; else pressDip = 0;
    if (cap.mouse) {
      // 与桌面版同构：value = max - ratio*(max-min)，范围 ±30
      // 实测方向：ParamMouseX 正=手往右，ParamMouseY 正=手往下
      var ys = (meta.ySign === -1) ? -1 : 1;   // 各模型 Y 轴方向不一致（千咲正=上）
      core.setParameterValueById('ParamMouseX', rng(30 * pX, -30, 30));
      core.setParameterValueById('ParamMouseY', rng((30 * pY + scrollImp + pressDip) * ys, -30, 30));
      // 这个模型没有“按下”的手图层，动 down 参数会让手直接消失；
      // 改成让手顺着 ParamMouseY 往键盘方向下探一下再回弹。
      if (cap.mouseLeft) core.setParameterValueById('ParamMouseLeftDown', 0);
    } else if (Math.abs(nodImp) > 0.01) {
      // 没有手部绑定的模型：用点头/身体轻晃回应滑动
      core.addParameterValueById('ParamAngleY', nodImp);
      core.addParameterValueById('ParamBodyAngleX', nodImp * 0.35);
    }
  }

  var effectState = {};      // paramId -> { v: 锁定的值, t: 什么时候开始锁, o: 哪个效果锁的 }
  var activeEffects = {};    // file -> 1（正按着 或 已经钉住）
  var effectSeq = {};        // file -> 序号，防止旧的收尾定时器把新按下的效果冲掉
  var effectOffTimers = {};  // file -> 收尾定时器

  function coreOf() {
    try { return model && model.internalModel ? model.internalModel.coreModel : null; } catch (e) { return null; }
  }

  /* 这套 cubism4 框架（pixi-live2d-display 自带的那份）实际只提供：
       getParameterCount() / getParameterDefaultValue(i) / getParameterValueByIndex(i)
       setParameterValueByIndex(i, v) / getParameterValueById / setParameterValueById
     没有 getParameterDefaultValueByIndex，也没有 getParameterId —— 之前按“按 id 取默认值”写，
     每次都抛异常被吞，日志里 params=0 就是这么来的。下面一律走索引版。 */
  function paramIdsOf(core) {
    try {
      if (core._parameterIds && core._parameterIds.length) return core._parameterIds;
    } catch (e) {}
    try {
      var raw = core._model;
      if (raw && raw.parameters && raw.parameters.ids) return raw.parameters.ids;
    } catch (e) {}
    return null;
  }

  function paramDefaultAt(core, index, id) {
    try {
      var v = core.getParameterDefaultValue(index);
      if (typeof v === 'number' && isFinite(v)) return v;
    } catch (e) {}
    try {
      var raw = core._model;
      var p = raw && raw.parameters;
      if (p && p.defaultValues) {
        var d = p.defaultValues[index];
        if (typeof d === 'number' && isFinite(d)) return d;
      }
      if (p && p.ids && p.defaultValues) {
        for (var k = 0; k < p.ids.length; k++) if (p.ids[k] === id) {
          var d2 = p.defaultValues[k];
          if (typeof d2 === 'number' && isFinite(d2)) return d2;
        }
      }
    } catch (e) {}
    return null;
  }

  function applyEffects() {
    if (!model) return;
    var core;
    try { core = model.internalModel.coreModel; } catch (e) { return; }
    if (!core) return;
    var now = Date.now();
    for (var id in effectState) {
      var st = effectState[id];
      if (st && typeof st === 'object') {
        if (now < st.t) continue;          // 动作播放期间交给 motionManager，别抢参数
        try {
          if (core.getParameterIndex(id) >= 0) core.setParameterValueById(id, st.v);
        } catch (e) {}
      } else {
        try {
          if (core.getParameterIndex(id) >= 0) core.setParameterValueById(id, st);
        } catch (e) {}
      }
    }
  }

  function safeMotion(group, index) {
    try {
      var defs = model && model.internalModel && model.internalModel.motionManager
              ? model.internalModel.motionManager.definitions : null;
      if (!defs) return;
      var g = group;
      if (!defs[g]) {
        // 分组不存在时，退回第一个可用分组，避免框架抛异常打断渲染
        for (var k in defs) { g = k; break; }
      }
      if (!defs[g]) return;
      var arr = defs[g];
      var i = (index >= 0 && index < arr.length) ? index : 0;
      // 切换前先停掉正在播放的旧动作，避免旧姿势残留几秒
      try { model.internalModel.motionManager.stopAllMotions(); } catch (e) {}
      model.motion(g, i, 2);
    } catch (e) { log('motion fail ' + e); }
  }

  function findMotion(file) {
    var list = meta.motions || [];
    for (var i = 0; i < list.length; i++) if (list[i].file === file) return list[i];
    return null;
  }

  function stopMotions() {
    try { model.internalModel.motionManager.stopAllMotions(); } catch (e) {}
  }

  /* 这几个参数是每帧由视线/呼吸/手指自己写的，回默认反而会闪一下，跳过 */
  var LIVE_IDS = {
    ParamAngleX: 1, ParamAngleY: 1, ParamAngleZ: 1,
    ParamEyeBallX: 1, ParamEyeBallY: 1,
    ParamBodyAngleX: 1, ParamBodyAngleZ: 1, ParamBreath: 1,
    ParamMouseX: 1, ParamMouseY: 1, ParamMouseLeftDown: 1
  };

  /* 把整个模型的所有参数按回默认值。
     形态叠层（白发/心魔/猫咪形态这类“多显示一套图层”）只要有一个参数没被还原干净就会叠着，
     所以这里不再只挑“这个动作碰过的”参数，而是整模回默认，宁可狠一点。 */
  function resetModelParams(core) {
    if (!core) return 0;
    var n = 0;
    try { n = core.getParameterCount(); } catch (e) { n = 0; }
    if (!n) { log('reset: parameter count=0'); return 0; }
    var ids = paramIdsOf(core);
    var done = 0, miss = 0;
    for (var i = 0; i < n; i++) {
      var id = (ids && ids[i]) ? ids[i] : '';
      if (id && LIVE_IDS[id]) continue;
      var d = paramDefaultAt(core, i, id);
      if (d === null) { miss++; continue; }
      try { core.setParameterValueByIndex(i, d); done++; } catch (e) {}
    }
    if (miss) log('reset: n=' + n + ' done=' + done + ' miss=' + miss);
    return done;
  }

  /* 收尾：这个动作碰过的参数一律回到「模型默认值」。
     不走“配对开关猜值”，也不还原一份可能已经被弄脏的快照 —— 默认值永远是干净的地板。 */
  /* 收尾：一个效果关掉时
       —— 还剩别的效果：只把这个动作碰过的参数还回默认，别人的不动（这样能多个一起用）
       —— 全关完了：整模回默认，把可能残留的东西一次清干净 */
  function doReset(file, m) {
    stopMotions();
    var core = coreOf();
    delete activeEffects[file];
    var others = false;
    for (var k in activeEffects) { if (activeEffects[k]) { others = true; break; } }

    if (!others) {
      effectState = {};
      var done = resetModelParams(core);
      log('effect reset ' + file + ' params=' + done);
      applyEffects();
      return;
    }

    var ids = {};
    var i;
    if (m && m.params) for (i = 0; i < m.params.length; i++) ids[m.params[i]] = 1;
    var opp = (m && m.opposite) ? findMotion(m.opposite) : null;
    if (opp && opp.params) for (i = 0; i < opp.params.length; i++) ids[opp.params[i]] = 1;

    var keep = {};
    for (var pid in effectState) keep[pid] = 1;      // 剩下的锁都属于别的效果
    var n = 0;
    for (var id in ids) {
      if (keep[id]) continue;
      delete effectState[id];
      if (!core) continue;
      var idx = -1;
      try { idx = core.getParameterIndex(id); } catch (e) { idx = -1; }
      if (idx < 0) continue;
      var dv = paramDefaultAt(core, idx, id);
      if (dv === null) continue;
      try { core.setParameterValueByIndex(idx, dv); n++; } catch (e) {}
    }
    log('effect reset ' + file + ' partial=' + n);
    applyEffects();
  }

  function resetTouched(file, m, ms) {
    var seq = effectSeq[file] = (effectSeq[file] || 0) + 1;
    clearTimeout(effectOffTimers[file]);
    effectOffTimers[file] = setTimeout(function () {
      if (effectSeq[file] !== seq) return;   // 期间又按了一下，这次收尾作废
      doReset(file, m);
    }, Math.max(60, ms));
  }

  function effectOff(file, m, instant) {
    if (!activeEffects[file]) return false;
    delete activeEffects[file];
    var opp = m.opposite ? findMotion(m.opposite) : null;
    if (instant) {
      // 互斥切换：立刻清干净，不和新效果的动作抢参数
      effectSeq[file] = (effectSeq[file] || 0) + 1;
      clearTimeout(effectOffTimers[file]);
      doReset(file, m);
      return false;
    }
    var delay = 0;
    if (opp) {                          // 有“收起/消失”动作就播它做过渡
      if (opp.sound) playSound(opp.sound);
      safeMotion(opp.group || 'Tap', opp.index || 0);
      delay = Math.min((opp.duration || 0.5) * 1000, 320) + 20;
    }
    // 先撤锁，再统一回默认值
    for (var pid in effectState) {
      if (effectState[pid] && effectState[pid].o === file) delete effectState[pid];
    }
    resetTouched(file, m, delay);
    return false;
  }

  /* 电脑端语义：按住 = 显示，松手 = 回到模型本来的样子。
     一根手指只能按一个键，所以同一时间只留一个形态效果 —— 两个形态一起开就是两层叠着。 */
  function effectOn(file, m) {
    activeEffects[file] = 1;
    if (m.sound) playSound(m.sound);
    safeMotion(m.group || 'Tap', m.index || 0);

    var dur = (m.duration || 0.8) * 1000;
    if (!m.hold) {                        // 动画类：播一遍，播完自己收
      resetTouched(file, m, dur + 300);
      return false;
    }
    var now = Date.now();
    var tOn = now + Math.min(dur, 320) + 20;
    if (m.params) {
      for (var k = 0; k < m.params.length; k++) {
        var pid = m.params[k];
        var tv = (m.vals && typeof m.vals[k] === 'number') ? m.vals[k] : 1;
        effectState[pid] = { v: tv, t: tOn, o: file };
      }
    }
    var seq = effectSeq[file] = (effectSeq[file] || 0) + 1;
    clearTimeout(effectOffTimers[file]);
    effectOffTimers[file] = setTimeout(function () {
      if (effectSeq[file] !== seq || !activeEffects[file]) return;
      stopMotions();
      applyEffects();
    }, Math.max(80, tOn - now));
    return true;
  }

  function setEffect(file, on, oneShot) {
    var m = findMotion(file);
    if (!m) return false;
    if (!on) return effectOff(file, m, false);
    if (activeEffects[file]) return true;   // 已经按着 / 钉住了
    if (oneShot) {
      /* 「XX关闭」这种：只播一遍，播完整模回默认，不锁参数、不当成常驻效果 */
      if (m.sound) playSound(m.sound);
      safeMotion(m.group || 'Tap', m.index || 0);
      activeEffects[file] = 1;
      resetTouched(file, m, ((m.duration || 1) * 1000) + 300);
      return false;
    }
    return effectOn(file, m);
  }

  function clearEffects() {
    for (var f in effectOffTimers) clearTimeout(effectOffTimers[f]);
    effectOffTimers = {};
    effectSeq = {};
    effectState = {};
    activeEffects = {};
    stopMotions();
    applyEffects();
  }

  function applyExpressions() {
    if (!model) return;
    var core;
    try { core = model.internalModel.coreModel; } catch (e) { return; }
    if (!core) return;
    for (var f in exprState) {
      var st = exprState[f];
      var w = st.w;
      if (w <= 0.002 || !st.params.length) continue;
      for (var i = 0; i < st.params.length; i++) {
        var p = st.params[i];
        if (!p || !p.Id) continue;
        var val = (typeof p.Value === 'number') ? p.Value : 0;
        if (p.Blend === 'Multiply') {
          var cur = core.getParameterValueById(p.Id);
          core.setParameterValueById(p.Id, cur * (1 - w + (val === 0 ? 1 : val) * w));
        } else if (p.Blend === 'Overwrite') {
          var c2 = core.getParameterValueById(p.Id);
          core.setParameterValueById(p.Id, c2 * (1 - w) + val * w);
        } else {
          core.addParameterValueById(p.Id, val * w);
        }
      }
    }
  }

  function toggleExpression(file) {
    if (!model || !file) return false;
    // 表情单选：点亮新的就把前面的关掉
    var cur = exprState[file];
    var turningOn = !cur || cur.target !== 1;
    if (turningOn) {
      for (var k in exprState) if (k !== file) exprState[k].target = 0;
    }
    var st = exprState[file];
    if (st) {
      st.target = st.target === 1 ? 0 : 1;
      log('expr toggle ' + file + ' -> ' + st.target);
      return st.target === 1;
    }
    exprState[file] = { params: [], w: 0, target: 1 };
    fetch(exprBase() + file).then(function (r) { return r.json(); }).then(function (data) {
      if (exprState[file]) exprState[file].params = data.Parameters || [];
      log('expr on ' + file + ' x' + ((data.Parameters || []).length));
    }).catch(function (e) {
      delete exprState[file];
      log('expr fail ' + file + ' ' + e);
    });
    return true;
  }

  function clearExpressions() {
    for (var f in exprState) exprState[f].target = 0;
  }

  function activeExpressions() {
    var out = [];
    for (var f in exprState) if (exprState[f].target === 1) out.push(f);
    return out;
  }

  function autoExpression(file, ms) {
    toggleExpression(file);
    setTimeout(function () {
      var st = exprState[file];
      if (st && st.target === 1) st.target = 0;
    }, ms);
  }

  function boot() {
    if (typeof PIXI === 'undefined' || !PIXI.live2d) {
      showError('渲染库没有加载成功（PIXI / live2d-display）');
      log('NO_LIB');
      return;
    }
    if (!ENV.webgl) {
      showError('当前 WebView 没有可用的 WebGL');
      log('NO_WEBGL');
      return;
    }
    try {
      app = new PIXI.Application({
        backgroundAlpha: 0,
        antialias: true,
        powerPreference: 'high-performance',
        resolution: Math.min(window.devicePixelRatio || 1, (meta.res || 3)),
        autoDensity: true,
        width: Math.max(1, window.innerWidth),
        height: Math.max(1, window.innerHeight),
        preserveDrawingBuffer: true
      });
    } catch (e) {
      showError(String(e));
      log('app fail ' + e);
      return;
    }
    document.body.appendChild(app.view);
    app.stage.alpha = 1;
    app.ticker.add(function () { frames++; });
    app.ticker.add(tickWeights);
    try { if (meta.fps) app.ticker.maxFPS = meta.fps; } catch (e) {}
    app.ticker.add(tickImpulses);
    load();
    window.addEventListener('resize', function () {
      if (!app) return;
      app.renderer.resize(Math.max(1, window.innerWidth), Math.max(1, window.innerHeight));
      fit();
    });
    window.addEventListener('orientationchange', function () {
      setTimeout(function () {
        if (!app) return;
        app.renderer.resize(Math.max(1, window.innerWidth), Math.max(1, window.innerHeight));
        fit();
      }, 350);
    });
  }

  function load() {
    var url = meta.modelUrl;
    if (!url) {
      showError('没有拿到模型地址');
      log('NO_MODEL_URL meta=' + JSON.stringify(meta));
      return;
    }
    log('loading ' + url);
    try {
      PIXI.live2d.Live2DModel.from(url, { autoInteract: false }).then(function (m) {
        model = m;
        app.stage.addChild(m);
        // 重模型：关掉物理演算，省 CPU（头发摆动没了，但流畅很多）
        try {
          if (meta.noPhysics && m.internalModel.physics) {
            m.internalModel.physics.evaluate = function () {};
            log('physics disabled for perf');
          }
        } catch (e) {}
        try {
          // 效果参数先在更新前写一次，再在动作更新后写一次（后者优先级更高，避免姿势来回跳）
          m.internalModel.on('beforeModelUpdate', function () { try { applyEffects(); } catch (e) {} });
          try {
            m.internalModel.on('afterMotionUpdate', function () { try { applyEffects(); } catch (e) {} });
          } catch (e) {}
          // 每帧渲染前再兜一次底（低优先级，排在模型更新之后）
          try {
            app.ticker.add(function () { try { applyEffects(); } catch (e) {} }, null,
                PIXI.UPDATE_PRIORITY.LOW);
          } catch (e) {}
          m.internalModel.on('beforeModelUpdate', function () { try { applyExpressions(); } catch (e) {} });
          m.internalModel.on('beforeModelUpdate', function () { try { applyPointer(); } catch (e) {} });
        } catch (e) { log('hook fail ' + e); }
        fit();
        applyAlpha();
        ready = true;
        if (meta.noPhysics) { try { perfLocked(true); } catch (e) {} }
        detectCaps();
        try { A.ready(); } catch (e) {}
        var b = m.getBounds();
        if (b && b.width > 0 && b.height > 0) {
          try { A.aspect(Math.max(0.25, Math.min(2.2, b.width / b.height))); } catch (e) {}
        }
        log('ready bounds=' + Math.round(b.width) + 'x' + Math.round(b.height)
          + ' scale=' + m.scale.x.toFixed(3) + ' exprs=' + ((meta.expressions || []).length)
          + ' motions=' + ((meta.motions || []).length));
        if (autoIdle) startIdle();
        scheduleRandom();
      }).catch(function (e) {
        var msg = (e && (e.message || e.toString())) || 'unknown';
        showError(msg);
        log('load fail ' + msg + ' ' + (e && e.stack ? e.stack : ''));
      });
    } catch (e) {
      showError(String(e));
      log('from throw ' + e);
    }
  }

  /** 把模型缩放到窗口内，并以可视包围盒居中。 */
  function fit() {
    if (!model || !app) return;
    var W = app.screen.width, H = app.screen.height;
    if (W <= 0 || H <= 0) return;
    model.scale.set(1, 1);
    model.position.set(0, 0);
    model.pivot.set(0, 0);
    var b = model.getBounds();
    if (!b || !b.width || !b.height) return;
    var s = Math.min(W / b.width, H / b.height) * 0.98;
    model.scale.set(mirror ? -s : s, s);
    model.pivot.set(b.x + b.width / 2, b.y + b.height / 2);
    model.position.set(W / 2, H / 2);
  }

  function applyAlpha() {
    // 透明度统一由 Android 侧的 View.setAlpha 控制；
    // 这里固定 1，避免「View alpha × stage.alpha」变成平方，导致一改配置就突然变淡。
    if (app) app.stage.alpha = 1;
  }

  function startIdle() {
    if (!model || !autoIdle) return;
    var motions = meta.motions || [];
    for (var i = 0; i < motions.length; i++) {
      if (motions[i].group === 'Idle') {
        try { model.motion('Idle', motions[i].index || 0, 1); } catch (e) {}
        return;
      }
    }
    // 没有 idle 组：内置猫用它的第一个互动动作当待机
    if (motions.length) {
      try { model.motion(motions[0].group || 'Tap', motions[0].index || 0, 1); } catch (e) {}
    }
  }

  function playExpression(file, autoClearMs) {
    if (autoClearMs) autoExpression(file, autoClearMs);
    else toggleExpression(file);
  }

  function clearExpression() {
    clearExpressions();
  }

  var motionTimer = 0;
  function playMotion(file, group, index) {
    if (!model) return;
    var list = meta.motions || [];
    var m = null;
    for (var i = 0; i < list.length; i++) if (list[i].file === file) { m = list[i]; break; }
    var g = group || (m && m.group) || 'Tap';
    var idx = (typeof index === 'number' ? index : (m && m.index) || 0);
    var core = null;
    try { core = model.internalModel.coreModel; } catch (e) {}
    var hold = !!(m && m.hold);
    var saved = [];
    if (!hold && core && m && m.params) {
      for (var k = 0; k < m.params.length; k++) {
        try {
          var pid = m.params[k];
          if (core.getParameterIndex(pid) >= 0) saved.push([pid, core.getParameterValueById(pid)]);
        } catch (e) {}
      }
    }
    if (m && m.sound) playSound(m.sound);
    safeMotion(g, idx);
    if (hold) return;                       // 键盘/形态：保持，直到再点一次
    clearTimeout(motionTimer);
    var dur = ((m && m.duration) || 1) * 1000 + 800;
    motionTimer = setTimeout(function () {
      // 配件类：像电脑端“按住才显示”一样，过一会儿自动收起
      for (var k = 0; k < saved.length; k++) {
        try { core.setParameterValueById(saved[k][0], saved[k][1]); } catch (e) {}
      }
    }, dur);
  }

  function scheduleRandom() {
    clearTimeout(randTimer);
    if (!autoIdle) return;
    var delay = 14000 + Math.random() * 18000;
    randTimer = setTimeout(function () {
      if (autoIdle && model) {
        var exps = meta.expressions || [];
        var mots = meta.motions || [];
        if (exps.length && Math.random() < 0.6) {
          var e = exps[Math.floor(Math.random() * exps.length)];
          autoExpression(e.file, 7000);
        } else if (mots.length) {
          var m = mots[Math.floor(Math.random() * mots.length)];
          playMotion(m.file, m.group, m.index);
        }
      }
      scheduleRandom();
    }, delay);
  }

  window.Pet = {
    info: function () {
      return JSON.stringify({ ready: ready, env: ENV, core: ENV.core,
        exprs: (meta.expressions || []).length, motions: (meta.motions || []).length });
    },
    look: function (x, y) {
      if (!model) return;
      touchActivity();
      if (follow) {
        // 屏幕坐标 +y 向下，Cubism 的 ParamAngleY/EyeBallY 正方向是「向上」，这里取反
        try { model.internalModel.focusController.focus(clamp(x), clamp(-y)); } catch (e) {}
      }
      pTx = clamp(x);
      pTy = clamp(y);
    },
    face: function (x, y) {
      if (!model || !follow) return;
      try { model.internalModel.focusController.focus(clamp(x), clamp(-y)); } catch (e) {}
    },
    perf: function (on) { perfLocked(!!on); },
    setEffect: function (file, on, oneShot) { return setEffect(file, !!on, !!oneShot); },
    currentEffect: function () { return Object.keys(activeEffects).join(','); },
    activeEffects: function () { return Object.keys(activeEffects); },
    clearEffects: function () { clearEffects(); },
    press: function () {
      if (cap.mouse) pressDip = 24;
      else nodImp = -3.2;
    },
    scroll: function (dx, dy, nx, ny) {
      if (typeof nx === 'number' && typeof ny === 'number') {
        pTx = clamp(nx);
        pTy = clamp(ny);
      }
      var d = (typeof dy === 'number') ? dy : 0;
      if (cap.mouse) {
        scrollImp = rng(scrollImp + d * 0.8, -30, 30);
        pressUntil = Date.now() + 90;
      } else {
        nodImp = rng(nodImp - d * 0.06, -8, 8);
      }
    },
    react: function () {
      if (!model) return;
      // 只做动作，不随机改表情（表情交给面板或「自动换表情」）
      var mots = meta.motions || [];
      if (mots.length) {
        var m = mots[Math.floor(Math.random() * mots.length)];
        playMotion(m.file, m.group, m.index);
      }
    },
    playExpression: playExpression,
    toggleExpression: toggleExpression,
    clearExpressions: clearExpressions,
    resetAll: function () {
      try { clearEffects(); } catch (e) {}
      try { clearExpressions(); } catch (e) {}
      try { if (model && model.internalModel && model.internalModel.motionManager) model.internalModel.motionManager.stopAllMotions(); } catch (e) {}
      // 把所有参数恢复默认，清掉“形态/眼镜/键盘”这类开关状态
      try {
        var core = model.internalModel.coreModel;
        var n = core.getParameterCount();
        var ids = paramIdsOf(core);
        var done = 0;
        for (var i = 0; i < n; i++) {
          var dv = paramDefaultAt(core, i, ids ? ids[i] : '');
          if (dv === null) continue;
          try { core.setParameterValueByIndex(i, dv); done++; } catch (e2) {}
        }
        log('reset all params=' + done + '/' + n);
      } catch (e) { log('reset params fail ' + e); }
      pTx = 0; pTy = 0; pX = 0; pY = 0;
      pressUntil = 0; pressDip = 0; scrollImp = 0; nodImp = 0;
      try { if (model) model.internalModel.focusController.focus(0, 0); } catch (e) {}
    },
    setExpressions: function (list) {
      clearExpressions();
      if (list && list.length) {
        for (var i = 0; i < list.length; i++) toggleExpression(list[i]);
      }
    },
    activeExpressions: function () { return JSON.stringify(activeExpressions()); },
    playMotion: playMotion,
    clearExpression: clearExpression,
    setMirror: function (b) { mirror = !!b; fit(); },
    setFollow: function (b) { follow = !!b; if (!follow) { try { model.internalModel.focusController.focus(0, 0); } catch (e) {} } },
    setAutoIdle: function (b) {
      autoIdle = !!b;
      if (autoIdle) { startIdle(); scheduleRandom(); }
      else {
        clearTimeout(randTimer);
        try { model.internalModel.motionManager.stopAllMotions(); } catch (e) {}
      }
    },
    setConfig: function (c) {
      if (!c) return;
      // 不再从配置里应用 alpha（见 applyAlpha 注释）
      if (typeof c.mirror === 'boolean') { mirror = c.mirror; fit(); }
      if (typeof c.follow === 'boolean') this.setFollow(c.follow);
      if (typeof c.autoIdle === 'boolean' && c.autoIdle !== autoIdle) this.setAutoIdle(c.autoIdle);
    }
  };

  function probe() {
    var info = 'frames=' + frames + ' dt=' + (performance.now() / 1000).toFixed(1) + 's';
    try {
      var gl = app.renderer.gl;
      var w = gl.drawingBufferWidth, h = gl.drawingBufferHeight;
      var px = new Uint8Array(4);
      var hits = 0;
      for (var i = 0; i < 5; i++) {
        var xx = Math.floor(w * (0.3 + i * 0.1));
        var yy = Math.floor(h * 0.45);
        gl.readPixels(xx, yy, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
        if (px[3] > 8) hits++;
      }
      info += ' pixelAlphaHits=' + hits + '/5';
    } catch (e) { info += ' readPixelErr=' + e; }
    log('probe ' + info);
  }

  boot();
  setTimeout(function () { log('pet state ' + JSON.stringify(window.Pet.info())); }, 3000);
  setTimeout(probe, 4500);
})();
