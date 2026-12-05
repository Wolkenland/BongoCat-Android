/* 主题：跟随系统深浅色 + 按当前模型缩略图取主色（仿动态取色） */
(function () {
  'use strict';
  var root = document.documentElement;
  var lastAccent = '';
  var lastUrl = '';

  function clamp(v, a, b) { return v < a ? a : (v > b ? b : v); }

  function rgbToHsl(r, g, b) {
    r /= 255; g /= 255; b /= 255;
    var mx = Math.max(r, g, b), mn = Math.min(r, g, b);
    var h = 0, s = 0, l = (mx + mn) / 2;
    var d = mx - mn;
    if (d > 0.0001) {
      s = l > 0.5 ? d / (2 - mx - mn) : d / (mx + mn);
      if (mx === r) h = ((g - b) / d + (g < b ? 6 : 0));
      else if (mx === g) h = (b - r) / d + 2;
      else h = (r - g) / d + 4;
      h /= 6;
    }
    return [h, s, l];
  }

  function hslToRgb(h, s, l) {
    if (s === 0) { var v = Math.round(l * 255); return [v, v, v]; }
    function hue2rgb(p, q, t) {
      if (t < 0) t += 1;
      if (t > 1) t -= 1;
      if (t < 1 / 6) return p + (q - p) * 6 * t;
      if (t < 1 / 2) return q;
      if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
      return p;
    }
    var q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    var p = 2 * l - q;
    return [
      Math.round(hue2rgb(p, q, h + 1 / 3) * 255),
      Math.round(hue2rgb(p, q, h) * 255),
      Math.round(hue2rgb(p, q, h - 1 / 3) * 255)
    ];
  }

  function apply(r, g, b) {
    var dark = root.getAttribute('data-theme') === 'dark';
    var hsl = rgbToHsl(r, g, b);
    var h = hsl[0];
    /* 灰扑扑的图也拉出一点彩度，暗色下提亮，保证按钮和文字够对比 */
    var s = clamp(Math.max(hsl[1], 0.42), 0.42, 0.9);
    var l = dark ? clamp(hsl[2], 0.5, 0.68) : clamp(hsl[2], 0.4, 0.56);
    var out = hslToRgb(h, s, l);
    lastAccent = out[0] + ',' + out[1] + ',' + out[2];
    root.style.setProperty('--accent-rgb', lastAccent);
    root.style.setProperty('--accent', 'rgb(' + lastAccent + ')');
    try { paintRanges(); } catch (e) {}
  }

  /* 从图片里抽样算平均色（跳过透明像素和接近纯白的背景） */
  function sampleFrom(url) {
    if (!url || url === lastUrl) return;
    lastUrl = url;
    var img = new Image();
    img.onload = function () {
      try {
        var n = 36;
        var c = document.createElement('canvas');
        c.width = n; c.height = n;
        var g = c.getContext('2d');
        g.drawImage(img, 0, 0, n, n);
        var d = g.getImageData(0, 0, n, n).data;
        var sr = 0, sg = 0, sb = 0, cnt = 0;
        for (var i = 0; i < d.length; i += 4) {
          if (d[i + 3] < 128) continue;
          var r = d[i], gg = d[i + 1], b = d[i + 2];
          /* 白色/近白色的底不参与，否则永远算出一片灰 */
          if (r > 242 && gg > 242 && b > 242) continue;
          if (r < 12 && gg < 12 && b < 12) continue;
          sr += r; sg += gg; sb += b; cnt++;
        }
        if (!cnt) return;
        apply(Math.round(sr / cnt), Math.round(sg / cnt), Math.round(sb / cnt));
      } catch (e) {
        /* 取色失败就保持默认主色 */
      }
    };
    img.onerror = function () {};
    img.src = url;
  }

  /* 滑杆已填充部分跟着走 */
  function paintRanges() {
    var list = document.querySelectorAll('input[type=range]');
    for (var i = 0; i < list.length; i++) {
      var s = list[i];
      var min = +s.min || 0, max = +s.max || 100;
      var pct = ((+s.value - min) / (max - min)) * 100;
      s.style.setProperty('--fill', clamp(pct, 0, 100) + '%');
    }
  }

  function setTheme(dark) {
    var next = dark ? 'dark' : 'light';
    if (root.getAttribute('data-theme') === next) return;
    root.setAttribute('data-theme', next);
    /* 换主题后主色要按新亮度重算一次 */
    if (lastAccent) {
      var p = lastAccent.split(',');
      apply(+p[0], +p[1], +p[2]);
    }
  }

  /* 系统深浅色：原生侧会通过 state 里的 dark 字段告诉我们，
     拿不到时退回 CSS 的 prefers-color-scheme */
  var mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)');
  setTheme(!!(mq && mq.matches));
  if (mq) {
    var onChange = function (e) { setTheme(!!e.matches); };
    if (mq.addEventListener) mq.addEventListener('change', onChange);
    else if (mq.addListener) mq.addListener(onChange);
  }

  document.addEventListener('input', function (e) {
    var t = e.target;
    if (t && t.tagName === 'INPUT' && t.type === 'range') paintRanges();
  }, true);
  document.addEventListener('change', function (e) {
    var t = e.target;
    if (t && t.tagName === 'INPUT' && t.type === 'range') paintRanges();
  }, true);
  window.addEventListener('load', function () { try { paintRanges(); } catch (e) {} });

  window.Theme = {
    set: setTheme,
    accentFrom: sampleFrom,
    applyState: function (state) {
      if (!state) return;
      if (state.dark !== undefined && state.dark !== null) setTheme(!!state.dark);
    }
  };
})();
