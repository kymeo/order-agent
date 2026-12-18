(function () {
  'use strict';

  var state = {
    adminBase: 'http://localhost:8081',
    threadId: null,
    running: false,
    decision: null,
    finalStatus: null,
    resumed: false,
    citations: [],
    seen: new Set(),
    ledgerTab: 'ledger',
    abort: null,
    config: null
  };

  var LEDGER_TABS = {
    ledger: {
      endpoint: 'ledger',
      columns: [
        { key: 'action', label: '动作' },
        { key: 'order_id', label: '订单', type: 'id' },
        { key: 'status', label: '状态', type: 'status' },
        { key: 'operation_id', label: 'operation_id', type: 'id' },
        { key: 'created_at', label: '时间', type: 'time' }
      ]
    },
    refunds: {
      endpoint: 'refunds',
      columns: [
        { key: 'refund_id', label: '退款单', type: 'id' },
        { key: 'order_id', label: '订单', type: 'id' },
        { key: 'amount_cents', label: '金额', type: 'money' },
        { key: 'status', label: '状态', type: 'status' },
        { key: 'approval_id', label: '审批单', type: 'id' }
      ]
    },
    transactions: {
      endpoint: 'transactions',
      columns: [
        { key: 'txn_id', label: '流水', type: 'id' },
        { key: 'refund_id', label: '退款单', type: 'id' },
        { key: 'amount_cents', label: '金额', type: 'money' },
        { key: 'status', label: '状态', type: 'status' },
        { key: 'attempts', label: '次数' }
      ]
    },
    wallets: {
      endpoint: 'wallets',
      columns: [
        { key: 'user_id', label: '用户' },
        { key: 'balance_cents', label: '余额', type: 'money' },
        { key: 'updated_at', label: '时间', type: 'time' }
      ]
    }
  };

  function $(selector) { return document.querySelector(selector); }
  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) { node.className = className; }
    if (text !== undefined && text !== null) { node.textContent = String(text); }
    return node;
  }
  function clear(node) { while (node.firstChild) { node.removeChild(node.firstChild); } }

  function scrollChatToEnd() {
    var pane = chatLog.closest('.pane');
    if (pane) { pane.scrollTop = pane.scrollHeight; }
  }

  function followTrace() {
    var pane = traceFeed.closest('.pane');
    if (!pane) { return; }
    if (pane.scrollHeight - pane.scrollTop - pane.clientHeight < 140) {
      pane.scrollTop = pane.scrollHeight;
    }
  }

  var chatLog, traceFeed, metricsBox, approvalList, approvalCount, ledgerTable, toastBox;
  var orderInput, userInput, messageInput, sendBtn, cancelBtn, resetBtn, refreshBtn;
  var llmChip, threadChip, adminBaseLabel;

  function init() {
    chatLog = $('#chat-log');
    traceFeed = $('#trace-feed');
    metricsBox = $('#metrics');
    approvalList = $('#approval-list');
    approvalCount = $('#approval-count');
    ledgerTable = $('#ledger-table');
    toastBox = $('#toast');
    orderInput = $('#order-id');
    userInput = $('#user-id');
    messageInput = $('#message');
    sendBtn = $('#send-btn');
    cancelBtn = $('#cancel-btn');
    resetBtn = $('#reset-btn');
    refreshBtn = $('#refresh-ledger');
    llmChip = $('#llm-chip');
    threadChip = $('#thread-chip');
    adminBaseLabel = $('#admin-base');

    $('#chat-form').addEventListener('submit', function (event) {
      event.preventDefault();
      submitChat();
    });
    document.querySelectorAll('.script').forEach(function (button) {
      button.addEventListener('click', function () { runScript(button); });
    });
    cancelBtn.addEventListener('click', cancelRun);
    resetBtn.addEventListener('click', resetDemo);
    refreshBtn.addEventListener('click', function () {
      loadApprovals();
      loadLedger(state.ledgerTab);
    });
    approvalList.addEventListener('click', onApprovalClick);
    document.querySelectorAll('.ledger-tabs button').forEach(function (tab) {
      tab.addEventListener('click', function () { selectLedgerTab(tab.getAttribute('data-ledger')); });
    });
    window.setInterval(function () {
      if (!document.hidden) { loadApprovals(); }
    }, 5000);

    loadConfig();
    loadApprovals();
    loadLedger(state.ledgerTab);
  }

  /* ---------- config & formatting ---------- */
  async function loadConfig() {
    try {
      var response = await fetch('/api/config');
      if (!response.ok) { return; }
      var config = await response.json();
      state.config = config;
      if (config.mcpAdminBaseUrl) {
        state.adminBase = String(config.mcpAdminBaseUrl).replace(/\/+$/, '');
      }
      llmChip.textContent = 'LLM ' + (config.llmMode || '-');
      llmChip.title = 'model ' + (config.model || '-');
      llmChip.dataset.tone = config.llmMode === 'real' ? 'pass' : 'hold';
      adminBaseLabel.textContent = state.adminBase;
      adminBaseLabel.title = state.adminBase;
    } catch (error) {
      llmChip.textContent = 'LLM 不可用';
      llmChip.dataset.tone = 'deny';
    }
  }

  function fmtYuan(cents) {
    if (cents === null || cents === undefined || cents === '') { return '—'; }
    var value = Number(cents);
    if (!Number.isFinite(value)) { return '—'; }
    return '¥' + (value / 100).toFixed(2);
  }

  function fmtCents(cents) {
    var value = Number(cents);
    if (!Number.isFinite(value)) { return '—'; }
    return value.toLocaleString('zh-CN') + ' 分';
  }

  function fmtTime(value) {
    if (!value) { return '—'; }
    var date = new Date(value);
    if (Number.isNaN(date.getTime())) { return String(value); }
    function pad(n) { return String(n).padStart(2, '0'); }
    return pad(date.getMonth() + 1) + '-' + pad(date.getDate()) + ' '
      + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
  }

  function truncate(value, max) {
    var text = String(value === null || value === undefined ? '' : value);
    if (text.length <= max) { return text; }
    return text.slice(0, max - 1) + '…';
  }

  function yuanToCents(text) {
    var raw = String(text || '').trim();
    var match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(raw);
    if (!match) { return null; }
    var whole = Number(match[1]);
    var frac = (match[2] || '').padEnd(2, '0');
    var cents = whole * 100 + Number(frac);
    return Number.isSafeInteger(cents) && cents > 0 ? cents : null;
  }

  function amountNode(cents) {
    var wrap = el('span', 'amount');
    wrap.appendChild(el('strong', null, fmtYuan(cents)));
    wrap.appendChild(el('span', 'cents', fmtCents(cents)));
    return wrap;
  }

  function toneForStatus(status) {
    var value = String(status || '').toUpperCase();
    if (['COMPLETED', 'APPROVED', 'MODIFIED_AND_APPROVED', 'SUCCEEDED', 'REFUNDED', 'AUTO_APPROVED'].indexOf(value) >= 0) { return 'pass'; }
    if (['WAITING_APPROVAL', 'PENDING', 'PENDING_APPROVAL', 'IN_PROGRESS', 'PROCESSING', 'REFUND_PENDING'].indexOf(value) >= 0) { return 'hold'; }
    if (['DENIED', 'DENY', 'REJECTED', 'FAILED', 'ERROR'].indexOf(value) >= 0) { return 'deny'; }
    return 'muted';
  }

  function toneForDecision(decision) {
    var value = String(decision || '').toUpperCase();
    if (value === 'DENY') { return 'deny'; }
    if (value === 'REQUIRE_HITL') { return 'hold'; }
    if (value.indexOf('AUTO') === 0) { return 'pass'; }
    return 'muted';
  }

  function statusLabel(status) {
    var map = {
      COMPLETED: '已完成', WAITING_APPROVAL: '待审批', CANCELLED: '已取消', REJECTED: '已拒绝',
      FAILED: '失败', RUNNING: '运行中', APPROVED: '已批准', MODIFIED_AND_APPROVED: '改额批准'
    };
    return map[String(status || '').toUpperCase()] || String(status || '');
  }

  function toast(message, tone) {
    toastBox.textContent = message;
    toastBox.className = 'toast' + (tone === 'err' ? ' err' : '');
    toastBox.hidden = false;
    window.clearTimeout(toast._timer);
    toast._timer = window.setTimeout(function () { toastBox.hidden = true; }, 4200);
  }

  function updateThreadChip(label, tone) {
    threadChip.textContent = label;
    if (tone) { threadChip.dataset.tone = tone; } else { delete threadChip.dataset.tone; }
    threadChip.title = state.threadId ? 'threadId ' + state.threadId : '当前会话状态';
  }

  function setRunning(running) {
    state.running = running;
    sendBtn.disabled = running;
    sendBtn.textContent = running ? '运行中…' : '发送申请';
    cancelBtn.disabled = !running || !state.threadId;
    document.querySelectorAll('.script').forEach(function (button) { button.disabled = running; });
  }

  /* ---------- scripts & chat ---------- */
  function runScript(button) {
    if (state.running) { return; }
    orderInput.value = button.getAttribute('data-order') || '';
    userInput.value = button.getAttribute('data-user') || '';
    messageInput.value = button.getAttribute('data-message') || '';
    submitChat();
  }

  function resetRunView(keepThreadId) {
    clear(chatLog);
    clear(traceFeed);
    clear(metricsBox);
    state.decision = null;
    state.finalStatus = null;
    state.resumed = false;
    state.citations = [];
    if (!keepThreadId) { state.threadId = null; }
  }

  function addUserMessage(text) {
    var card = el('div', 'chat-user');
    card.appendChild(el('span', 'eyebrow', '买家申请'));
    card.appendChild(el('p', 'chat-text', text));
    chatLog.appendChild(card);
    scrollChatToEnd();
  }

  function addAgentCard(options) {
    var card = el('article', 'agent-card');
    card.dataset.tone = options.tone || 'muted';
    if (options.stamp) {
      var stamp = el('span', 'stamp ' + card.dataset.tone, options.stamp);
      stamp.setAttribute('aria-hidden', 'true');
      card.appendChild(stamp);
    }
    card.appendChild(el('span', 'eyebrow', options.label || 'Agent 回复'));
    card.appendChild(el('p', 'chat-text', options.text || ''));
    if (options.citations && options.citations.length) {
      var row = el('div', 'cite-chips');
      options.citations.forEach(function (id) { row.appendChild(el('span', 'cite-chip', '[' + id + ']')); });
      card.appendChild(row);
    }
    chatLog.appendChild(card);
    scrollChatToEnd();
  }

  function finalStamp() {
    if (state.finalStatus === 'WAITING_APPROVAL') { return { text: '待审批', tone: 'hold' }; }
    if (state.finalStatus === 'REJECTED') { return { text: '已拒绝', tone: 'deny' }; }
    if (state.finalStatus === 'CANCELLED') { return { text: '已取消', tone: 'muted' }; }
    if (state.finalStatus === 'FAILED') { return { text: '异常', tone: 'deny' }; }
    if (state.decision === 'DENY') { return { text: '拒退', tone: 'deny' }; }
    if (state.resumed) { return { text: '已批准退款', tone: 'pass' }; }
    if (state.decision === 'AUTO_APPROVE_FAST') { return { text: '秒退通过', tone: 'pass' }; }
    if (state.decision === 'AUTO_APPROVE_AUDITED') { return { text: '审核通过', tone: 'pass' }; }
    return { text: '已完成', tone: 'pass' };
  }

  async function submitChat() {
    if (state.running) { return; }
    var orderId = orderInput.value.trim();
    var userId = userInput.value.trim();
    var message = messageInput.value.trim();
    if (!userId || !message) {
      toast('用户和申请内容不能为空', 'err');
      return;
    }
    resetRunView(false);
    addUserMessage(message);
    setRunning(true);
    updateThreadChip('运行中', null);
    state.abort = new AbortController();

    try {
      var response = await fetch('/api/chat/stream', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Accept': 'text/event-stream' },
        body: JSON.stringify({ userId: userId, orderId: orderId || null, message: message, mode: 'graph' }),
        signal: state.abort.signal
      });
      if (!response.ok) {
        var detail = '请求失败 (' + response.status + ')';
        try {
          var failure = await response.json();
          if (failure && failure.error) { detail = failure.error; }
        } catch (ignored) { /* not json */ }
        state.finalStatus = 'FAILED';
        addAgentCard({ label: '请求失败', text: detail, stamp: '异常', tone: 'deny' });
        updateThreadChip('失败', 'deny');
        return;
      }
      await consumeSse(response);
    } catch (error) {
      if (error && error.name === 'AbortError') {
        addAgentCard({ label: '运行已取消', text: '已停止接收本次运行的事件。', stamp: '已取消', tone: 'muted' });
      } else {
        addAgentCard({ label: '连接中断', text: '无法继续读取事件流：' + (error && error.message ? error.message : error), stamp: '异常', tone: 'deny' });
      }
    } finally {
      state.abort = null;
      setRunning(false);
      if (state.threadId) { await refreshThreadChip(); }
      loadApprovals();
      loadLedger(state.ledgerTab);
    }
  }

  async function consumeSse(response) {
    var reader = response.body.getReader();
    var decoder = new TextDecoder('utf-8');
    var buffer = '';
    while (true) {
      var chunk = await reader.read();
      if (chunk.done) { break; }
      buffer += decoder.decode(chunk.value, { stream: true });
      var boundary;
      while ((boundary = buffer.indexOf('\n\n')) >= 0) {
        var block = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        var event = parseSseBlock(block);
        if (event) { handleEvent(event); }
      }
    }
    if (buffer.trim()) {
      var last = parseSseBlock(buffer);
      if (last) { handleEvent(last); }
    }
  }

  function parseSseBlock(block) {
    var dataLines = [];
    String(block || '').split(/\r?\n/).forEach(function (line) {
      if (line.indexOf('data:') === 0) {
        var payload = line.slice(5);
        if (payload.charAt(0) === ' ') { payload = payload.slice(1); }
        dataLines.push(payload);
      }
    });
    if (!dataLines.length) { return null; }
    try { return JSON.parse(dataLines.join('\n')); } catch (error) { return null; }
  }

  function eventKey(event) {
    return [event.threadId || '', event.type || '', event.timestamp || '', event.node || '', event.content || ''].join('|');
  }

  function handleEvent(event) {
    if (!event || !event.type) { return; }
    var key = eventKey(event);
    if (state.seen.has(key)) { return; }
    state.seen.add(key);
    var meta = event.metadata || {};

    if (event.type === 'thread') {
      state.threadId = event.threadId;
      updateThreadChip('运行中', null);
      cancelBtn.disabled = !state.running;
    } else if (event.type === 'node') {
      appendTraceNode(event);
      if (event.node === 'finalize' && String(meta.phase || '') === 'exit') {
        appendEndRow(event, state.finalStatus || 'COMPLETED');
      }
    } else if (event.type === 'citation') {
      if (meta.clauseId) { state.citations.push(String(meta.clauseId)); }
      appendCitation(event);
    } else if (event.type === 'guard') {
      if (meta.decision) { state.decision = String(meta.decision); }
      appendGuard(event);
    } else if (event.type === 'tool_call' || event.type === 'tool_result') {
      appendTool(event);
    } else if (event.type === 'interrupt') {
      appendInterrupt(event);
      loadApprovals();
    } else if (event.type === 'resumed') {
      state.resumed = true;
      appendNoticeCard(event, 'resumed', '会话续跑', meta.approval_id ? '审批单 ' + meta.approval_id : '');
    } else if (event.type === 'cancelled') {
      state.finalStatus = 'CANCELLED';
      addAgentCard({ label: '运行已取消', text: event.content || '请求已取消，未提交任何退款或审批预占。', stamp: '已取消', tone: 'muted' });
      appendNoticeCard(event, 'cancelled', '运行已取消', '');
      updateThreadChip('已取消', 'muted');
    } else if (event.type === 'error') {
      state.finalStatus = 'FAILED';
      addAgentCard({ label: '运行失败', text: event.content || '处理失败', stamp: '异常', tone: 'deny' });
      appendNoticeCard(event, 'error', '运行失败', event.content || '');
      updateThreadChip('失败', 'deny');
    } else if (event.type === 'final') {
      state.finalStatus = String(meta.status || 'COMPLETED');
      var stamp = finalStamp();
      addAgentCard({ label: 'Agent 回复', text: event.content || '', stamp: stamp.text, tone: stamp.tone, citations: state.citations });
      updateThreadChip(statusLabel(state.finalStatus), toneForStatus(state.finalStatus));
      loadLedger(state.ledgerTab);
    } else if (event.type === 'metrics') {
      updateMetrics(meta);
    }
  }

  /* ---------- trace rendering ---------- */
  function appendTraceRow(item) {
    traceFeed.appendChild(item);
    followTrace();
  }

  function appendTraceNode(event) {
    var meta = event.metadata || {};
    var phase = String(meta.phase || '');
    var row = el('div', 'trace-node-row ' + (phase === 'enter' ? 'enter' : 'exit'));
    row.appendChild(el('span', null, event.node || 'node'));
    row.appendChild(el('span', 'phase', phase === 'enter' ? '进入' : '完成'));
    if (meta.intent) { row.appendChild(el('span', 'phase', 'intent=' + meta.intent)); }
    var item = el('li', 'trace-node');
    item.appendChild(row);
    appendTraceRow(item);
  }

  function appendCitation(event) {
    var meta = event.metadata || {};
    var item = el('li', 'trace-citation');
    var card = el('article', 'trace-card citation');
    var top = el('div', 'card-top');
    top.appendChild(el('span', 'clause-chip', meta.clauseId || 'clause'));
    top.appendChild(el('span', 'card-title', meta.title || '政策条款'));
    card.appendChild(top);
    card.appendChild(el('p', 'card-sub', event.content || ''));
    var metaLine = [];
    if (meta.retrievalMode) { metaLine.push(String(meta.retrievalMode)); }
    if (meta.policyVersion) { metaLine.push('版本 ' + meta.policyVersion); }
    if (meta.score !== undefined && meta.score !== null) { metaLine.push('score ' + Number(meta.score).toFixed(3)); }
    if (metaLine.length) { card.appendChild(el('div', 'card-meta', metaLine.join(' · '))); }
    item.appendChild(card);
    appendTraceRow(item);
  }

  function appendGuard(event) {
    var meta = event.metadata || {};
    var decision = String(meta.decision || 'UNKNOWN');
    var tone = toneForDecision(decision);
    var item = el('li', 'trace-guard');
    var card = el('article', 'trace-card guard');
    var top = el('div', 'card-top');
    top.appendChild(el('span', 'card-title', '规则守卫'));
    top.appendChild(el('span', 'badge ' + tone, decision));
    card.appendChild(top);
    if (meta.reason) { card.appendChild(el('p', 'card-sub', meta.reason)); }
    var line = el('div', 'card-meta');
    if (meta.rule_code) { line.appendChild(el('span', null, '规则 ' + meta.rule_code + ' · ')); }
    if (meta.policy_version) { line.appendChild(el('span', null, '政策 ' + meta.policy_version + ' · ')); }
    line.appendChild(el('span', null, '申请 '));
    line.appendChild(amountNode(meta.amount_cents));
    if (meta.approved_amount_cents !== undefined && meta.approved_amount_cents !== null
        && String(meta.approved_amount_cents) !== String(meta.amount_cents)) {
      line.appendChild(el('span', null, ' · 通过 '));
      line.appendChild(amountNode(meta.approved_amount_cents));
    }
    card.appendChild(line);
    item.appendChild(card);
    appendTraceRow(item);
  }

  function appendTool(event) {
    var meta = event.metadata || {};
    var name = meta.name || 'tool';
    var item = el('li', 'trace-tool');
    var row = el('div', 'trace-tool-row');
    var call = event.type === 'tool_call';
    row.appendChild(el('span', 'arrow', call ? '→' : '←'));
    row.appendChild(el('span', 'tool-name', name));
    if (call) {
      row.appendChild(el('span', 'tool-detail', '请求'));
      row.appendChild(el('details', null, ''));
      var details = row.querySelector('details');
      details.appendChild(el('summary', null, '入参'));
      details.appendChild(el('pre', null, JSON.stringify(meta.args || {}, null, 2)));
    } else {
      var parts = [];
      if (meta.ok !== undefined) { parts.push('ok=' + meta.ok); }
      if (meta.decision) { parts.push('decision=' + meta.decision); }
      if (meta.rule_code) { parts.push('rule=' + meta.rule_code); }
      if (meta.operation_id) { parts.push('op=' + truncate(meta.operation_id, 18)); }
      if (meta.replayed) { parts.push('replayed'); }
      row.appendChild(el('span', 'tool-detail', parts.join(' · ')));
      if (event.content) {
        var content = el('span', 'tool-detail', '· ' + truncate(event.content, 90));
        row.appendChild(content);
      }
    }
    item.appendChild(row);
    appendTraceRow(item);
  }

  function appendInterrupt(event) {
    var meta = event.metadata || {};
    var item = el('li', 'trace-guard');
    var card = el('article', 'trace-card interrupt');
    var top = el('div', 'card-top');
    top.appendChild(el('span', 'card-title', '等待主管审批'));
    top.appendChild(el('span', 'badge hold', 'HITL'));
    card.appendChild(top);
    var line = el('div', 'card-meta');
    if (meta.approval_id) { line.appendChild(el('span', null, '审批单 ' + meta.approval_id + ' · ')); }
    if (meta.rule_code) { line.appendChild(el('span', null, meta.rule_code + ' · ')); }
    line.appendChild(amountNode(meta.amount_cents));
    card.appendChild(line);
    card.appendChild(el('p', 'card-sub', '在右侧「待审批」里批准、改额或拒绝，会话会在同一 thread 上继续。'));
    item.appendChild(card);
    appendTraceRow(item);
  }

  function appendNoticeCard(event, kind, title, detail) {
    var item = el('li', 'trace-notice');
    var card = el('article', 'trace-card ' + kind);
    var top = el('div', 'card-top');
    top.appendChild(el('span', 'card-title', title));
    if (event.metadata && event.metadata.approval_id) {
      top.appendChild(el('span', 'clause-chip', event.metadata.approval_id));
    }
    card.appendChild(top);
    if (detail) { card.appendChild(el('p', 'card-sub', detail)); }
    if (event.content) { card.appendChild(el('p', 'card-sub', event.content)); }
    item.appendChild(card);
    appendTraceRow(item);
  }

  function appendEndRow(event, status) {
    var item = el('li', 'trace-end');
    item.textContent = '会话 ' + (event.threadId || state.threadId || '-') + ' · ' + status
      + (event.metadata && event.metadata.status ? ' · ' + event.metadata.status : '');
    appendTraceRow(item);
  }

  function updateMetrics(meta) {
    clear(metricsBox);
    var entries = [
      ['LLM', meta.llmMode || '-'],
      ['延迟', (meta.latencyMs !== undefined ? meta.latencyMs : '-') + 'ms'],
      ['TTFT', (meta.ttftMs !== undefined ? meta.ttftMs : '-') + 'ms'],
      ['tokens', (meta.promptTokens !== undefined ? meta.promptTokens : 0) + '+' + (meta.completionTokens !== undefined ? meta.completionTokens : 0)],
      ['步数', meta.steps !== undefined ? meta.steps : '-']
    ];
    entries.forEach(function (entry) {
      var chip = el('span', 'metric', entry[0] + ' ' + entry[1]);
      metricsBox.appendChild(chip);
    });
  }

  /* ---------- cancel / reset ---------- */
  async function cancelRun() {
    if (!state.running) { return; }
    var threadId = state.threadId;
    cancelBtn.disabled = true;
    if (threadId) {
      try {
        await fetch('/api/threads/' + encodeURIComponent(threadId) + '/cancel', { method: 'POST' });
      } catch (ignored) { /* abort still cancels the stream */ }
    }
    if (state.abort) { state.abort.abort(); }
    toast('已请求取消本次运行');
    window.setTimeout(function () { if (threadId) { refreshThreadChip(); } }, 400);
    loadApprovals();
    loadLedger(state.ledgerTab);
  }

  async function resetDemo() {
    resetBtn.disabled = true;
    try {
      var response = await fetch(state.adminBase + '/api/admin/demo/reset', { method: 'POST' });
      if (!response.ok) { throw new Error('HTTP ' + response.status); }
      resetRunView(false);
      updateThreadChip('未开始', null);
      if (!chatLog.firstChild) { chatLog.appendChild(el('p', 'empty', '演示数据已重置，选一个剧本重新开始。')); }
      toast('演示数据已重置');
      loadApprovals();
      loadLedger(state.ledgerTab);
    } catch (error) {
      toast('重置失败：无法连接 ' + state.adminBase, 'err');
    } finally {
      resetBtn.disabled = false;
    }
  }

  /* ---------- approvals ---------- */
  async function loadApprovals() {
    try {
      var response = await fetch('/api/approvals?status=PENDING');
      if (!response.ok) { throw new Error('HTTP ' + response.status); }
      var list = await response.json();
      renderApprovals(Array.isArray(list) ? list : []);
    } catch (error) {
      clear(approvalList);
      approvalCount.textContent = '0';
      approvalList.appendChild(el('p', 'empty', '无法读取审批列表：' + (error && error.message ? error.message : '网络错误')));
    }
  }

  function renderApprovals(list) {
    clear(approvalList);
    approvalCount.textContent = String(list.length);
    if (!list.length) {
      approvalList.appendChild(el('p', 'empty', '没有待审批的退款。'));
      return;
    }
    list.forEach(function (approval) {
      var card = el('article', 'approval-card');
      card.dataset.approvalId = approval.approvalId || '';
      card.dataset.threadId = approval.threadId || '';
      card.dataset.requestedCents = String(approval.requestedAmountCents || 0);

      var top = el('div', 'approval-top');
      top.appendChild(el('span', 'approval-id', approval.approvalId || '-'));
      top.appendChild(el('span', 'badge hold', approval.status || 'PENDING'));
      card.appendChild(top);

      var line = el('p', 'approval-line');
      line.appendChild(el('span', null, (approval.orderId || '-') + ' · 申请退款 '));
      line.appendChild(amountNode(approval.requestedAmountCents));
      card.appendChild(line);

      var ruleLine = (approval.ruleCode || '') + (approval.reason ? ' · ' + approval.reason : '');
      card.appendChild(el('p', 'approval-reason', ruleLine));
      card.appendChild(el('p', 'card-meta', 'thread ' + (approval.threadId || '-') + ' · ' + (approval.ticketId || '-')));

      var actions = el('div', 'approval-actions');
      var approveBtn = el('button', 'btn btn-small btn-primary', '批准');
      approveBtn.type = 'button';
      approveBtn.dataset.act = 'approve';
      actions.appendChild(approveBtn);

      var modifyField = el('label', 'modify-field');
      modifyField.appendChild(el('span', null, '改额'));
      var input = el('input', null, '');
      input.type = 'text';
      input.inputMode = 'decimal';
      input.placeholder = '150.00';
      input.setAttribute('aria-label', '改额金额（元）');
      modifyField.appendChild(input);
      modifyField.appendChild(el('span', null, '元'));
      actions.appendChild(modifyField);

      var modifyBtn = el('button', 'btn btn-small', '改额批准');
      modifyBtn.type = 'button';
      modifyBtn.dataset.act = 'modify';
      actions.appendChild(modifyBtn);

      var rejectBtn = el('button', 'btn btn-small btn-reject', '拒绝');
      rejectBtn.type = 'button';
      rejectBtn.dataset.act = 'reject';
      actions.appendChild(rejectBtn);

      card.appendChild(actions);
      approvalList.appendChild(card);
    });
  }

  async function onApprovalClick(event) {
    var button = event.target.closest('button[data-act]');
    if (!button) { return; }
    var card = button.closest('.approval-card');
    if (!card) { return; }
    var act = button.dataset.act;
    var approvalId = card.dataset.approvalId;
    var requestedCents = Number(card.dataset.requestedCents || 0);
    var input = card.querySelector('.modify-field input');
    var body = {
      supervisorId: 'UI-DESK',
      comment: act === 'reject' ? '主管在演示台拒绝' : (act === 'modify' ? '主管改额批准' : '主管批准')
    };
    if (act === 'approve') { body.decision = 'APPROVE'; }
    if (act === 'reject') { body.decision = 'REJECT'; }
    if (act === 'modify') {
      var cents = yuanToCents(input ? input.value : '');
      if (cents === null) { toast('改额请输入正的金额，最多两位小数', 'err'); if (input) { input.focus(); } return; }
      if (cents > requestedCents) { toast('改额不能超过申请金额 ' + fmtYuan(requestedCents), 'err'); if (input) { input.focus(); } return; }
      body.decision = 'MODIFY';
      body.approvedAmountCents = cents;
    }

    card.querySelectorAll('button').forEach(function (item) { item.disabled = true; });
    try {
      var response = await fetch('/api/approvals/' + encodeURIComponent(approvalId) + '/decision', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
        body: JSON.stringify(body)
      });
      if (response.status === 409) {
        var conflict = await response.json();
        var existingStatus = conflict && conflict.approval ? conflict.approval.status : 'UNKNOWN';
        toast('该审批已处理（' + existingStatus + '），未重复执行', 'err');
        await loadApprovals();
        await loadLedger(state.ledgerTab);
        return;
      }
      if (!response.ok) {
        var failure = {};
        try { failure = await response.json(); } catch (ignored) { /* not json */ }
        toast('审批失败：' + (failure.error || ('HTTP ' + response.status)), 'err');
        card.querySelectorAll('button').forEach(function (item) { item.disabled = false; });
        return;
      }
      var result = await response.json();
      var approvalStatus = result.approval && result.approval.status ? result.approval.status : 'OK';
      toast('已处理：' + statusLabel(approvalStatus) + '，会话 ' + statusLabel(result.threadStatus));
      await replayThread(result.threadId, true);
      await loadApprovals();
      await loadLedger(state.ledgerTab);
    } catch (error) {
      toast('审批请求失败：' + (error && error.message ? error.message : '网络错误'), 'err');
      card.querySelectorAll('button').forEach(function (item) { item.disabled = false; });
    }
  }

  async function replayThread(threadId, switchThread) {
    if (!threadId) { return; }
    if (switchThread && state.threadId && state.threadId !== threadId) {
      resetRunView(false);
      state.seen = new Set();
    }
    state.threadId = threadId;
    try {
      var response = await fetch('/api/threads/' + encodeURIComponent(threadId) + '/events');
      if (!response.ok) { return; }
      var text = await response.text();
      String(text).split(/\r?\n\r?\n/).forEach(function (block) {
        var event = parseSseBlock(block);
        if (event) { handleEvent(event); }
      });
      await refreshThreadChip();
    } catch (error) {
      toast('回放会话事件失败：' + (error && error.message ? error.message : '网络错误'), 'err');
    }
  }

  async function refreshThreadChip() {
    if (!state.threadId) { return; }
    try {
      var response = await fetch('/api/threads/' + encodeURIComponent(state.threadId));
      if (!response.ok) { return; }
      var thread = await response.json();
      updateThreadChip(statusLabel(thread.status), toneForStatus(thread.status));
    } catch (ignored) { /* keep current chip */ }
  }

  /* ---------- ledger ---------- */
  function selectLedgerTab(tab) {
    if (!LEDGER_TABS[tab]) { return; }
    state.ledgerTab = tab;
    document.querySelectorAll('.ledger-tabs button').forEach(function (button) {
      button.setAttribute('aria-selected', button.getAttribute('data-ledger') === tab ? 'true' : 'false');
    });
    loadLedger(tab);
  }

  async function loadLedger(tab) {
    var config = LEDGER_TABS[tab] || LEDGER_TABS.ledger;
    try {
      var response = await fetch(state.adminBase + '/api/admin/' + config.endpoint);
      if (!response.ok) { throw new Error('HTTP ' + response.status); }
      var rows = await response.json();
      renderLedger(config, Array.isArray(rows) ? rows : []);
    } catch (error) {
      clear(ledgerTable);
      ledgerTable.appendChild(el('p', 'empty', '无法读取账本：' + state.adminBase + ' 不可达（' + (error && error.message ? error.message : '网络错误') + '）'));
    }
  }

  function renderLedger(config, rows) {
    clear(ledgerTable);
    if (!rows.length) {
      ledgerTable.appendChild(el('p', 'empty', '还没有记录。完成一笔退款或审批后再刷新。'));
      return;
    }
    var table = el('table');
    var thead = el('thead');
    var headRow = el('tr');
    config.columns.forEach(function (column) { headRow.appendChild(el('th', null, column.label)); });
    thead.appendChild(headRow);
    table.appendChild(thead);

    var tbody = el('tbody');
    rows.forEach(function (row) {
      var tr = el('tr');
      config.columns.forEach(function (column) {
        var value = row[column.key];
        var td = el('td');
        if (value === null || value === undefined || value === '') {
          td.textContent = '—';
        } else if (column.type === 'money') {
          td.textContent = fmtYuan(value);
        } else if (column.type === 'status') {
          var tone = toneForStatus(value);
          td.appendChild(el('span', 'status ' + tone, value));
        } else if (column.type === 'time') {
          td.textContent = fmtTime(value);
        } else if (column.type === 'id') {
          td.textContent = truncate(value, 18);
          td.title = String(value);
        } else {
          td.textContent = String(value);
        }
        tr.appendChild(td);
      });
      tbody.appendChild(tr);
    });
    table.appendChild(tbody);
    ledgerTable.appendChild(table);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
