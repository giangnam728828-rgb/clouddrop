// CloudDrop 分享页：加载分享信息、展示文件清单，并直接下载原始文件。

const app = document.getElementById('app');

const state = {
  token: '',
  data: null,
  ui: null,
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

  const head = el('section', 'card');
  head.appendChild(el('h1', null, share.title || '共享文件'));

  const meta = el('div', 'meta');
  meta.appendChild(el('span', 'badge', `${share.fileCount} 个文件`));
  meta.appendChild(el('span', 'badge', formatBytes(share.totalBytes)));
  meta.appendChild(el('span', 'badge ' + (share.permanent ? 'ok' : ''), formatRemaining(share.remainingMs)));
  meta.appendChild(el('span', 'badge', `创建于 ${formatDate(share.createdAt)}`));
  head.appendChild(meta);

  const actions = el('div', 'actions');
  const primary = el(
    'a',
    'btn primary',
    files.length === 1 ? '⬇ 直接下载原文件' : `查看 ${files.length} 个文件`,
  );
  if (files.length === 1) {
    // A single shared package is already the original file. Do not download it,
    // fetch it again and wrap it in a second ZIP inside the browser.
    primary.href = downloadUrl(files[0].id);
  } else {
    // Multi-file shares open as a browsable file list; each item downloads directly.
    primary.href = '#shared-files';
  }
  primary.rel = 'noopener';

  const copyBtn = el('button', 'btn', '🔗 复制分享链接');
  copyBtn.type = 'button';
  copyBtn.onclick = () => copyLink(copyBtn);
  actions.appendChild(primary);
  actions.appendChild(copyBtn);
  head.appendChild(actions);

  const notice = el('div', 'notice');
  notice.style.display = 'none';
  head.appendChild(notice);
  app.appendChild(head);

  const listCard = el('section', 'card');
  listCard.id = 'shared-files';
  listCard.appendChild(el('h2', null, '文件'));
  const list = el('div', 'list');
  files.forEach((file) => list.appendChild(renderFile(file)));
  listCard.appendChild(list);
  app.appendChild(listCard);

  state.ui = { copyBtn, notice };
}

function renderFile(file) {
  const row = el('div', 'file');
  row.appendChild(el('div', 'file-icon', (file.ext || 'file').slice(0, 4)));

  const body = el('div', 'file-body');
  const fileName = el('a', 'file-name', file.name);
  fileName.href = downloadUrl(file.id);
  fileName.rel = 'noopener';
  body.appendChild(fileName);
  const sub = el('div', 'file-sub', `${formatBytes(file.sizeBytes)} · ${formatRemaining(file.remainingMs)}`);
  sub.title = file.name;
  body.appendChild(sub);
  row.appendChild(body);

  // Use a real navigation link. The API responds with a redirect to the original
  // object and Content-Disposition: attachment; this works better on mobile than
  // scripting a temporary cross-origin <a download> click.
  const link = el('a', 'btn', '下载原文件');
  link.href = downloadUrl(file.id);
  link.rel = 'noopener';
  link.setAttribute('aria-label', `下载 ${file.name}`);
  row.appendChild(link);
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

// 分享页只展示文件清单，并通过原始下载链接直连对象存储。

load();
