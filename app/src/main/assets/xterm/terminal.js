/**
 * 终端页面逻辑：
 * 1. 每个标签维护独立的 xterm 实例与滚动缓冲，切换标签只切换面板显隐；
 * 2. 活动面板的输入与尺寸变化同步给原生侧的当前标签会话；
 * 3. 原生侧下发的输出按面板合批写入，减少逐字符调用带来的开销。
 */
(function () {
  'use strict';

  /* ------------------------- 默认主题配色 ------------------------- */
  /* 原生侧就绪后会注入应用当前主题，这里只是页面加载瞬间的兜底 */
  var DEFAULT_THEME = {
    background: '#0A0B0D',
    foreground: '#E8EBEF',
    cursor: '#F1F3F5',
    cursorAccent: '#0A0B0D',
    selectionBackground: '#2B3647',
    black: '#1B1F27',
    red: '#E86A6A',
    green: '#63D68B',
    yellow: '#E5B454',
    blue: '#6CA8F1',
    magenta: '#B88CF0',
    cyan: '#54C7C3',
    white: '#D5DAE1',
    brightBlack: '#69717E',
    brightRed: '#F58C8C',
    brightGreen: '#86E6A7',
    brightYellow: '#F2CB79',
    brightBlue: '#8DBBF5',
    brightMagenta: '#CDA8F5',
    brightCyan: '#7DDAD6',
    brightWhite: '#F5F7FA'
  };

  /* ------------------------- 终端参数 ------------------------- */
  var DEFAULT_FONT_SIZE = 14;
  var LINE_HEIGHT = 1.2;
  var SCROLLBACK = 8000;
  var FONT_FAMILY = '"JetBrains Mono", "Roboto Mono", "DejaVu Sans Mono", "Menlo", "Noto Sans Mono", "Courier New", monospace';

  var root = null;
  var sessions = {};
  var activeId = null;
  var currentFontSize = DEFAULT_FONT_SIZE;
  var currentTheme = null;
  var currentDark = true;

  var flushScheduled = false;
  var flushTimer = null;

  /* ------------------------- 原生桥接 ------------------------- */

  /**
   * 调用原生侧注入的 AndroidBridge 方法。
   * 桥接对象不存在或调用失败时静默忽略，避免影响终端本身的渲染。
   */
  function callBridge(method, arg1, arg2) {
    if (typeof AndroidBridge === 'undefined' || AndroidBridge === null) {
      return;
    }
    try {
      var fn = AndroidBridge[method];
      if (typeof fn !== 'function') {
        return;
      }
      if (arg2 === undefined) {
        if (arg1 === undefined) {
          fn.call(AndroidBridge);
        } else {
          fn.call(AndroidBridge, arg1);
        }
      } else {
        fn.call(AndroidBridge, arg1, arg2);
      }
    } catch (e) {
      /* 原生侧异常不应影响终端页面 */
    }
  }

  function reportError(message) {
    callBridge('onError', String(message || '未知错误'));
  }

  /* ------------------------- 尺寸计算 ------------------------- */

  function containerWidth() {
    if (!root) {
      return 0;
    }
    return root.clientWidth || 0;
  }

  function containerHeight() {
    if (!root) {
      return 0;
    }
    return root.clientHeight || 0;
  }

  /**
   * 根据宿主尺寸与字号估算行列数：
   * 列数 = floor(宽度 / (字号 * 0.6))，行数 = floor(高度 / (字号 * 行高))。
   */
  function computeSize() {
    var width = containerWidth();
    var height = containerHeight();
    var cols = Math.floor(width / (currentFontSize * 0.6));
    var rows = Math.floor(height / (currentFontSize * LINE_HEIGHT));
    if (!isFinite(cols) || cols < 2) {
      cols = 2;
    }
    if (!isFinite(rows) || rows < 1) {
      rows = 1;
    }
    return { cols: cols, rows: rows };
  }

  function applySize(record, cols, rows) {
    var changed = cols !== record.cols || rows !== record.rows;
    record.cols = cols;
    record.rows = rows;
    if (record.terminal && changed) {
      try {
        record.terminal.resize(cols, rows);
      } catch (e) {
        /* resize 异常忽略 */
      }
    }
  }

  /** 仅活动面板把行列变化上报给原生侧，由原生侧转给当前标签会话 */
  function reportSize(record) {
    if (!record || record.id !== activeId) {
      return;
    }
    if (record.cols === record.reportedCols && record.rows === record.reportedRows) {
      return;
    }
    record.reportedCols = record.cols;
    record.reportedRows = record.rows;
    callBridge('onResize', record.cols, record.rows);
  }

  function fitRecord(record, shouldReport) {
    if (!record) {
      return;
    }
    var size = computeSize();
    applySize(record, size.cols, size.rows);
    if (shouldReport) {
      reportSize(record);
    }
  }

  function fitActive() {
    if (!activeId || !sessions[activeId]) {
      return;
    }
    fitRecord(sessions[activeId], true);
  }

  /* ------------------------- 输出合批 ------------------------- */

  function flushRecord(record) {
    if (!record || !record.terminal || !record.pending) {
      return;
    }
    var data = record.pending;
    record.pending = '';
    try {
      record.terminal.write(data);
    } catch (e) {
      /* 写入异常不影响后续输出 */
    }
  }

  function flushAll() {
    if (flushTimer !== null) {
      clearTimeout(flushTimer);
      flushTimer = null;
    }
    flushScheduled = false;
    var key;
    for (key in sessions) {
      if (Object.prototype.hasOwnProperty.call(sessions, key)) {
        flushRecord(sessions[key]);
      }
    }
  }

  /**
   * 安排一次全量刷新：优先使用 requestAnimationFrame，
   * 同时用 16ms 定时器兜底，防止页面不可见时 rAF 被节流导致输出延迟。
   */
  function scheduleFlush() {
    if (flushScheduled) {
      return;
    }
    flushScheduled = true;
    if (typeof window.requestAnimationFrame === 'function') {
      window.requestAnimationFrame(function () {
        if (flushScheduled) {
          flushAll();
        }
      });
    }
    flushTimer = setTimeout(function () {
      if (flushScheduled) {
        flushAll();
      }
    }, 16);
  }

  /* ------------------------- 会话面板 ------------------------- */

  function createSession(id) {
    if (!id) {
      return null;
    }
    if (sessions[id]) {
      return sessions[id];
    }
    if (typeof Terminal === 'undefined') {
      reportError('终端组件未能加载，请更新系统 WebView 后重试');
      return null;
    }
    var pane = document.createElement('div');
    pane.className = 'term-pane';
    pane.setAttribute('data-session', String(id));
    pane.style.display = 'none';
    root.appendChild(pane);

    var terminal;
    try {
      terminal = new Terminal({
        fontFamily: FONT_FAMILY,
        fontSize: currentFontSize,
        lineHeight: LINE_HEIGHT,
        letterSpacing: 0.2,
        cursorBlink: true,
        cursorStyle: 'block',
        cursorWidth: 2,
        scrollback: SCROLLBACK,
        convertEol: false,
        allowProposedApi: true,
        theme: currentTheme || DEFAULT_THEME
      });
      terminal.open(pane);
      terminal.onData(function (data) {
        if (data && activeId === id) {
          callBridge('onInput', String(data));
        }
      });
    } catch (error) {
      reportError(error && error.message ? error.message : '终端初始化失败');
      if (pane.parentNode) {
        pane.parentNode.removeChild(pane);
      }
      return null;
    }

    var record = {
      id: String(id),
      pane: pane,
      terminal: terminal,
      pending: '',
      cols: 0,
      rows: 0,
      reportedCols: 0,
      reportedRows: 0
    };
    sessions[record.id] = record;
    applyThemeToRecord(record);
    return record;
  }

  function activateSession(id) {
    if (!id) {
      return;
    }
    var record = sessions[id] || createSession(id);
    if (!record) {
      return;
    }
    var key;
    for (key in sessions) {
      if (Object.prototype.hasOwnProperty.call(sessions, key)) {
        sessions[key].pane.style.display = key === record.id ? 'block' : 'none';
      }
    }
    activeId = record.id;
    fitRecord(record, false);
    reportSize(record);
    if (typeof window.requestAnimationFrame === 'function') {
      window.requestAnimationFrame(function () {
        if (activeId === record.id && sessions[record.id] === record) {
          fitRecord(record, true);
        }
      });
    }
  }

  function removeSession(id) {
    var record = sessions[id];
    if (!record) {
      return;
    }
    if (record.id === activeId) {
      activeId = null;
    }
    try {
      if (record.terminal && typeof record.terminal.dispose === 'function') {
        record.terminal.dispose();
      }
    } catch (e) {
      /* dispose 异常忽略 */
    }
    if (record.pane && record.pane.parentNode) {
      record.pane.parentNode.removeChild(record.pane);
    }
    delete sessions[id];
  }

  /* ------------------------- 主题同步 ------------------------- */

  function applyThemeToRecord(record) {
    if (!record || !currentTheme) {
      return;
    }
    if (record.terminal) {
      try {
        record.terminal.options.theme = currentTheme;
      } catch (e) {
        /* 主题参数异常时保留原配色 */
      }
    }
    if (record.pane) {
      record.pane.style.backgroundColor = currentTheme.background || '#0A0B0D';
    }
  }

  function applyTheme(theme, dark) {
    if (!theme || typeof theme !== 'object') {
      return;
    }
    currentTheme = theme;
    currentDark = dark !== false;
    var key;
    for (key in sessions) {
      if (Object.prototype.hasOwnProperty.call(sessions, key)) {
        applyThemeToRecord(sessions[key]);
      }
    }
    var background = theme.background || '#0A0B0D';
    var foreground = theme.foreground || '#E8EBEF';
    var doc = document.documentElement;
    doc.style.setProperty('--term-bg', background);
    doc.style.setProperty('--term-fg', foreground);
    doc.style.setProperty('--term-scrollbar', theme.brightBlack || '#2A303A');
    doc.style.backgroundColor = background;
    doc.style.colorScheme = currentDark ? 'dark' : 'light';
    if (document.body) {
      document.body.style.backgroundColor = background;
      document.body.style.color = foreground;
    }
    if (root) {
      root.style.backgroundColor = background;
    }
    var meta = document.querySelector('meta[name="color-scheme"]');
    if (meta) {
      meta.setAttribute('content', currentDark ? 'dark' : 'light');
    }
  }

  /* ------------------------- 对外接口 ------------------------- */

  var RioluTerminal = {

    createSession: function (id) {
      var record = createSession(id);
      if (record && activeId === null) {
        activateSession(record.id);
      }
    },

    setActive: function (id) {
      activateSession(id);
    },

    write: function (id, text) {
      if (text === null || text === undefined || text === '') {
        return;
      }
      var record = sessions[id] || createSession(id);
      if (!record) {
        return;
      }
      record.pending += String(text);
      scheduleFlush();
    },

    clear: function (id) {
      var record = sessions[id] || (activeId ? sessions[activeId] : null);
      if (!record) {
        return;
      }
      flushRecord(record);
      try {
        record.terminal.clear();
      } catch (e) {
        /* clear 异常忽略 */
      }
    },

    clearSession: function (id) {
      var record = sessions[id];
      if (!record) {
        return;
      }
      flushRecord(record);
      try {
        record.terminal.clear();
      } catch (e) {
        /* clear 异常忽略 */
      }
    },

    resetSession: function (id) {
      var record = sessions[id];
      if (!record) {
        return;
      }
      flushRecord(record);
      try {
        if (typeof record.terminal.reset === 'function') {
          record.terminal.reset();
        } else {
          record.terminal.clear();
        }
      } catch (e) {
        /* reset 异常忽略 */
      }
    },

    removeSession: function (id) {
      removeSession(id);
    },

    /** 外部强制设置当前活动面板尺寸 */
    resize: function (cols, rows) {
      var record = activeId ? sessions[activeId] : null;
      if (!record) {
        return;
      }
      var newCols = parseInt(cols, 10);
      var newRows = parseInt(rows, 10);
      if (isNaN(newCols) || isNaN(newRows)) {
        return;
      }
      applySize(record, Math.max(2, newCols), Math.max(1, newRows));
      record.reportedCols = record.cols;
      record.reportedRows = record.rows;
    },

    /** 修改字号：所有面板同步，再按新字体重算活动面板行列 */
    setFontSize: function (size) {
      var next = parseFloat(size);
      if (isNaN(next) || next <= 0) {
        return;
      }
      currentFontSize = next;
      var key;
      for (key in sessions) {
        if (Object.prototype.hasOwnProperty.call(sessions, key)) {
          var record = sessions[key];
          try {
            record.terminal.options.fontSize = next;
          } catch (e) {
            /* options 设置异常忽略 */
          }
        }
      }
      fitActive();
    },

    setTheme: function (theme, dark) {
      applyTheme(theme, dark);
    },

    /** 输入与软键盘由原生命令输入条负责 */
    focus: function () {}
  };

  window.RioluTerminal = RioluTerminal;

  /* ------------------------- 初始化 ------------------------- */

  function bindResize() {
    window.addEventListener('resize', fitActive);
    if (typeof window.ResizeObserver === 'function') {
      var observer = new window.ResizeObserver(function () {
        fitActive();
      });
      observer.observe(root);
    }
  }

  /** 页面加载前先用原生侧传入的底/字色铺底，避免亮色主题下先闪一下 */
  function readInitialTheme() {
    var theme = {};
    var key;
    for (key in DEFAULT_THEME) {
      if (Object.prototype.hasOwnProperty.call(DEFAULT_THEME, key)) {
        theme[key] = DEFAULT_THEME[key];
      }
    }
    var params = {};
    String(window.location.search || '').replace(/^\?/, '').split('&').forEach(function (pair) {
      if (!pair) {
        return;
      }
      var index = pair.indexOf('=');
      var name = index >= 0 ? pair.slice(0, index) : pair;
      var value = index >= 0 ? pair.slice(index + 1) : '';
      try {
        params[decodeURIComponent(name)] = decodeURIComponent(value);
      } catch (e) {
        /* 参数异常时忽略 */
      }
    });
    if (params.bg) {
      theme.background = params.bg;
      document.documentElement.style.setProperty('--term-bg', params.bg);
      document.documentElement.style.backgroundColor = params.bg;
      if (document.body) {
        document.body.style.backgroundColor = params.bg;
      }
    }
    if (params.fg) {
      theme.foreground = params.fg;
      document.documentElement.style.setProperty('--term-fg', params.fg);
    }
    currentDark = params.dark !== '0';
    document.documentElement.style.colorScheme = currentDark ? 'dark' : 'light';
    var meta = document.querySelector('meta[name="color-scheme"]');
    if (meta) {
      meta.setAttribute('content', currentDark ? 'dark' : 'light');
    }
    return theme;
  }

  function init() {
    root = document.getElementById('terminal');
    if (!root) {
      reportError('终端容器缺失');
      return;
    }
    if (typeof Terminal === 'undefined') {
      reportError('终端组件未能加载，请更新系统 WebView 后重试');
      return;
    }
    try {
      currentTheme = readInitialTheme();
      bindResize();
      callBridge('onReady');
    } catch (error) {
      reportError(error && error.message ? error.message : '终端初始化失败');
    }
  }

  window.addEventListener('error', function (event) {
    reportError(event && event.message ? event.message : '页面脚本出错');
  });

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();