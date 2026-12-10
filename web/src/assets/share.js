// CloudDrop 分享页逻辑：元数据加载 / 单文件下载 / 浏览器端流式 ZIP64 打包
// 依赖：/vendor/zip.min.js（zip.js 2.7.x，UMD，挂到 window.zip）

const app = document.getElementById('app');

const state = {
  token: '',
  data: null,
  aborter: null,
  zipping: false,
};

// ---------------- 基础工具 ----------------

function apiBase() {
  const fromQuery = new URLSearchParams(location.search).get('api');
  if (fromQuery) return normalizeBase(fromQuery);
  const configured = String(window.CLOUDDROP_API_BASE || '').trim();
  if (configured && !configured.includes('YOUR-SUBDOMAIN')) return normalizeBase(configured);
  return ''; // 同源
}

function normalizeBase(v) {
  return String(v).replace(/\/+$/, '');
}

function formatBytes(n) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let v = Number(n) || 0;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return (v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)) + ' ' + units[i];
}

function formatRemaining(ms) {
  if (ms === null || ms === undefined) return '永久有效';
  if (ms <= 0) return '已过期';
  const day = Math.floor(ms / 86400000);
  const hour = Math.floor((ms % 86400000) / 3600000);
  const min = Math.floor((ms % 3600000) / 60000);
  if (day >= 1) return `剩 ${day} 天${hour > 0 ? ` ${hour} 小时` : ''}`;
  if (hour >= 1) return `剩 ${hour} 小时${min > 0 ? ` ${min} 分` : ''}`;
  return `剩 ${Math.max(1, min)} 分钟`;
}

function formatDate(ms) {
  if (!ms) return '—';
  const d = new Date(ms);
  const p = (x) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = text;
  return node;
}

function downloadUrl(fileId) {
  return `${apiBase()}/api/public/share/${encodeURIComponent(state.token)}/files/${encodeURIComponent(fileId)}/download`;
}

async function fetchJsonWithRetry(url, attempts = 3) {
  let lastErr;
  for (let i = 0; i < attempts; i++) {
    try {
      const res = await fetch(url, { headers: { accept: 'application/json' }, cache: 'no-store' });
      let body = null;
      try {
        body = await res.json();
      } catch {
        body = null;
      }
      return { res, body };
    } catch (e) {
      lastErr = e;
      if (i < attempts - 1) await new Promise((r) => setTimeout(r, 400 * Math.pow(2, i)));
    }
  }
  throw lastErr || new Error('NETWORK_ERROR');
}

// ---------------- 渲染 ----------------

function renderLoading() {
  app.replaceChildren();
  const card = el('section', 'card');
  for (let i = 0; i < 3; i++) card.appendChild(el('div', 'skeleton'));
  app.appendChild(card);
}

function renderError({ icon, title, detail, retry }) {
  app.replaceChildren();
  const card = el('section', 'card center');
  card.appendChild(el('div', 'big', icon || '⚠️'));
  card.appendChild(el('h1', null, title));
  if (detail) card.appendChild(el('p', 'meta', detail));
  if (retry) {
    const actions = el('div', 'actions');
    actions.style.justifyContent = 'center';
    const btn = el('button', 'btn primary', '重试');
    btn.onclick = () => load();
    actions.appendChild(btn);
    card.appendChild(actions);
  }
  app.appendChild(card);
}

function renderShare() {
  const { share, files } = state.data;
  app.replaceChildren();

  // 头部卡片
  const head = el('section', 'card');
  head.appendChild(el('h1', null, share.title || '共享文件'));
  const meta = el('div', 'meta');
  meta.appendChild(el('span', 'badge', `${share.fileCount} 个文件`));
  meta.appendChild(el('span', 'badge', formatBytes(share.totalBytes)));
  meta.appendChild(el('span', 'badge ' + (share.permanent ? 'ok' : ''), formatRemaining(share.remainingMs)));
  meta.appendChild(el('span', 'badge', `创建于 ${formatDate(share.createdAt)}`));
  head.appendChild(meta);

  const actions = el('div', 'actions');
  const zipBtn = el('button', 'btn primary', '⬇  全部下载（ZIP）');
  zipBtn.onclick = () => buildZip(zipBtn);
  const copyBtn = el('button', 'btn', '🔗 复制分享链接');
  copyBtn.onclick = () => copyLink(copyBtn);
  actions.appendChild(zipBtn);
  actions.appendChild(copyBtn);
  head.appendChild(actions);

  const progressWrap = el('div', 'progress');
  const progressBar = el('i');
  progressWrap.appendChild(progressBar);
  progressWrap.style.display = 'none';
  head.appendChild(progressWrap);

  const notice = el('div', 'notice');
  notice.style.display = 'none';
  head.appendChild(notice);

  app.appendChild(head);

  // 文件列表
  const listCard = el('section', 'card');
  listCard.appendChild(el('h2', null, '文件'));
  const list = el('div', 'list');
  files.forEach((f) => list.appendChild(renderFile(f)));
  listCard.appendChild(list);
  app.appendChild(listCard);

  state.ui = { zipBtn, copyBtn, progressWrap, progressBar, notice };
}

function renderFile(file) {
  const row = el('div', 'file');
  row.appendChild(el('div', 'file-icon', (file.ext || 'file').slice(0, 4)));

  const body = el('div', 'file-body');
  body.appendChild(el('div', 'file-name', file.name));
  const sub = el('div', 'file-sub', `${formatBytes(file.sizeBytes)} · ${formatRemaining(file.remainingMs)}`);
  sub.title = file.name;
  body.appendChild(sub);
  row.appendChild(body);

  const btn = el('button', 'btn', '下载');
  btn.onclick = () => {
    btn.disabled = true;
    btn.textContent = '开始…';
    // 交给浏览器原生下载管理器（支持断点续传与大文件）
    const a = document.createElement('a');
    a.href = downloadUrl(file.id);
    a.rel = 'noopener';
    a.download = file.name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => {
      btn.disabled = false;
      btn.textContent = '下载';
    }, 1500);
  };
  row.appendChild(btn);
  return row;
}

function showNotice(text, kind) {
  const n = state.ui && state.ui.notice;
  if (!n) return;
  n.textContent = text;
  n.className = 'notice' + (kind ? ' ' + kind : '');
  n.style.display = 'block';
}

async function copyLink(btn) {
  const url = location.href;
  try {
    await navigator.clipboard.writeText(url);
    const old = btn.textContent;
    btn.textContent = '✅ 已复制';
    setTimeout(() => (btn.textContent = old), 1600);
  } catch {
    const tmp = document.createElement('textarea');
    tmp.value = url;
    document.body.appendChild(tmp);
    tmp.select();
    try {
      document.execCommand('copy');
      showNotice('链接已复制到剪贴板', 'ok');
    } catch {
      showNotice('复制失败，请手动复制地址栏链接', 'error');
    }
    tmp.remove();
  }
}

// ---------------- 加载 ----------------

async function load() {
  renderLoading();
  // Pages 的 /s/* 静态重写会把请求交给 s.html。
  // 优先读取 _redirects 传入的 query token；同时兼容历史上只保留 /s/:token 的地址。
  const injectedToken = String(window.CLOUDDROP_SHARE_TOKEN || '').trim();
  const queryToken = new URLSearchParams(location.search).get('token');
  const pathMatch = location.pathname.match(/\/s\/([^/]+)\/?$/);
  let token = injectedToken || queryToken || (pathMatch ? pathMatch[1] : '');
  try { token = decodeURIComponent(token); } catch { /* 保留原值，后续由 API 返回明确错误 */ }
  state.token = token;
  if (!token) {
    renderError({ icon: '🔗', title: '缺少分享密钥', detail: '请使用完整的分享链接打开。' });
    return;
  }

  let payload;
  try {
    payload = await fetchJsonWithRetry(`${apiBase()}/api/public/share/${encodeURIComponent(token)}`);
  } catch {
    renderError({
      icon: '📡',
      title: '网络请求失败',
      detail: '请检查网络后重试；也可能服务器地址未配置正确。',
      retry: true,
    });
    return;
  }

  const { res, body } = payload;
  if (res.ok && body && body.ok) {
    state.data = body;
    renderShare();
    return;
  }

  const code = body && body.error ? body.error.code : 'UNKNOWN';
  const message = body && body.error ? body.error.message : `HTTP ${res.status}`;

  if (code === 'SHARE_EXPIRED') {
    renderError({ icon: '⌛', title: '链接已过期', detail: '该分享的保存期限已到，文件已被清理。可以联系分享者重新上传。' });
  } else if (code === 'SHARE_REVOKED') {
    renderError({ icon: '🚫', title: '链接已被撤销', detail: '分享者已撤销这个链接，任何人都无法再访问。' });
  } else if (code === 'SHARE_EMPTY') {
    renderError({ icon: '📭', title: '文件已全部过期', detail: '这个分享里已经没有可下载的文件了。' });
  } else if (res.status === 404 && code === 'SHARE_NOT_FOUND') {
    renderError({ icon: '❓', title: '链接不存在', detail: '服务器没有找到这条分享密钥对应的记录。请从 CloudDrop 文件页重新生成链接。' });
  } else if (res.status === 404) {
    renderError({ icon: '⚠️', title: '分享服务地址异常', detail: `接口返回 HTTP 404（${code}）：${message}` });
  } else {
    renderError({ icon: '⚠️', title: '无法打开分享', detail: message });
  }
}

// ---------------- ZIP64 流式打包 ----------------

let zipModulePromise = null;

function loadZipJs() {
  if (window.zip) return Promise.resolve(window.zip);
  if (zipModulePromise) return zipModulePromise;
  zipModulePromise = new Promise((resolve, reject) => {
    const s = document.createElement('script');
    s.src = '/vendor/zip.min.js';
    s.async = true;
    s.onload = () => (window.zip ? resolve(window.zip) : reject(new Error('ZIPJS_NO_GLOBAL')));
    s.onerror = () => reject(new Error('ZIPJS_LOAD_FAILED'));
    document.head.appendChild(s);
  });
  return zipModulePromise;
}

/** 顺序流式 Reader：每个文件只发一次 HTTP 请求，内存恒定 */
class FetchStreamReader extends (window.zip ? window.zip.Reader : Object) {
  constructor(url, size) {
    super();
    this.url = url;
    this.size = size;
    this.pos = 0;
    this.buffer = new Uint8Array(0);
    this.streamReader = null;
    this.received = 0;
  }

  async init() {
    const res = await fetch(this.url, { cache: 'no-store' });
    if (!res.ok) throw new Error('HTTP_' + res.status);
    if (!res.body) throw new Error('STREAM_UNSUPPORTED');
    this.streamReader = res.body.getReader();
    this.initialized = true;
    return this;
  }

  async readUint8Array(offset, length) {
    if (offset !== this.pos) throw new Error('NON_SEQUENTIAL_READ');
    const out = new Uint8Array(length);
    let filled = 0;
    while (filled < length) {
      if (this.buffer.length === 0) {
        const { done, value } = await this.streamReader.read();
        if (done) break;
        this.buffer = value;
      }
      const take = Math.min(length - filled, this.buffer.length);
      out.set(this.buffer.subarray(0, take), filled);
      this.buffer = this.buffer.subarray(take);
      filled += take;
      this.received += take;
    }
    this.pos += filled;
    return filled === length ? out : out.subarray(0, filled);
  }
}

function uniqueEntryName(name, used) {
  const safe = String(name || 'file').replace(/[\\/\u0000-\u001f]/g, '_') || 'file';
  if (!used.has(safe)) {
    used.add(safe);
    return safe;
  }
  const dot = safe.lastIndexOf('.');
  const base = dot > 0 ? safe.slice(0, dot) : safe;
  const ext = dot > 0 ? safe.slice(dot) : '';
  let i = 2;
  let candidate = `${base} (${i})${ext}`;
  while (used.has(candidate)) {
    i++;
    candidate = `${base} (${i})${ext}`;
  }
  used.add(candidate);
  return candidate;
}

function zipDisplayName() {
  const title = (state.data && state.data.share && state.data.share.title) || 'clouddrop';
  const safe = String(title).replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').slice(0, 80);
  const date = new Date().toISOString().slice(0, 10);
  return `${safe || 'clouddrop'}-${date}.zip`;
}

const IN_MEMORY_LIMIT = 100 * 1024 * 1024; // 没有流式保存能力时，最多 100MB 走内存

async function buildZip(btn) {
  if (state.zipping) return;
  const files = state.data.files;
  const total = state.data.share.totalBytes;
  const ui = state.ui;

  state.zipping = true;
  btn.disabled = true;
  const originalLabel = btn.textContent;
  btn.textContent = '打包中…';
  ui.progressWrap.style.display = 'block';
  ui.progressBar.style.width = '0%';
  showNotice('正在本地流式打包，不会上传到服务器。', 'ok');

  let zipMod;
  try {
    zipMod = await loadZipJs();
  } catch {
    btn.textContent = originalLabel;
    btn.disabled = false;
    state.zipping = false;
    ui.progressWrap.style.display = 'none';
    showNotice('打包组件加载失败，请改用逐个下载。', 'error');
    return;
  }

  const canStreamSave = typeof window.showSaveFilePicker === 'function';
  let writable = null;
  let useMemory = false;

  if (canStreamSave) {
    try {
      const handle = await window.showSaveFilePicker({
        suggestedName: zipDisplayName(),
        types: [{ description: 'ZIP 压缩包', accept: { 'application/zip': ['.zip'] } }],
      });
      writable = await handle.createWritable();
    } catch (e) {
      // 用户取消
      btn.textContent = originalLabel;
      btn.disabled = false;
      state.zipping = false;
      ui.progressWrap.style.display = 'none';
      return;
    }
  } else if (total <= IN_MEMORY_LIMIT) {
    useMemory = true;
  } else {
    btn.textContent = originalLabel;
    btn.disabled = false;
    state.zipping = false;
    ui.progressWrap.style.display = 'none';
    showNotice(
      `当前浏览器不支持大文件流式保存（总大小 ${formatBytes(total)}）。请改用每个文件右侧的“下载”按钮，或换用 Chrome / Edge 桌面版。`,
      'error',
    );
    return;
  }

  const aborter = new AbortController();
  state.aborter = aborter;

  try {
    const target = useMemory ? new zipMod.BlobWriter('application/zip') : writable;
    const zipWriter = new zipMod.ZipWriter(target, { zip64: true });
    const used = new Set();
    let done = 0;

    for (const f of files) {
      const entry = uniqueEntryName(f.name, used);
      const reader = new FetchStreamReader(downloadUrl(f.id), f.sizeBytes);
      await zipWriter.add(entry, reader, {
        zip64: true,
        signal: aborter.signal,
        onprogress: (loaded) => {
          const pct = total > 0 ? Math.min(99, Math.round(((done + Math.min(loaded, f.sizeBytes)) / total) * 100)) : 0;
          ui.progressBar.style.width = pct + '%';
          btn.textContent = `打包中… ${pct}%`;
        },
      });
      done += f.sizeBytes;
      ui.progressBar.style.width = Math.min(99, Math.round((done / total) * 100)) + '%';
    }

    const result = await zipWriter.close();
    ui.progressBar.style.width = '100%';

    if (useMemory && result instanceof Blob) {
      const url = URL.createObjectURL(result);
      const a = document.createElement('a');
      a.href = url;
      a.download = zipDisplayName();
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 60000);
    }
    showNotice(`打包完成：${files.length} 个文件，${formatBytes(total)}。`, 'ok');
    btn.textContent = '✅ 已打包';
  } catch (e) {
    if (String(e && e.name) === 'AbortError' || aborter.signal.aborted) {
      showNotice('已取消打包。', 'error');
    } else {
      showNotice(`打包失败：${String((e && e.message) || e)}。可改用逐个下载。`, 'error');
    }
    btn.textContent = originalLabel;
    ui.progressWrap.style.display = 'none';
  } finally {
    state.zipping = false;
    state.aborter = null;
    setTimeout(() => {
      btn.disabled = false;
      if (btn.textContent === '打包中…') btn.textContent = originalLabel;
    }, 2500);
  }
}

load();
