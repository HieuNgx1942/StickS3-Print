(function() {
  // Persistent state across re-injections so observer NEVER re-sends previous answers
  var state = window.__sticks3State = window.__sticks3State || {
    lastSentText: '',
    lastSentAt: 0,
    obsLastEl: null,
    obsLastSeen: '',
    obsStableCount: 0
  };
  var activeTimer = null;
  var observerTimer = null;
  var autoPushEnabled = true;

  function cancelWatch() {
    if (activeTimer) {
      clearInterval(activeTimer);
      activeTimer = null;
    }
  }

  function bridgeStatus(msg) {
    try {
      if (window.StickS3Bridge && window.StickS3Bridge.onGeminiStatus) {
        window.StickS3Bridge.onGeminiStatus(String(msg || ''));
      }
    } catch (e) {}
  }

  function bridgeDone(title, text) {
    cancelWatch();
    var clean = String(text || '').trim();
    if (clean) {
      state.lastSentText = clean;
      state.lastSentAt = Date.now();
      state.obsLastSeen = clean;
      state.obsStableCount = 0;
      var blocks = getResponseBlocks();
      if (blocks && blocks.length) state.obsLastEl = blocks[blocks.length - 1];
    }
    try {
      if (window.StickS3Bridge && window.StickS3Bridge.onGeminiDone) {
        window.StickS3Bridge.onGeminiDone(String(title || 'AI_Web'), clean);
      }
    } catch (e) {}
  }

  function bridgeError(msg) {
    cancelWatch();
    try {
      if (window.StickS3Bridge && window.StickS3Bridge.onGeminiError) {
        window.StickS3Bridge.onGeminiError(String(msg || 'Lỗi AI Web'));
      }
    } catch (e) {}
  }

  function bridgeNeedLogin(reason) {
    cancelWatch();
    try {
      if (window.StickS3Bridge && window.StickS3Bridge.onGeminiNeedLoginFallback) {
        window.StickS3Bridge.onGeminiNeedLoginFallback(String(reason || 'Trang AI yêu cầu đăng nhập'));
        return;
      }
    } catch (e) {}
    bridgeError(reason || 'Trang AI yêu cầu đăng nhập');
  }

  function isLoginGate() {
    var host = (location && location.hostname) ? location.hostname.toLowerCase() : '';
    if (host.indexOf('accounts.google.com') >= 0 || host.indexOf('auth.openai.com') >= 0) {
      return true;
    }
    var ed = findEditor();
    if (!ed) {
      var bodyTxt = (document.body && document.body.innerText) ? document.body.innerText.toLowerCase() : '';
      if (bodyTxt.indexOf('sign in') >= 0 || bodyTxt.indexOf('đăng nhập') >= 0 || bodyTxt.indexOf('log in') >= 0) {
        return true;
      }
    }
    return false;
  }

  function isSignInModalVisible() {
    var dialogs = document.querySelectorAll('[role="dialog"], .mat-mdc-dialog-container, .cdk-overlay-pane');
    for (var i = 0; i < dialogs.length; i++) {
      var d = dialogs[i];
      if (!d || d.offsetParent === null) continue;
      var t = (d.textContent || '').toLowerCase();
      if ((t.indexOf('sign in') >= 0 || t.indexOf('đăng nhập') >= 0) &&
          (t.indexOf('upload') >= 0 || t.indexOf('tải') >= 0 || t.indexOf('google') >= 0 || t.indexOf('file') >= 0 || t.indexOf('tệp') >= 0)) {
        return true;
      }
    }
    return false;
  }

  function tableToMarkdown(tbl) {
    var rows = tbl.querySelectorAll('tr');
    if (!rows || !rows.length) return '';
    var data = [];
    for (var r = 0; r < rows.length; r++) {
      var cells = rows[r].querySelectorAll('th, td');
      var rowArr = [];
      for (var c = 0; c < cells.length; c++) {
        rowArr.push(walk(cells[c]).replace(/\s+/g, ' ').trim());
      }
      if (rowArr.length) data.push(rowArr);
    }
    if (!data.length) return '';
    var headers = data[0];
    var out = '\n';
    if (data.length === 1) {
      out += '- ' + headers.join(' | ') + '\n';
      return out + '\n';
    }
    for (var i = 1; i < data.length; i++) {
      var row = data[i];
      var hasAny = false;
      for (var hc = 0; hc < row.length; hc++) {
        if ((row[hc] || '').trim()) { hasAny = true; break; }
      }
      if (!hasAny) continue;
      out += '---\n';
      for (var j = 0; j < row.length; j++) {
        var val = (row[j] || '').trim();
        if (!val) continue;
        var h = (j < headers.length && headers[j]) ? headers[j] : ('Cột ' + (j + 1));
        out += '- **' + h + ':** ' + val + '\n';
      }
    }
    return out + '\n';
  }

  function shouldSkipElement(el) {
    var tag = el.tagName.toLowerCase();
    if (tag === 'script' || tag === 'style' || tag === 'button' || tag === 'svg' ||
        tag === 'model-thoughts' || tag === 'mat-progress-bar' || tag === 'mat-spinner') {
      return true;
    }
    if (el.classList && (
        el.classList.contains('thoughts-container') ||
        el.classList.contains('thought-container') ||
        el.classList.contains('thinking-indicator') ||
        el.classList.contains('model-thoughts') ||
        el.classList.contains('buttons-container'))) {
      return true;
    }
    var tid = el.getAttribute ? (el.getAttribute('data-test-id') || el.getAttribute('data-testid') || '') : '';
    if (tid === 'thoughts') return true;
    return false;
  }

  function walk(el) {
    if (!el) return '';
    if (el.nodeType === 3) return el.nodeValue;
    if (el.nodeType !== 1) return '';
    if (shouldSkipElement(el)) return '';
    var tag = el.tagName.toLowerCase();
    if (tag === 'table') return tableToMarkdown(el);
    // Preserve fenced diagram blocks (plot, graph, bbt, variation, chart, geo, shape)
    if (tag === 'code-block' || tag === 'pre') {
      var codeEl = el.querySelector('code') || el;
      var cls = ((codeEl.className || '') + ' ' + (el.className || '')).toLowerCase();
      var hdrEl = el.querySelector('.code-block-decoration, .header, [data-test-id="code-block-header"]');
      var hdrTxt = '';
      if (hdrEl) {
        var readHdrNoBtn = function(node) {
          if (!node) return '';
          if (node.nodeType === 3) return node.nodeValue || '';
          if (node.nodeType !== 1) return '';
          if ((node.tagName || '').toLowerCase() === 'button') return ' ';
          var hb = '';
          for (var hi = 0; hi < node.childNodes.length; hi++) hb += readHdrNoBtn(node.childNodes[hi]);
          return hb;
        };
        hdrTxt = readHdrNoBtn(hdrEl).trim().toLowerCase();
      }
      var langMatch = cls.match(/language-(plot|graph|bbt|variation|chart|geo|shape)\b/);
      var lang = langMatch ? langMatch[1] : '';
      if (!lang) {
        var hTok = hdrTxt.split(/\s+/)[0];
        if (hTok === 'plot' || hTok === 'graph' || hTok === 'bbt' || hTok === 'variation' ||
            hTok === 'chart' || hTok === 'geo' || hTok === 'shape') {
          lang = hTok;
        }
      }
      if (lang) {
        var rawCode = '';
        if (codeEl !== el) {
          rawCode = (codeEl.textContent || '').trim();
        } else {
          var extractCodeText = function(node) {
            if (!node) return '';
            if (node.nodeType === 3) return node.nodeValue || '';
            if (node.nodeType !== 1) return '';
            var nt = (node.tagName || '').toLowerCase();
            if (nt === 'button' || nt === 'svg' || nt === 'style') return '';
            if (node.classList && (node.classList.contains('code-block-decoration') || node.classList.contains('header'))) return '';
            var dtid = node.getAttribute ? (node.getAttribute('data-test-id') || node.getAttribute('data-testid') || '') : '';
            if (dtid === 'code-block-header') return '';
            var buf = '';
            for (var ci = 0; ci < node.childNodes.length; ci++) buf += extractCodeText(node.childNodes[ci]);
            return buf;
          };
          rawCode = extractCodeText(el).trim();
        }
        return '\n```' + lang + '\n' + rawCode + '\n```\n\n';
      }
    }
    if (el.classList && (el.classList.contains('katex-display') || el.hasAttribute('data-math-display'))) {
      var ann = el.querySelector('annotation[encoding="application/x-tex"]');
      if (ann) return '\n$$' + ann.textContent.trim() + '$$\n';
      var dm = el.getAttribute('data-math');
      if (dm) return '\n$$' + dm.trim() + '$$\n';
    }
    if (el.classList && el.classList.contains('katex')) {
      var ann2 = el.querySelector('annotation[encoding="application/x-tex"]');
      if (ann2) return '$' + ann2.textContent.trim() + '$';
    }
    if (el.hasAttribute && el.hasAttribute('data-math')) {
      var dm2 = el.getAttribute('data-math').trim();
      var isBlk = el.classList && el.classList.contains('math-block');
      return isBlk ? ('\n$$' + dm2 + '$$\n') : ('$' + dm2 + '$');
    }
    if (tag === 'annotation' && (el.getAttribute('encoding') || '').indexOf('tex') >= 0) {
      return '$' + el.textContent.trim() + '$';
    }
    var inner = '';
    for (var i = 0; i < el.childNodes.length; i++) inner += walk(el.childNodes[i]);
    if (tag === 'h1') return '\n# ' + inner.trim() + '\n\n';
    if (tag === 'h2') return '\n## ' + inner.trim() + '\n\n';
    if (tag === 'h3') return '\n### ' + inner.trim() + '\n\n';
    if (tag === 'li') return '- ' + inner.trim() + '\n';
    if (tag === 'strong' || tag === 'b') return inner.trim() ? ('**' + inner.trim() + '**') : '';
    if (tag === 'p' || tag === 'div' || tag === 'pre') return inner.trim() ? (inner.trim() + '\n\n') : '';
    if (tag === 'br') return '\n';
    return inner;
  }

  // Keep only innermost leaf assistant response turns (never concatenate prior answers!)
  function filterLeafElements(nodeList) {
    var arr = [];
    for (var i = 0; i < nodeList.length; i++) {
      var el = nodeList[i];
      if (!el || !el.textContent || !el.textContent.trim()) continue;
      arr.push(el);
    }
    var leaves = [];
    for (var j = 0; j < arr.length; j++) {
      var candidate = arr[j];
      var hasChildMatch = false;
      for (var k = 0; k < arr.length; k++) {
        if (j !== k && candidate.contains(arr[k])) {
          hasChildMatch = true;
          break;
        }
      }
      if (!hasChildMatch) leaves.push(candidate);
    }
    return leaves;
  }

  function getResponseBlocks() {
    var groups = [
      'model-response message-content .markdown',
      'model-response message-content',
      'model-response .model-response-text',
      '[data-message-author-role="assistant"] .markdown',
      '[data-message-author-role="assistant"]',
      '[data-testid*="assistant-message"], .duckai-assistant-message',
      'message-content, .model-response-text, [data-message-author-role="model"]'
    ];
    for (var i = 0; i < groups.length; i++) {
      var list = document.querySelectorAll(groups[i]);
      if (list && list.length) {
        var leaves = filterLeafElements(list);
        if (leaves.length) return leaves;
      }
    }
    return [];
  }

  // Defensive prefix stripping: if a host container ever merges previous text, return ONLY the newest answer
  function stripPreviousPrefix(currentText, prevText) {
    var cur = String(currentText || '').trim();
    var prev = String(prevText || '').trim();
    if (!cur || !prev) return cur;
    if (cur === prev) return '';
    if (cur.indexOf(prev) === 0 && cur.length > prev.length) {
      return cur.slice(prev.length).trim();
    }
    if (prev.length > 80) {
      var tail = prev.slice(-80);
      var idx = cur.indexOf(tail);
      if (idx >= 0 && idx + tail.length < cur.length) {
        return cur.slice(idx + tail.length).trim();
      }
    }
    return cur;
  }

  function extractBlock(el) {
    if (!el) return '';
    return walk(el).replace(/\n{3,}/g, '\n\n').trim();
  }

  function extractLatest() {
    var blocks = getResponseBlocks();
    var target = blocks.length ? blocks[blocks.length - 1] : null;
    if (!target) {
      var sel = window.getSelection ? window.getSelection().toString() : '';
      return sel ? sel.trim() : '';
    }
    return extractBlock(target);
  }

  function findEditor() {
    var sels = [
      'rich-textarea .ql-editor',
      'rich-textarea [contenteditable="true"]',
      '#prompt-textarea',
      'textarea[name="user-prompt"]',
      'div[contenteditable="true"][role="textbox"]',
      'textarea'
    ];
    for (var i = 0; i < sels.length; i++) {
      var el = document.querySelector(sels[i]);
      if (el && el.offsetParent !== null) return el;
    }
    for (var j = 0; j < sels.length; j++) {
      var el2 = document.querySelector(sels[j]);
      if (el2) return el2;
    }
    return null;
  }

  function setEditorText(ed, text) {
    ed.focus();
    if (ed.tagName === 'TEXTAREA' || ed.tagName === 'INPUT') {
      var setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value');
      if (setter && setter.set && ed.tagName === 'TEXTAREA') {
        setter.set.call(ed, text);
      } else {
        ed.value = text;
      }
      ed.dispatchEvent(new Event('input', { bubbles: true }));
      ed.dispatchEvent(new Event('change', { bubbles: true }));
      return;
    }
    try {
      document.execCommand('selectAll', false, null);
      document.execCommand('delete', false, null);
      var ok = document.execCommand('insertText', false, text);
      if (!ok) ed.textContent = text;
    } catch (e) {
      ed.textContent = text;
    }
    try {
      ed.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }));
    } catch (e2) {
      ed.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }

  function isDisabled(btn) {
    if (!btn) return true;
    if (btn.disabled) return true;
    var ariaDis = btn.getAttribute('aria-disabled');
    if (ariaDis === 'true') return true;
    if (btn.classList && btn.classList.contains('disabled')) return true;
    return false;
  }

  function findSendButton() {
    var sels = [
      'button.send-button:not([disabled])',
      'button[data-test-id="send-button"]:not([disabled])',
      'button[data-testid="send-button"]:not([disabled])',
      'button[data-testid="fruitjuice-send-button"]:not([disabled])',
      'button[aria-label*="Send"]:not([disabled])',
      'button[aria-label*="Gửi"]:not([disabled])',
      'form button[type="submit"]:not([disabled])',
      'button[type="submit"]:not([disabled])'
    ];
    for (var i = 0; i < sels.length; i++) {
      var b = document.querySelector(sels[i]);
      if (b && !isDisabled(b) && b.offsetParent !== null) return b;
    }
    return null;
  }

  function isGenerating() {
    var sels = [
      'button[aria-label*="Stop"]',
      'button[aria-label*="Dừng"]',
      'button[data-test-id="stop-button"]',
      'button[data-testid="stop-button"]',
      '.stop-icon',
      '.result-streaming',
      'mat-icon[fonticon="stop"]'
    ];
    for (var i = 0; i < sels.length; i++) {
      var el = document.querySelector(sels[i]);
      if (el && el.offsetParent !== null) return true;
    }
    var icons = document.querySelectorAll('mat-icon, span.google-symbols');
    for (var j = 0; j < icons.length; j++) {
      if (icons[j].offsetParent === null) continue;
      var t = (icons[j].textContent || '').trim().toLowerCase();
      if (t === 'stop' || t === 'stop_circle') return true;
    }
    return false;
  }

  function triggerEnter(ed) {
    var evOpts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
    ed.dispatchEvent(new KeyboardEvent('keydown', evOpts));
    ed.dispatchEvent(new KeyboardEvent('keypress', evOpts));
    ed.dispatchEvent(new KeyboardEvent('keyup', evOpts));
  }

  function clickSendWithRetry(ed, maxTries, onSent) {
    var tries = 0;
    function step() {
      var btn = findSendButton();
      if (btn) {
        btn.click();
        if (onSent) onSent(true);
        return;
      }
      tries++;
      if (tries < maxTries) {
        setTimeout(step, 150);
      } else {
        triggerEnter(ed);
        if (onSent) onSent(false);
      }
    }
    step();
  }

  function watchResponse(prevCount, prevLastText, prevLastEl, title, cfg) {
    cancelWatch();
    var pollMs = (cfg && cfg.pollIntervalMs) ? cfg.pollIntervalMs : 450;
    var maxWait = (cfg && cfg.maxWaitMs) ? cfg.maxWaitMs : 90000;
    var stableNeed = (cfg && cfg.stableTicks) ? cfg.stableTicks : 3;
    var forceStableNeed = 10; // ~4.5s unchanged safeguard even if stop icon stays stuck

    var start = Date.now();
    var startedStreaming = false;
    var lastSeen = '';
    var stableCount = 0;
    var forceCount = 0;

    bridgeStatus('Chờ AI trả lời...');

    activeTimer = setInterval(function() {
      var elapsed = Date.now() - start;
      if (isSignInModalVisible() && !startedStreaming) {
        bridgeNeedLogin('Trang AI yêu cầu đăng nhập để trả lời');
        return;
      }
      var blocks = getResponseBlocks();
      var count = blocks.length;
      var lastEl = count ? blocks[count - 1] : null;
      var rawLast = lastEl ? extractBlock(lastEl) : '';
      var isNewNode = (lastEl && lastEl !== prevLastEl);
      var currentText = isNewNode ? rawLast : stripPreviousPrefix(rawLast, prevLastText);
      var hasNew = (count > prevCount || isNewNode || (rawLast && rawLast !== prevLastText)) && currentText.length > 0;
      var gen = isGenerating();

      if (hasNew && currentText.length > 0) {
        if (!startedStreaming) {
          startedStreaming = true;
          bridgeStatus('AI đang trả lời...');
        }
        if (currentText === lastSeen) {
          forceCount++;
          if (!gen) {
            stableCount++;
            if (stableCount >= stableNeed) {
              bridgeDone(title, currentText);
              return;
            }
          } else {
            stableCount = 0;
          }
          if (forceCount >= forceStableNeed) {
            bridgeDone(title, currentText);
            return;
          }
        } else {
          lastSeen = currentText;
          stableCount = 0;
          forceCount = 0;
        }
      }

      if (elapsed >= maxWait) {
        if (hasNew && currentText.length > 0) {
          bridgeDone(title, currentText);
        } else {
          bridgeError('Hết thời gian chờ AI');
        }
      }
    }, pollMs);
  }

  // Always-on background observer: auto-sends ONLY the newest single AI reply straight to StickS3
  function startAutoObserver() {
    if (observerTimer) clearInterval(observerTimer);
    var initBlocks = getResponseBlocks();
    if (initBlocks.length && !state.obsLastEl) {
      state.obsLastEl = initBlocks[initBlocks.length - 1];
      if (!state.lastSentText) {
        state.lastSentText = extractBlock(state.obsLastEl);
        state.obsLastSeen = state.lastSentText;
      }
    }
    observerTimer = setInterval(function() {
      if (!autoPushEnabled || activeTimer) return;
      if (Date.now() - state.lastSentAt < 3000) return;
      if (isLoginGate()) return;
      var blocks = getResponseBlocks();
      if (!blocks || !blocks.length) return;
      var curEl = blocks[blocks.length - 1];
      var rawText = extractBlock(curEl);
      if (!rawText) return;
      var currentText = (curEl !== state.obsLastEl) ? rawText : stripPreviousPrefix(rawText, state.lastSentText);
      if (!currentText || (curEl === state.obsLastEl && currentText === state.lastSentText)) {
        state.obsStableCount = 0;
        return;
      }
      if (currentText === state.obsLastSeen) {
        state.obsStableCount++;
        var gen = isGenerating();
        if ((!gen && state.obsStableCount >= 3) || state.obsStableCount >= 7) {
          state.obsStableCount = 0;
          state.obsLastEl = curEl;
          state.lastSentText = rawText;
          bridgeDone('AI', currentText);
        }
      } else {
        state.obsLastSeen = currentText;
        state.obsStableCount = 0;
      }
    }, 700);
  }

  function setAutoPush(enabled) {
    autoPushEnabled = !!enabled;
    if (autoPushEnabled && !observerTimer) {
      startAutoObserver();
    }
    return autoPushEnabled;
  }

  function askText(question, cfg) {
    cancelWatch();
    if (isLoginGate()) {
      bridgeNeedLogin('Trang AI hiện yêu cầu đăng nhập');
      return 'need_login';
    }
    var ed = findEditor();
    if (!ed) {
      bridgeNeedLogin('Chưa thấy ô nhập chat — hãy chọn ChatGPT/Duck.ai hoặc đăng nhập');
      return 'no_editor';
    }
    var blocks = getResponseBlocks();
    var prevCount = blocks.length;
    var prevLastEl = prevCount ? blocks[prevCount - 1] : null;
    var prevLastText = prevLastEl ? extractBlock(prevLastEl) : '';
    var prompt = ((cfg && cfg.textPromptPrefix) ? cfg.textPromptPrefix : '') + question;

    bridgeStatus('Đang gửi AI...');
    setEditorText(ed, prompt);
    setTimeout(function() {
      clickSendWithRetry(ed, 15, function() {
        watchResponse(prevCount, prevLastText, prevLastEl, 'AI', cfg);
      });
    }, 200);
    return 'ok';
  }

  function sendFileAsText(fileName, contentText, autoSend, cfg) {
    cancelWatch();
    if (isLoginGate()) {
      bridgeNeedLogin('Trang AI hiện yêu cầu đăng nhập');
      return 'need_login';
    }
    var ed = findEditor();
    if (!ed) {
      bridgeNeedLogin('Chưa thấy ô nhập chat — hãy chọn ChatGPT/Duck.ai hoặc đăng nhập');
      return 'no_editor';
    }
    var maxChars = 12000;
    var body = String(contentText || '').trim();
    if (!body) {
      bridgeError('File rỗng hoặc không đọc được chữ');
      return 'empty';
    }
    if (body.length > maxChars) {
      body = body.slice(0, maxChars) + '\n\n...[Đã cắt bớt để không tràn ô nhập chat]...';
    }
    var prefix = (cfg && cfg.filePromptPrefix)
      ? cfg.filePromptPrefix
      : 'Đọc nội dung tài liệu sau và tóm tắt / giải thích ngắn gọn bằng tiếng Việt (công thức LaTeX $...$ hoặc $$...$$; TUYỆT ĐỐI KHÔNG tạo hình ảnh, nếu cần đồ thị/biểu đồ hãy dùng code block ```plot/```bbt/```chart/```geo):';
    var prompt = prefix + '\n\n[File: ' + (fileName || 'tai_lieu') + ']\n' + body;

    var blocks = getResponseBlocks();
    var prevCount = blocks.length;
    var prevLastEl = prevCount ? blocks[prevCount - 1] : null;
    var prevLastText = prevLastEl ? extractBlock(prevLastEl) : '';

    bridgeStatus('Đang gửi tệp AI...');
    setEditorText(ed, prompt);
    if (autoSend) {
      setTimeout(function() {
        clickSendWithRetry(ed, 15, function() {
          watchResponse(prevCount, prevLastText, prevLastEl, fileName || 'AI_File', cfg);
        });
      }, 250);
    } else {
      bridgeStatus('Đã dán tệp vào AI');
    }
    return 'ok';
  }

  function clickUploadTrigger() {
    var sels = [
      'button[aria-label*="Upload"]',
      'button[aria-label*="Tải"]',
      'button[aria-label*="Add files"]',
      'button[aria-label*="Thêm tệp"]',
      'button[aria-label*="Open upload"]',
      '.upload-card-button'
    ];
    for (var i = 0; i < sels.length; i++) {
      var b = document.querySelector(sels[i]);
      if (b && b.offsetParent !== null) {
        b.click();
        return true;
      }
    }
    var icons = document.querySelectorAll('mat-icon, span.google-symbols');
    for (var j = 0; j < icons.length; j++) {
      var t = (icons[j].textContent || '').trim().toLowerCase();
      if (t === 'add' || t === 'add_circle' || t === 'attach_file') {
        var parentBtn = icons[j].closest('button');
        if (parentBtn && parentBtn.offsetParent !== null) {
          parentBtn.click();
          return true;
        }
      }
    }
    return false;
  }

  function clickUploadMenuItem() {
    var items = document.querySelectorAll('[role="menuitem"], .mat-mdc-menu-item, button');
    for (var i = 0; i < items.length; i++) {
      var txt = (items[i].textContent || '').toLowerCase();
      if (txt.indexOf('upload file') >= 0 || txt.indexOf('tải tệp') >= 0 || txt.indexOf('tải lên') >= 0 || txt.indexOf('từ thiết bị') >= 0) {
        items[i].click();
        return true;
      }
    }
    return false;
  }

  function askAudio(wavBase64, fileName, cfg) {
    cancelWatch();
    if (isLoginGate()) {
      bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
      return 'need_login';
    }
    var ed = findEditor();
    if (!ed) {
      bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
      return 'no_editor';
    }
    var blocks = getResponseBlocks();
    var prevCount = blocks.length;
    var prevLastEl = prevCount ? blocks[prevCount - 1] : null;
    var prevLastText = prevLastEl ? extractBlock(prevLastEl) : '';
    var audioPrompt = (cfg && cfg.audioPrompt) ? cfg.audioPrompt : 'Nghe file ghi âm tiếng Việt và trả lời súc tích. TUYỆT ĐỐI KHÔNG tạo hình ảnh; nếu cần đồ thị/biểu đồ hãy dùng code block ```plot/```bbt/```chart/```geo.';

    bridgeStatus('Đang gửi ghi âm AI...');

    var injected = false;
    try {
      var binStr = atob(wavBase64);
      var bytes = new Uint8Array(binStr.length);
      for (var i = 0; i < binStr.length; i++) bytes[i] = binStr.charCodeAt(i);
      var file = new File([bytes], fileName || 'sticks3_voice.wav', { type: 'audio/wav' });
      var inputs = document.querySelectorAll('input[type="file"]');
      if (inputs && inputs.length && typeof DataTransfer !== 'undefined') {
        var dt = new DataTransfer();
        dt.items.add(file);
        var inp = inputs[inputs.length - 1];
        inp.files = dt.files;
        inp.dispatchEvent(new Event('change', { bubbles: true }));
        inp.dispatchEvent(new Event('input', { bubbles: true }));
        injected = true;
      }
    } catch (e) {}

    if (!injected) {
      if (clickUploadTrigger()) {
        setTimeout(function() {
          if (isSignInModalVisible()) {
            bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
            return;
          }
          clickUploadMenuItem();
          setTimeout(function() {
            if (isSignInModalVisible()) {
              bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
            }
          }, 500);
        }, 350);
      } else {
        bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
        return 'need_login';
      }
    }

    setTimeout(function() {
      if (isSignInModalVisible()) {
        bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
        return;
      }
      setEditorText(ed, audioPrompt);
      var waitStart = Date.now();
      var sendTimer = setInterval(function() {
        if (isSignInModalVisible()) {
          clearInterval(sendTimer);
          bridgeNeedLogin('Gemini yêu cầu đăng nhập Google để đính kèm file ghi âm');
          return;
        }
        var uploading = document.querySelector('mat-progress-bar, mat-spinner, [role="progressbar"], .upload-spinner');
        var btn = findSendButton();
        var elapsed = Date.now() - waitStart;
        if (btn && (!uploading || elapsed > 6000) && elapsed >= 1200) {
          clearInterval(sendTimer);
          btn.click();
          watchResponse(prevCount, prevLastText, prevLastEl, 'Gemini_Voice', cfg);
          return;
        }
        if (elapsed > 12000) {
          clearInterval(sendTimer);
          clickSendWithRetry(ed, 5, function() {
            watchResponse(prevCount, prevLastText, prevLastEl, 'Gemini_Voice', cfg);
          });
        }
      }, 450);
    }, 650);

    return 'ok';
  }

  // Re-installing replaces old observer cleanly without double intervals
  if (window.__sticks3 && window.__sticks3.stopObserver) {
    try { window.__sticks3.stopObserver(); } catch (e) {}
  }

  window.__sticks3 = {
    version: 7,
    extractLatest: extractLatest,
    askText: askText,
    sendFileAsText: sendFileAsText,
    askAudio: askAudio,
    cancelWatch: cancelWatch,
    setAutoPush: setAutoPush,
    stopObserver: function() { if (observerTimer) { clearInterval(observerTimer); observerTimer = null; } }
  };

  startAutoObserver();
})();
