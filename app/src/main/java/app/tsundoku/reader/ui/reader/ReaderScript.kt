package app.tsundoku.reader.ui.reader

/**
 * 阅读器内嵌脚本：**CSS 多栏分页**（与 Readest / foliate-js 同一思路）。
 *
 * 两个坑都是实测出来的，所以这里的设计是「所有尺寸都在 DOM 坐标系里，且用一个自己注入的
 * 滚动容器」：
 * 1. `WebView.contentHeight` 是 CSS 像素、View 的 `scrollTo` 是物理像素（实测 720px 宽的
 *    WebView：`clientWidth` 1216、实际可滚动量 2297 物理像素）。跨坐标系换算必然让页码与正文错位。
 *    这里栏宽 = 视口宽、步长 = 栏宽、页码 = `scrollLeft / 栏宽`，全部在 CSS 像素里。
 * 2. 多栏必须设在**根元素**上，并且根元素自己当滚动容器（`overflow: hidden` + 程序化 `scrollLeft`）。
 *    设在 body 或普通 div 上时列溢出会被裁掉（实测 `scrollWidth` 恒等于视口宽），见 foliate-js 的
 *    `paginator.columnize()`。
 *
 * 用多栏而不是「按视口高度滚动」，是因为多栏在布局阶段就不会把行盒切到两栏里，
 * 天然没有半行残字。
 *
 * 脚本只改自己的 DOM 样式、只通过 `TsundokuBridge` 上报状态（页码、选区、点击点），
 * 不碰文件与网络；加载前会把 EPUB 自带的 `<script>` 与内联事件属性清掉。
 *
 * 点击区域与高亮命中的**判定**不在这里：脚本把 (坐标, 文本节点路径, 字符偏移) 交给 Kotlin，
 * 由 `ReaderTapZoneMath` / `AnnotationHitTest` 决定行为，那两处可以写真正的单元测试。
 */
internal object ReaderScript {

    /**
     * 生成注入到正文里的脚本。
     *
     * [vwDp] / [vhDp] 是 Kotlin 侧量到的视口尺寸（dp = CSS 像素）。**不能**用脚本里的
     * `window.innerWidth` / `documentElement.clientWidth`：实测同一台机器不同章节会给出
     * 412 / 1628 两种值（宽视口与布局视口不一致），分页结果随之完全错误。
     */
    fun build(
        paged: Boolean,
        padPx: Int,
        vwDp: Int,
        vhDp: Int,
        density: Float,
        vertical: Boolean = false,
    ): String =
        TEMPLATE
            .replace("__PAGED__", if (paged) "true" else "false")
            .replace("__VERTICAL__", if (vertical) "true" else "false")
            .replace("__PAD__", padPx.coerceIn(0, 80).toString())
            .replace("__VW__", vwDp.coerceAtLeast(80).toString())
            .replace("__VH__", vhDp.coerceAtLeast(80).toString())
            .replace("__DPR__", String.format(java.util.Locale.US, "%.3f", density))

    private val TEMPLATE = """
(function () {
  var B = window.TsundokuBridge || null;
  var PAGED = __PAGED__;
  var VERTICAL = __VERTICAL__;
  var PAD = __PAD__;
  if (window.__tsu) { try { window.__tsu.remount(); } catch (e) {} return; }
  if (window.__tsuLoaded) return;
  window.__tsuLoaded = true;

  var step = 0;
  var pages = 1;
  var maxScroll = 0;
  var ready = false;
  var lastVw = -1;
  var lastVh = -1;
  var verticalScrollModelKnown = false;
  var verticalPositiveScroll = false;

  var CFG_VW = __VW__;
  var CFG_VH = __VH__;
  var DPR = __DPR__;
  var annotations = [];
  var suppressClickUntil = 0;

  /** 视口尺寸固定用 Kotlin 侧量到的值，见 build() 的注释。 */
  function vw() { return CFG_VW; }

  function vh() { return CFG_VH; }

  function scroller() {
    return PAGED ? document.documentElement : (document.scrollingElement || document.documentElement);
  }

  function pos() {
    if (PAGED) return Math.abs(document.documentElement.scrollLeft);
    if (VERTICAL) {
      var root = document.documentElement;
      var x = (typeof window.scrollX === 'number' && !isNaN(window.scrollX))
        ? window.scrollX
        : (root ? root.scrollLeft : 0);
      if (verticalScrollModelKnown && verticalPositiveScroll) {
        return Math.max(0, maxScroll - x);
      }
      return Math.max(0, Math.abs(x || 0));
    }
    return window.scrollY;
  }

  function scrollToPos(p) {
    var v = Math.max(0, Math.min(p, maxScroll));
    if (PAGED) {
      document.documentElement.scrollLeft = v;
    } else if (VERTICAL) {
      var x = verticalPositiveScroll ? Math.max(0, maxScroll - v) : -v;
      window.scrollTo(x, 0);
      if (document.documentElement) document.documentElement.scrollLeft = x;
    } else {
      window.scrollTo(0, v);
    }
  }

  /**
   * 翻页模式：把**根元素**变成多栏容器（参考 foliate-js 的 paginator.columnize）。
   * 关键点：多栏必须设在 documentElement 上——根元素的列溢出会成为它自己的可滚动区域，
   * 设在 body 或普通 div 上只会被裁掉（实测 scrollWidth 恒等于视口宽度）。
   */
  function layout() {
    var W = vw();
    var H = vh();
    var html = document.documentElement;
    var body = document.body;
    if (!PAGED) {
      step = 0;
      return;
    }
    // 用真实盒宽（可能与配置值差 1px），保证「列宽 + 列距」正好等于步长
    var boxWidth = html.clientWidth || W;
    var colWidth = Math.max(80, boxWidth - 2 * PAD);
    var gap = 2 * PAD;
    html.style.boxSizing = 'border-box';
    html.style.height = H + 'px';
    html.style.padding = '0 ' + PAD + 'px';
    html.style.margin = '0';
    html.style.position = 'static';
    html.style.columnWidth = colWidth + 'px';
    html.style.columnGap = gap + 'px';
    html.style.columnFill = 'auto';
    html.style.overflow = 'hidden';
    html.style.maxWidth = 'none';
    html.style.maxHeight = 'none';
    if (body) {
      body.style.maxWidth = 'none';
      body.style.maxHeight = 'none';
      body.style.margin = '0';
    }
    step = boxWidth;
  }

  function measure() {
    var W = vw();
    var H = vh();
    lastVw = W;
    lastVh = H;
    // 脚本可能先于 WebView 拿到尺寸（此时是 0），这种测量作废
    if (W <= 0 || H <= 0) { ready = false; return; }
    layout();
    var el = scroller();
    if (PAGED) {
      maxScroll = Math.max(0, el.scrollWidth - (el.clientWidth || W));
      pages = Math.max(1, Math.ceil((el.scrollWidth - 1) / Math.max(1, step)));
    } else if (VERTICAL) {
      maxScroll = Math.max(0, el.scrollWidth - (el.clientWidth || W));
      if (!verticalScrollModelKnown && maxScroll > 0) {
        var x = (typeof window.scrollX === 'number' && !isNaN(window.scrollX))
          ? window.scrollX
          : (el.scrollLeft || 0);
        // vertical-rl 在不同 Chromium 版本里可能是 0→-max，也可能从 +max 起步。
        verticalPositiveScroll = x > maxScroll * 0.5;
        verticalScrollModelKnown = true;
      }
      pages = 1;
    } else {
      maxScroll = Math.max(0, el.scrollHeight - H);
      pages = 1;
    }
    ready = true;
  }
  /** 视口变了或上次测量失败就重新测；所有对外接口都先走这里。 */
  function ensure() {
    if (!ready || lastVw !== vw() || lastVh !== vh()) measure();
  }
  function pageOf(p) {
    if (!PAGED || step <= 0) return 0;
    var i = Math.round(p / step);
    return Math.max(0, Math.min(i, pages - 1));
  }

  // ---------- 批注：选区、序列化、渲染、命中 ----------

  /**
   * 节点 → 相对 body 的路径（第 n 个子节点的 n/n/n 形式），每一级都按 childNodes 计。
   * 返回**空串表示 `document.body` 本身**：根节点也是合法的边界点，不能当作「无效」。
   */
  function pathOf(node) {
    var parts = [];
    var n = node;
    while (n && n.parentNode && n !== document.body) {
      var idx = 0;
      var sib = n;
      while ((sib = sib.previousSibling)) idx++;
      parts.unshift(idx);
      n = n.parentNode;
    }
    return parts.join('/');
  }

  function nodeAt(path) {
    var n = document.body;
    if (!path) return n;
    var parts = String(path).split('/');
    for (var i = 0; i < parts.length; i++) {
      var idx = parseInt(parts[i], 10);
      if (isNaN(idx) || !n || !n.childNodes || !n.childNodes[idx]) return null;
      n = n.childNodes[idx];
    }
    return n;
  }

  function rangeFromPath(a) {
    var sn = nodeAt(a.sp);
    var en = nodeAt(a.ep);
    if (!sn || !en) return null;
    try {
      var r = document.createRange();
      r.setStart(sn, a.so);
      r.setEnd(en, a.eo);
      return r;
    } catch (e) {
      return null;
    }
  }

  /** 路径失效时的回退：在正文文本节点里查找保存的原文字，支持跨多个文本节点。 */
  function rangeByText(text) {
    if (!text) return null;
    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
    var parts = [];
    var full = '';
    var node;
    while ((node = walker.nextNode())) {
      if (!node.nodeValue) continue;
      parts.push({ n: node, start: full.length, length: node.nodeValue.length });
      full += node.nodeValue;
    }
    var idx = full.indexOf(text);
    if (idx < 0) return null;
    var end = idx + text.length;
    var sn = null, so = 0, en = null, eo = 0;
    for (var i = 0; i < parts.length; i++) {
      var part = parts[i];
      var partEnd = part.start + part.length;
      if (!sn && idx < partEnd) { sn = part.n; so = idx - part.start; }
      if (sn && end <= partEnd) { en = part.n; eo = end - part.start; break; }
    }
    if (!sn || !en) return null;
    try {
      var r = document.createRange();
      r.setStart(sn, so);
      r.setEnd(en, eo);
      return r;
    } catch (e) {
      return null;
    }
  }

  function rangeOf(a) {
    var r = rangeFromPath(a);
    var expected = a.t ? String(a.t).trim() : '';
    if (r && (!expected || String(r.toString()).trim() === expected)) return r;
    if (expected) {
      var fallback = rangeByText(a.t);
      if (fallback) return fallback;
    }
    return r;
  }

  /** 用 CSS Custom Highlight API 渲染高亮：不改 DOM，所以路径永远有效。 */
  function applyHighlights() {
    if (!window.CSS || !CSS.highlights || typeof Highlight === 'undefined') return false;
    for (var c = 0; c < 4; c++) {
      try { CSS.highlights.delete('tsu-hl-' + c); } catch (e) {}
    }
    var groups = [[], [], [], []];
    for (var i = 0; i < annotations.length; i++) {
      var r = rangeOf(annotations[i]);
      if (r) groups[Math.abs(annotations[i].color | 0) % 4].push(r);
    }
    for (var k = 0; k < 4; k++) {
      if (!groups[k].length) continue;
      try { CSS.highlights.set('tsu-hl-' + k, new Highlight(...groups[k])); } catch (e) {}
    }
    return true;
  }

  function reportSelection() {
    if (!B) return;
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) {
      try { B.selectionCleared(); } catch (e) {}
      return;
    }
    var range = sel.getRangeAt(0);
    var text = String(sel);
    if (!text || !text.trim()) {
      try { B.selectionCleared(); } catch (e) {}
      return;
    }
    var rect = range.getBoundingClientRect();
    var payload = {
      text: text.length > 2000 ? text.slice(0, 2000) : text,
      sp: pathOf(range.startContainer),
      so: range.startOffset,
      ep: pathOf(range.endContainer),
      eo: range.endOffset,
      x: (rect.left + rect.width / 2) * DPR,
      y: rect.top * DPR,
      h: rect.height * DPR
    };
    try { B.selection(JSON.stringify(payload)); } catch (e) {}
  }

  /** 全书搜索跳转：找到文字、选中它，并把视口滚过去。 */
  function findAndScroll(text) {
    if (!text) return 'false';
    var needle = String(text).toLowerCase();
    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
    var node = null;
    var found = null;
    while ((node = walker.nextNode())) {
      var idx = node.nodeValue ? node.nodeValue.toLowerCase().indexOf(needle) : -1;
      if (idx >= 0) { found = { n: node, i: idx }; break; }
    }
    if (!found) return 'false';
    var r = document.createRange();
    r.setStart(found.n, found.i);
    r.setEnd(found.n, found.i + text.length);
    var sel = window.getSelection();
    if (sel) { sel.removeAllRanges(); sel.addRange(r); }
    var rect = r.getBoundingClientRect();
    if (PAGED) {
      var target = Math.max(0, pos() + rect.left - 20);
      scrollToPos(Math.floor(target / Math.max(1, step)) * step);
    } else if (VERTICAL) {
      scrollToPos(Math.max(0, pos() + rect.left - 20));
    } else {
      window.scrollTo(0, Math.max(0, window.scrollY + rect.top - 80));
    }
    report();
    return 'true';
  }
  function state() {
    ensure();
    var p = Math.max(0, Math.min(pos(), maxScroll));
    return {
      page: pageOf(p),
      pages: pages,
      ratio: maxScroll > 0 ? p / maxScroll : 0,
      atEnd: p >= maxScroll - 2
    };
  }

  var pending = false;
  function report() {
    if (!B || pending) return;
    pending = true;
    window.requestAnimationFrame(function () {
      pending = false;
      var s = state();
      try { B.state(s.page, s.pages, s.ratio, s.atEnd ? 1 : 0); } catch (e) {}
    });
  }

  /** 左右滑动翻页（点区域判定在 Kotlin 侧，滑动方向是明确的，不需要判定）。 */
  function send(delta) {
    if (!B) return;
    try { B.tap(delta); } catch (e) {}
  }

  /**
   * 点击正文：把「点击坐标 + 落点所在的文本节点与字符偏移」交给 Kotlin。
   *
   * 命中高亮与点击区域都在 Kotlin 侧判定（`AnnotationHitTest` / `ReaderTapZoneMath`），
   * 这样判定逻辑可以被单元测试覆盖；脚本只负责测量与上报。
   * 注意不能先算区域再上报，否则「点击区域被禁用」就会退回成「中间区域」。
   */
  document.addEventListener('click', function (e) {
    if (Date.now() < suppressClickUntil) return;
    var t = e.target;
    if (t && t.closest && t.closest('a')) return;
    if (window.getSelection && String(window.getSelection()).length > 0) return;
    if (!B || !B.point) return;
    var caret = document.caretRangeFromPoint
      ? document.caretRangeFromPoint(e.clientX, e.clientY)
      : null;
    var node = caret && caret.startContainer ? caret.startContainer : null;
    // 空路径本身表示 body 根节点，是合法位置；拿不到 caret 时用 offset = -1 作为无效标记
    var path = node ? pathOf(node) : '';
    var offset = caret ? caret.startOffset : -1;
    try {
      B.point(e.clientX, e.clientY, path, offset);
    } catch (err) {}
  }, true);

  var touch = null;
  function clearTouchTimer(t) {
    if (!t || !t.lpTimer) return;
    window.clearTimeout(t.lpTimer);
    t.lpTimer = 0;
  }
  document.addEventListener('touchstart', function (e) {
    if (touch) clearTouchTimer(touch);
    if (e.touches.length !== 1) { touch = null; return; }
    var t = e.touches[0];
    var current = { sx: t.clientX, sy: t.clientY, st: Date.now(), longPress: false, lpTimer: 0 };
    current.lpTimer = window.setTimeout(function () {
      if (touch === current) current.longPress = true;
      current.lpTimer = 0;
    }, 450);
    touch = current;
  }, { passive: true });

  document.addEventListener('touchend', function (e) {
    if (!touch) return;
    var current = touch;
    touch = null;
    clearTouchTimer(current);
    if (!PAGED || current.longPress || Date.now() - current.st > 700) return;
    var sel = window.getSelection();
    if (sel && String(sel).length > 0) return;
    var t = e.changedTouches[0];
    if (!t) return;
    var dx = t.clientX - current.sx;
    var dy = t.clientY - current.sy;
    if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.5) {
      // 阻止浏览器在滑动后补发 click，否则一次滑动可能翻两页。
      suppressClickUntil = Date.now() + 450;
      send(dx < 0 ? 1 : -1);
    }
  }, { passive: true });

  document.addEventListener('touchmove', function (e) {
    if (!touch || e.touches.length !== 1) return;
    var t = e.touches[0];
    var dx = t.clientX - touch.sx;
    var dy = t.clientY - touch.sy;
    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) clearTouchTimer(touch);
    // 长按选字或拖动选区手柄时，不能拦截 touchmove，否则系统选区会失效。
    if (!PAGED || touch.longPress) return;
    var sel = window.getSelection();
    if (sel && String(sel).length > 0) return;
    if (Math.abs(dx) > 12 && Math.abs(dx) > Math.abs(dy) * 1.2) {
      if (e.cancelable) e.preventDefault();
    }
  }, { passive: false });

  document.addEventListener('touchcancel', function () {
    if (touch) clearTouchTimer(touch);
    touch = null;
  }, { passive: true });

  var selTimer = 0;
  function scheduleSelection() {
    if (selTimer) window.clearTimeout(selTimer);
    selTimer = window.setTimeout(reportSelection, 160);
  }
  document.addEventListener('selectionchange', scheduleSelection);
  document.addEventListener('touchend', function () {
    window.setTimeout(reportSelection, 80);
  }, { passive: true });

  window.addEventListener('scroll', report, { passive: true });
  window.addEventListener('resize', function () { measure(); report(); });
  window.addEventListener('load', function () { measure(); report(); });
  if (document.fonts && document.fonts.ready && document.fonts.ready.then) {
    document.fonts.ready.then(function () { measure(); report(); });
  }

  window.__tsu = {
    remount: function () { measure(); report(); },
    measure: measure,
    ensure: ensure,
    turn: function (d) {
      ensure();
      if (!PAGED) {
        var before = pos();
        if ((d > 0 && before >= maxScroll - 2) || (d < 0 && before <= 2)) return 'false';
        var span = Math.max(1, Math.round((VERTICAL ? vw() : vh()) * 0.9));
        var target = Math.max(0, Math.min(maxScroll, before + (d || 0) * span));
        if (Math.abs(target - before) < 2) return 'false';
        scrollToPos(target);
        report();
        return 'true';
      }
      var s = state();
      var t = s.page + d;
      if (t < 0 || t >= pages) return 'false';
      scrollToPos(t * step);
      report();
      return 'true';
    },
    page: function (i) {
      ensure();
      var t = Math.max(0, Math.min(i | 0, pages - 1));
      scrollToPos(t * step);
      report();
      return 'true';
    },
    ratio: function (r) {
      ensure();
      var target = (r || 0) * maxScroll;
      // 翻页模式必须落在页边界上：重排后按比例算出的偏移通常在两列之间，
      // 直接滚过去会同时露出上一列的后半行和下一列的前半行（半列残字）。
      if (PAGED && step > 0) {
        target = Math.round(target / step) * step;
      }
      scrollToPos(target);
      report();
      return 'true';
    },
    highlights: function (json) {
      try { annotations = JSON.parse(json || '[]') || []; } catch (e) { annotations = []; }
      return applyHighlights() ? 'true' : 'false';
    },
    find: function (text) { return findAndScroll(text); },
    clearSelection: function () {
      var sel = window.getSelection();
      if (sel) sel.removeAllRanges();
      reportSelection();
      return 'true';
    },
    info: function () {
      ensure();
      var s = state();
      return s.page + ',' + s.pages;
    }
  };

  measure();
  if (ready) {
    report();
    if (B) { try { B.ready(); } catch (e) {} }
  }
})();
""".trimIndent()
}
