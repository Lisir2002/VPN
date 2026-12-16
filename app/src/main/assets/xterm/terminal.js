/**
 * 终端页面逻辑：
 * 1. 创建 xterm 实例，并按容器尺寸估算行列数实现自适应；
 * 2. 把用户的按键原样转发给原生侧的会话（回显与行编辑由远端 PTY 负责）；
 * 3. 把原生侧下发的输出做合批处理，减少逐字符写入带来的开销。
 */
(function () {
  'use strict';

  /* ------------------------- 深色主题配色 ------------------------- */
  var THEME_BACKGROUND = '#0A0B0D';
  var THEME_FOREGROUND = '#E8EBEF';
  var THEME_CURSOR = '#F1F3F5';
  var THEME_CURSOR_ACCENT = '#0A0B0D';
  var THEME_SELECTION = '#2B3647';

  /* ------------------------- 终端参数 ------------------------- */
  var DEFAULT_FONT_SIZE = 14;
  var LINE_HEIGHT = 1.2;
  /* 等宽字体中单个字符的宽度约为字号的 0.6 倍，用来估算列数 */
  var CHAR_WIDTH_RATIO = 0.6;

  var container = null;
  var terminal = null;

  /* 当前生效的行列数 */
  var currentCols = 0;
  var currentRows = 0;
  /* 当前字号，变化后需要重新估算行列数 */
  var currentFontSize = DEFAULT_FONT_SIZE;

  /* 输出合批：待写入终端的文本与定时器句柄 */
  var pendingOutput = '';
  var flushTimer = null;
  var flushScheduled = false;

  /* 已经上报给原生侧的尺寸，用于去重 */
  var reportedCols = 0;
  var reportedRows = 0;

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
        /* 零参数方法不能多传一个 undefined，否则安卓桥可能按参数个数校验失败 */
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

  /* ------------------------- 输入处理 ------------------------- */

  /**
   * 处理 xterm 产生的输入数据。
   * xterm 给出的已经是终端协议需要的字节序列：
   * 回车是 \r，退格是 \x7f，Ctrl+C 是 \x03，方向键是 ESC 开头的控制序列；
   * 这里不做本地缓冲与本地回显，原样交给 PTY，由远端 shell 负责行编辑与回显。
   */
  function handleInput(data) {
    if (data === null || data === undefined || data === '') {
      return;
    }
    callBridge('onInput', String(data));
  }

  /* ------------------------- 输出合批 ------------------------- */

  /**
   * 把待写内容一次性写入终端。
   * xterm 内部已有缓冲，这里做合批主要是减少 JS 调用次数。
   */
  function flushOutput() {
    if (flushTimer !== null) {
      clearTimeout(flushTimer);
      flushTimer = null;
    }
    flushScheduled = false;
    if (!terminal || !pendingOutput) {
      return;
    }
    var data = pendingOutput;
    pendingOutput = '';
    try {
      terminal.write(data);
    } catch (e) {
      /* 写入异常不影响后续输出 */
    }
  }

  /**
   * 安排一次输出刷新：优先使用 requestAnimationFrame，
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
          flushOutput();
        }
      });
    }
    flushTimer = setTimeout(function () {
      if (flushScheduled) {
        flushOutput();
      }
    }, 16);
  }

  /* ------------------------- 尺寸计算 ------------------------- */

  function containerWidth() {
    if (!container) {
      return 0;
    }
    return container.clientWidth || 0;
  }

  function containerHeight() {
    if (!container) {
      return 0;
    }
    return container.clientHeight || 0;
  }

  /**
   * 根据容器尺寸与字号估算行列数：
   * 列数 = floor(宽度 / (字号 * 0.6))，行数 = floor(高度 / (字号 * 行高))。
   */
  function computeSize() {
    var width = containerWidth();
    var height = containerHeight();
    var cols = Math.floor(width / (currentFontSize * CHAR_WIDTH_RATIO));
    var rows = Math.floor(height / (currentFontSize * LINE_HEIGHT));
    if (!isFinite(cols) || cols < 2) {
      cols = 2;
    }
    if (!isFinite(rows) || rows < 1) {
      rows = 1;
    }
    return { cols: cols, rows: rows };
  }

  function reportSize(cols, rows) {
    if (cols === reportedCols && rows === reportedRows) {
      return;
    }
    reportedCols = cols;
    reportedRows = rows;
    callBridge('onResize', cols, rows);
  }

  function applySize(cols, rows) {
    var changed = cols !== currentCols || rows !== currentRows;
    currentCols = cols;
    currentRows = rows;
    if (terminal && changed) {
      try {
        terminal.resize(cols, rows);
      } catch (e) {
        /* resize 异常忽略 */
      }
    }
  }

  /** 容器尺寸变化后重新估算行列数并通知原生侧 */
  function fitToContainer() {
    if (!terminal) {
      return;
    }
    var size = computeSize();
    applySize(size.cols, size.rows);
    reportSize(size.cols, size.rows);
  }

  /** 把焦点交给 xterm 的隐藏输入框，软键盘才会弹出 */
  function focusTerminal() {
    if (!terminal) {
      return;
    }
    try {
      terminal.focus();
    } catch (e) {
      /* 聚焦失败不影响渲染 */
    }
  }

  /* ------------------------- 对外接口 ------------------------- */

  var RioluTerminal = {
    /** 追加输出：先进入待写缓冲区，由合批逻辑合并后写入终端 */
    write: function (text) {
      if (text === null || text === undefined) {
        return;
      }
      var data = String(text);
      if (!data) {
        return;
      }
      pendingOutput += data;
      scheduleFlush();
    },

    /** 清屏：先刷新待写内容，保证输出顺序不被打乱 */
    clear: function () {
      flushOutput();
      if (!terminal) {
        return;
      }
      try {
        terminal.clear();
      } catch (e) {
        /* clear 异常忽略 */
      }
    },

    /** 外部强制设置终端尺寸（原生侧已知道尺寸，不再回传） */
    resize: function (cols, rows) {
      var newCols = parseInt(cols, 10);
      var newRows = parseInt(rows, 10);
      if (isNaN(newCols) || isNaN(newRows)) {
        return;
      }
      if (newCols < 2) {
        newCols = 2;
      }
      if (newRows < 1) {
        newRows = 1;
      }
      applySize(newCols, newRows);
      reportedCols = newCols;
      reportedRows = newRows;
    },

    /** 重置终端：清空渲染状态 */
    reset: function () {
      flushOutput();
      if (!terminal) {
        return;
      }
      try {
        if (typeof terminal.reset === 'function') {
          terminal.reset();
        } else {
          terminal.clear();
        }
      } catch (e) {
        /* reset 异常忽略 */
      }
    },

    /** 修改字号：字号变化会影响字符宽度与行高，需要重新估算行列数 */
    setFontSize: function (size) {
      var next = parseFloat(size);
      if (isNaN(next) || next <= 0) {
        return;
      }
      currentFontSize = next;
      if (terminal) {
        try {
          terminal.options.fontSize = next;
        } catch (e) {
          /* options 设置异常忽略 */
        }
      }
      fitToContainer();
    },

    /** 聚焦终端 */
    focus: function () {
      focusTerminal();
    }
  };

  /* 原生侧通过页面内的全局对象调用上述接口 */
  window.RioluTerminal = RioluTerminal;

  /* ------------------------- 初始化 ------------------------- */

  function bindResize() {
    window.addEventListener('resize', fitToContainer);
    /* 软键盘弹出收起、转屏等场景不一定触发 window.resize，用 ResizeObserver 补齐 */
    if (typeof window.ResizeObserver === 'function') {
      var observer = new window.ResizeObserver(function () {
        fitToContainer();
      });
      observer.observe(container);
    }
  }

  function bindFocus() {
    /* 手指点终端时把焦点交给隐藏输入框，Android WebView 才会唤起软键盘 */
    var focus = function () {
      focusTerminal();
    };
    container.addEventListener('pointerdown', focus, { passive: true });
    container.addEventListener('touchend', focus, { passive: true });
    container.addEventListener('click', focus, { passive: true });
  }

  function reportError(message) {
    callBridge('onError', String(message || '未知错误'));
  }

  function init() {
    container = document.getElementById('terminal');
    if (!container) {
      reportError('终端容器缺失');
      return;
    }
    if (typeof Terminal === 'undefined') {
      reportError('终端组件未能加载，请更新系统 WebView 后重试');
      return;
    }

    try {
      terminal = new Terminal({
      /* 等宽字体栈，保证列宽一致，便于估算行列数 */
      fontFamily: '"JetBrains Mono", "Roboto Mono", "DejaVu Sans Mono", "Menlo", "Noto Sans Mono", "Courier New", monospace',
      fontSize: DEFAULT_FONT_SIZE,
      lineHeight: LINE_HEIGHT,
      letterSpacing: 0.2,
      cursorBlink: true,
      cursorStyle: 'bar',
      cursorWidth: 2,
      scrollback: 8000,
      convertEol: false,
      allowProposedApi: true,
      theme: {
        background: THEME_BACKGROUND,
        foreground: THEME_FOREGROUND,
        cursor: THEME_CURSOR,
        cursorAccent: THEME_CURSOR_ACCENT,
        selectionBackground: THEME_SELECTION,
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
      }
    });

    terminal.open(container);
    terminal.onData(handleInput);

    /* 初次进入时按容器尺寸设定好行列并上报 */
    var size = computeSize();
    applySize(size.cols, size.rows);
    bindResize();
    bindFocus();

    /* 初始化阶段可能已有输出排队，这里统一冲刷一次 */
    flushOutput();

      /* 先通知原生侧终端已就绪，再上报初始尺寸 */
      callBridge('onReady');
      reportSize(currentCols, currentRows);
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
