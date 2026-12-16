/**
 * 终端页面逻辑：
 * 1. 创建 xterm 实例，并按容器尺寸估算行列数实现自适应；
 * 2. 把用户的输入按约定转发给原生侧（addJavascriptInterface 注入的 AndroidBridge）；
 * 3. 把原生侧下发的输出做合批处理，减少逐字符写入带来的开销。
 */
(function () {
  'use strict';

  /* ------------------------- 深色主题配色 ------------------------- */
  var THEME_BACKGROUND = '#0A0B0D';
  var THEME_FOREGROUND = '#E6E8EC';
  var THEME_CURSOR = '#E6E8EC';
  var THEME_CURSOR_ACCENT = '#0A0B0D';
  var THEME_SELECTION = '#2A2F3A';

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

  /* 输入缓冲区：累积本行已输入的可打印字符，回车时整行交给原生侧 */
  var inputBuffer = '';

  /* 输出合批：待写入终端的文本与定时器句柄 */
  var pendingOutput = '';
  var flushTimer = null;
  var flushScheduled = false;

  /* 外部（原生侧）强制指定的尺寸，以及指定时对应的容器尺寸 */
  var forcedCols = 0;
  var forcedRows = 0;
  var forcedContainerWidth = 0;
  var forcedContainerHeight = 0;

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
        fn.call(AndroidBridge, arg1);
      } else {
        fn.call(AndroidBridge, arg1, arg2);
      }
    } catch (e) {
      /* 原生侧异常不应影响终端页面 */
    }
  }

  /* ------------------------- 输入处理 ------------------------- */

  /**
   * 处理终端的输入数据。
   * 可打印字符进入缓冲区并逐字符上报（交由原生侧写入 PTY）；
   * 回车时把整行交给原生侧；退格只修正本地缓冲区；
   * Ctrl+C / Ctrl+D 以及其余控制序列按约定原样上报。
   * 本地不做任何回显，回显由远端 PTY 负责。
   */
  function handleInput(data) {
    if (data === null || data === undefined || data === '') {
      return;
    }
    data = String(data);

    /* ESC 开头的是 CSI 等控制序列（如方向键），整段原样交给原生侧解析 */
    if (data.charAt(0) === '\x1b') {
      callBridge('onInputLine', data);
      return;
    }

    var index = 0;
    while (index < data.length) {
      var code = data.charCodeAt(index);
      var ch = data.charAt(index);
      if (code >= 0xD800 && code <= 0xDBFF && index + 1 < data.length) {
        /* UTF-16 代理对：按完整码点处理，避免把一个字符拆成两半 */
        ch += data.charAt(index + 1);
        index += 2;
      } else {
        index += 1;
      }

      if (ch === '\r' || ch === '\n') {
        /* 回车：把本行整行内容交给原生侧，并清空缓冲区 */
        callBridge('onInputLine', inputBuffer + '\n');
        inputBuffer = '';
        continue;
      }
      if (ch === '\x03') {
        /* Ctrl+C：放弃当前输入行并把中断信号交给原生侧 */
        inputBuffer = '';
        callBridge('onInputLine', '\u0003');
        continue;
      }
      if (ch === '\x04') {
        /* Ctrl+D：把结束输入信号交给原生侧 */
        callBridge('onInputLine', '\u0004');
        continue;
      }
      if (ch === '\x7f') {
        /* 退格：仅从本地缓冲区里去掉最后一个字符 */
        inputBuffer = inputBuffer.slice(0, -1);
        continue;
      }
      if (ch < ' ') {
        /* 其余控制字符：原样透传给原生侧 */
        callBridge('onInputLine', ch);
        continue;
      }

      /* 可打印字符：进入缓冲区，同时逐字符上报给原生侧写入 PTY */
      inputBuffer += ch;
      callBridge('onInput', ch);
    }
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
    return container.clientWidth || container.getBoundingClientRect().width || 0;
  }

  function containerHeight() {
    if (!container) {
      return 0;
    }
    return container.clientHeight || container.getBoundingClientRect().height || 0;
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

  /**
   * 应用终端尺寸。
   * source 的含义：
   *   auto     —— 自动估算得到，尺寸变化需要上报给原生侧；
   *   external —— 来自原生侧的强制指定，原生侧已知晓，不再回传，避免形成回环；
   *   initial  —— 初始化时的首次计算，等 onReady 之后再统一上报。
   */
  function applySize(cols, rows, source) {
    if (cols !== currentCols || rows !== currentRows) {
      currentCols = cols;
      currentRows = rows;
      try {
        terminal.resize(cols, rows);
      } catch (e) {
        /* resize 异常忽略 */
      }
    }
    if (source === 'external') {
      reportedCols = cols;
      reportedRows = rows;
    } else if (source === 'auto') {
      reportSize(cols, rows);
    }
  }

  /**
   * 容器尺寸变化后重新估算行列数并调整终端。
   * 原生侧强制指定的尺寸在容器布局真正变化后才失效。
   */
  function fitToContainer() {
    if (!terminal) {
      return;
    }
    var width = containerWidth();
    var height = containerHeight();
    if (forcedCols && (width !== forcedContainerWidth || height !== forcedContainerHeight)) {
      /* 容器布局已经变化，原生侧先前指定的尺寸不再适用，恢复自动计算 */
      forcedCols = 0;
      forcedRows = 0;
    }
    if (forcedCols) {
      /* 保持原生侧指定的尺寸 */
      return;
    }
    var size = computeSize();
    applySize(size.cols, size.rows, 'auto');
  }

  /* ------------------------- 对外接口 ------------------------- */

  var RioluTerminal = {
    /**
     * 追加输出：先进入待写缓冲区，由合批逻辑合并后写入终端。
     */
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

    /**
     * 清屏：先刷新待写内容，保证输出顺序不被打乱。
     */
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

    /**
     * 外部强制设置终端尺寸。
     */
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
      forcedCols = newCols;
      forcedRows = newRows;
      forcedContainerWidth = containerWidth();
      forcedContainerHeight = containerHeight();
      applySize(newCols, newRows, 'external');
    },

    /**
     * 重置终端：重置渲染状态，同时丢弃未提交的输入行。
     */
    reset: function () {
      inputBuffer = '';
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

    /**
     * 修改字号：字号变化会影响字符宽度与行高，需要重新估算行列数。
     */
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
      /* 字号变化后字符宽度与行高都变了，之前按旧字号估出的强制尺寸不再适用，需要重新估算 */
      forcedCols = 0;
      forcedRows = 0;
      fitToContainer();
    }
  };

  /* 原生侧通过页面内的全局对象调用上述接口 */
  window.RioluTerminal = RioluTerminal;

  /* ------------------------- 初始化 ------------------------- */

  function bindResize() {
    window.addEventListener('resize', fitToContainer);
    /* 软键盘弹出收起等场景不一定触发 window.resize，用 ResizeObserver 补齐 */
    if (typeof window.ResizeObserver === 'function') {
      var observer = new window.ResizeObserver(function () {
        fitToContainer();
      });
      observer.observe(container);
    }
  }

  function init() {
    container = document.getElementById('terminal');
    if (!container || typeof Terminal === 'undefined') {
      return;
    }

    terminal = new Terminal({
      /* 等宽字体栈，保证列宽一致，便于估算行列数 */
      fontFamily: '"DejaVu Sans Mono", "Menlo", "Consolas", "Noto Sans Mono", "Liberation Mono", "Courier New", monospace',
      fontSize: DEFAULT_FONT_SIZE,
      lineHeight: LINE_HEIGHT,
      cursorBlink: true,
      scrollback: 5000,
      convertEol: false,
      allowProposedApi: true,
      theme: {
        background: THEME_BACKGROUND,
        foreground: THEME_FOREGROUND,
        cursor: THEME_CURSOR,
        cursorAccent: THEME_CURSOR_ACCENT,
        selectionBackground: THEME_SELECTION
      }
    });

    terminal.open(container);
    terminal.onData(handleInput);

    /* 初次进入时先按容器尺寸设定好行列，此时暂不上报，等就绪通知之后再统一上报 */
    var size = computeSize();
    applySize(size.cols, size.rows, 'initial');
    bindResize();

    /* 初始化阶段可能已有输出排队，这里统一冲刷一次 */
    flushOutput();

    /* 先通知原生侧终端已就绪，再上报初始尺寸，避免原生侧在就绪之前收到回调 */
    callBridge('onReady');
    reportSize(currentCols, currentRows);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
