// CloudDrop 分享页：加载分享信息、展示文件清单，并直接下载原始文件。

const app = document.getElementById('app');

const state = {
  token: '',
  data: null,
  ui: null,
  zipReader: null,
  archiveFile: null,
  archiveEntries: [],
  archiveObjectUrls: [],
  archiveReadMode: '',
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

function downloadUrl(fileId, inline = false) {
  const base = `${apiBase()}/api/public/share/${encodeURIComponent(state.token)}/files/${encodeURIComponent(fileId)}/download`;
  return inline ? `${base}?inline=1` : base;
}

function isArchiveFile(file) {
  return /\.(zip|apk|jar|docx|xlsx|pptx|odt|ods|odp|epub)$/i.test(String(file.name || ''));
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
  const singleArchive = files.length === 1 && isArchiveFile(files[0]);
  const primary = el(
    'a',
    'btn primary',
    singleArchive ? '📂 打开压缩包' : files.length === 1 ? '⬇ 直接下载原文件' : `查看 ${files.length} 个文件`,
  );
  if (singleArchive) {
    primary.href = '#shared-files';
    primary.onclick = (event) => {
      event.preventDefault();
      openArchive(files[0]);
    };
  } else if (files.length === 1) {
    primary.href = downloadUrl(files[0].id);
  } else {
    primary.href = '#shared-files';
  }
  primary.rel = 'noopener';

  const copyBtn = el('button', 'btn', '🔗 复制分享链接');
  copyBtn.type = 'button';
  copyBtn.onclick = () => copyLink(copyBtn);
  const manifest = el('a', 'btn', 'AI 读取清单');
  manifest.href = `${location.pathname}?format=json`;
  manifest.rel = 'noopener';
  manifest.title = '提供无需运行 JavaScript 即可读取的 JSON 文件清单';
  actions.appendChild(primary);
  actions.appendChild(copyBtn);
  actions.appendChild(manifest);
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
  const archive = isArchiveFile(file);
  const fileName = archive ? el('button', 'file-name file-open', file.name) : el('a', 'file-name', file.name);
  if (archive) {
    fileName.type = 'button';
    fileName.onclick = () => openArchive(file);
  } else {
    fileName.href = downloadUrl(file.id);
    fileName.rel = 'noopener';
  }
  body.appendChild(fileName);
  const sub = el('div', 'file-sub', `${formatBytes(file.sizeBytes)} · ${formatRemaining(file.remainingMs)}`);
  sub.title = file.name;
  body.appendChild(sub);
  row.appendChild(body);

  if (archive) {
    const open = el('button', 'btn primary', '打开查看');
    open.type = 'button';
    open.onclick = () => openArchive(file);
    row.appendChild(open);

    const download = el('a', 'btn', '下载原包');
    download.href = downloadUrl(file.id);
    download.rel = 'noopener';
    row.appendChild(download);
  } else {
    const link = el('a', 'btn', '下载原文件');
    link.href = downloadUrl(file.id);
    link.rel = 'noopener';
    link.setAttribute('aria-label', `下载 ${file.name}`);
    row.appendChild(link);
  }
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

  // Pages already fetched this payload to server-render the page. Reuse it
  // instead of making the browser issue the same metadata request a second time.
  const preloaded = window.CLOUDDROP_SHARE_DATA;
  if (preloaded && preloaded.ok && preloaded.share && Array.isArray(preloaded.files)) {
    state.data = preloaded;
    renderShare();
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

// ---------------- 在线浏览压缩包 ----------------

let zipModulePromise = null;
const TEXT_EXTENSIONS = new Set([
  'txt', 'md', 'json', 'xml', 'csv', 'tsv', 'log', 'ini', 'conf',
  'yaml', 'yml', 'js', 'mjs', 'cjs', 'ts', 'css', 'html', 'htm',
  'kt', 'kts', 'java', 'py', 'sh', 'bash', 'toml', 'properties',
  'gradle', 'sql', 'svg',
]);
const IMAGE_MIME = {
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg',
  gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp',
  svg: 'image/svg+xml', avif: 'image/avif',
};
const VIDEO_MIME = {
  mp4: 'video/mp4', webm: 'video/webm', ogv: 'video/ogg', mov: 'video/quicktime',
};
const AUDIO_MIME = {
  mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac',
  ogg: 'audio/ogg', opus: 'audio/ogg', wav: 'audio/wav', flac: 'audio/flac',
};
const MAX_TEXT_PREVIEW = 8 * 1024 * 1024;
const MAX_IMAGE_PREVIEW = 64 * 1024 * 1024;
const MAX_PDF_PREVIEW = 100 * 1024 * 1024;
const MAX_VIDEO_PREVIEW = 96 * 1024 * 1024;
const MAX_AUDIO_PREVIEW = 64 * 1024 * 1024;
const MAX_ENTRY_DOWNLOAD = 256 * 1024 * 1024;
const MAX_ARCHIVE_FALLBACK = 80 * 1024 * 1024;

function loadZipJs() {
  if (window.zip) return Promise.resolve(window.zip);
  if (zipModulePromise) return zipModulePromise;
  zipModulePromise = new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.src = '/vendor/zip.min.js?v=1.1.1';
    script.async = true;
    script.onload = () => (window.zip ? resolve(window.zip) : reject(new Error('ZIPJS_NO_GLOBAL')));
    script.onerror = () => reject(new Error('ZIPJS_LOAD_FAILED'));
    document.head.appendChild(script);
  });
  return zipModulePromise;
}

function entryExtension(entry) {
  const name = String(entry.filename || '').split('/').pop();
  const dot = name.lastIndexOf('.');
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : '';
}

function entryPreviewKind(entry) {
  const ext = entryExtension(entry);
  const size = Number(entry.uncompressedSize || 0);
  if (TEXT_EXTENSIONS.has(ext) && size <= MAX_TEXT_PREVIEW) return 'text';
  if (IMAGE_MIME[ext] && size <= MAX_IMAGE_PREVIEW) return 'image';
  if (ext === 'pdf' && size <= MAX_PDF_PREVIEW) return 'pdf';
  if (VIDEO_MIME[ext] && size <= MAX_VIDEO_PREVIEW) return 'video';
  if (AUDIO_MIME[ext] && size <= MAX_AUDIO_PREVIEW) return 'audio';
  return '';
}

function cleanupArchiveUrls() {
  for (const url of state.archiveObjectUrls) URL.revokeObjectURL(url);
  state.archiveObjectUrls = [];
}

async function closeArchiveReader() {
  cleanupArchiveUrls();
  if (state.zipReader) {
    try { await state.zipReader.close(); } catch { /* ignore close errors */ }
  }
  state.zipReader = null;
  state.archiveFile = null;
  state.archiveEntries = [];
  state.archiveReadMode = '';
}

function renderArchiveLoading(file) {
  app.replaceChildren();
  const card = el('section', 'card');
  const back = el('button', 'btn', '← 返回分享文件');
  back.type = 'button';
  back.onclick = async () => {
    await closeArchiveReader();
    renderShare();
  };
  card.appendChild(back);
  card.appendChild(el('h1', null, file.name));
  card.appendChild(el('p', 'meta', '正在读取压缩包目录…只读取目录索引，不会下载整个压缩包。'));
  card.appendChild(el('div', 'skeleton'));
  app.appendChild(card);
}

function renderArchive(file, entries) {
  app.replaceChildren();
  const files = entries.filter((entry) => !entry.directory);
  const totalBytes = files.reduce((sum, entry) => sum + Number(entry.uncompressedSize || 0), 0);

  const head = el('section', 'card archive-head');
  const actions = el('div', 'actions');
  const back = el('button', 'btn', '← 返回分享文件');
  back.type = 'button';
  back.onclick = async () => { await closeArchiveReader(); renderShare(); };
  actions.appendChild(back);
  const download = el('a', 'btn', '下载整个压缩包');
  download.href = downloadUrl(file.id);
  download.rel = 'noopener';
  actions.appendChild(download);
  head.appendChild(actions);
  head.appendChild(el('h1', null, file.name));
  const meta = el('div', 'meta');
  meta.appendChild(el('span', 'badge', `${files.length} 个文件`));
  meta.appendChild(el('span', 'badge', `${entries.filter((entry) => entry.directory).length} 个文件夹`));
  meta.appendChild(el('span', 'badge', `解压后 ${formatBytes(totalBytes)}`));
  head.appendChild(meta);
  head.appendChild(el('p', 'meta archive-hint', '在线浏览目录；文本、图片、PDF、音视频可直接预览，也可以单独提取文件。'));
  app.appendChild(head);

  const listCard = el('section', 'card archive-list-card');
  const listTitle = el('h2', null, '压缩包内容');
  listCard.appendChild(listTitle);
  const search = el('input', 'archive-search');
  search.type = 'search';
  search.placeholder = '搜索文件名或文件夹…';
  search.setAttribute('aria-label', '搜索压缩包内容');
  listCard.appendChild(search);
  const list = el('div', 'list archive-list');
  const rows = [];
  entries.slice(0, 10000).forEach((entry) => {
    const row = el('div', 'file archive-entry');
    const directory = Boolean(entry.directory);
    const ext = entryExtension(entry);
    row.dataset.search = String(entry.filename || '').toLocaleLowerCase();
    row.appendChild(el('div', 'file-icon', directory ? 'DIR' : (ext || 'file').slice(0, 4)));
    const body = el('div', 'file-body');
    body.appendChild(el('div', 'file-name archive-path', entry.filename || (directory ? '文件夹' : '未命名文件')));
    body.appendChild(el('div', 'file-sub', directory ? '文件夹' : `${formatBytes(entry.uncompressedSize || 0)} · 压缩后 ${formatBytes(entry.compressedSize || 0)}`));
    row.appendChild(body);
    if (!directory) {
      const kind = entryPreviewKind(entry);
      const action = el('button', 'btn' + (kind ? ' primary' : ''), kind ? '预览' : '提取');
      action.type = 'button';
      action.disabled = Number(entry.uncompressedSize || 0) > MAX_ENTRY_DOWNLOAD && !kind;
      action.onclick = () => kind ? previewArchiveEntry(entry) : extractArchiveEntry(entry);
      row.appendChild(action);
    }
    rows.push(row);
    list.appendChild(row);
  });
  search.addEventListener('input', () => {
    const query = search.value.trim().toLocaleLowerCase();
    for (const row of rows) row.hidden = query && !row.dataset.search.includes(query);
  });
  if (!entries.length) list.appendChild(el('p', 'meta', '这个压缩包里没有文件。'));
  if (entries.length > 10000) {
    listCard.appendChild(el('p', 'notice', `文件较多，当前显示前 10000 项，共 ${entries.length} 项。`));
  }
  listCard.appendChild(list);
  app.appendChild(listCard);
}

async function openArchive(file) {
  await closeArchiveReader();
  state.archiveFile = file;
  renderArchiveLoading(file);
  let rangeError = null;
  try {
    const zip = await loadZipJs();
    if (!zip.HttpRangeReader || !zip.ZipReader || !zip.BlobReader) {
      throw new Error('ZIP 预览组件加载不完整，请刷新页面后重试。');
    }

    // Prefer true HTTP byte-range reads. Limit each request for mobile networks.
    try {
      const rangeReader = new zip.HttpRangeReader(downloadUrl(file.id, true), {
        useRangeHeader: true,
        forceRangeRequests: true,
        preventHeadRequest: true,
        maximumRangeSize: 8 * 1024 * 1024,
      });
      const reader = new zip.ZipReader(rangeReader, { useWebWorkers: false });
      const entries = await reader.getEntries();
      state.zipReader = reader;
      state.archiveFile = file;
      state.archiveEntries = entries;
      state.archiveReadMode = 'range';
      renderArchive(file, entries);
      return;
    } catch (error) {
      rangeError = error;
    }

    // Compatibility fallback for small/medium archives when a storage edge or
    // browser blocks Range requests. Never fetch an unbounded package into RAM.
    const size = Number(file.sizeBytes || 0);
    if (size > MAX_ARCHIVE_FALLBACK) {
      throw new Error(`分段读取失败：${String(rangeError && rangeError.message || rangeError)}。这个压缩包有 ${formatBytes(size)}，超过安全回退上限 ${formatBytes(MAX_ARCHIVE_FALLBACK)}；请确认分享链接的存储端支持 Range 请求。`);
    }
    const response = await fetch(downloadUrl(file.id, true), { cache: 'no-store' });
    if (!response.ok) throw new Error(`读取原始压缩包失败（HTTP ${response.status}）。`);
    const blob = await response.blob();
    if (blob.size > MAX_ARCHIVE_FALLBACK) {
      throw new Error(`压缩包超过安全回退上限 ${formatBytes(MAX_ARCHIVE_FALLBACK)}。`);
    }
    const reader = new zip.ZipReader(new zip.BlobReader(blob), { useWebWorkers: false });
    const entries = await reader.getEntries();
    state.zipReader = reader;
    state.archiveFile = file;
    state.archiveEntries = entries;
    state.archiveReadMode = 'fallback';
    renderArchive(file, entries);
  } catch (error) {
    await closeArchiveReader();
    app.replaceChildren();
    const card = el('section', 'card center');
    card.appendChild(el('div', 'big', '📦'));
    card.appendChild(el('h1', null, '这个压缩包暂时无法在线打开'));
    card.appendChild(el('p', 'meta', String(error && error.message || error)));
    card.appendChild(el('p', 'meta', '已尝试分段读取；小于安全回退上限的压缩包还会尝试兼容读取。加密 ZIP、损坏的 ZIP 或不支持的压缩算法仍可能无法预览。'));
    const actions = el('div', 'actions');
    const back = el('button', 'btn', '返回分享文件');
    back.type = 'button';
    back.onclick = () => renderShare();
    const download = el('a', 'btn primary', '下载原压缩包');
    download.href = downloadUrl(file.id);
    download.rel = 'noopener';
    actions.append(back, download);
    card.appendChild(actions);
    app.appendChild(card);
  }
}

async function previewArchiveEntry(entry) {
  const kind = entryPreviewKind(entry);
  if (!kind) return;
  const zip = await loadZipJs();
  renderArchiveEntryLoading(entry);
  try {
    const ext = entryExtension(entry);
    const mime = kind === 'image' ? IMAGE_MIME[ext]
      : kind === 'pdf' ? 'application/pdf'
      : kind === 'video' ? VIDEO_MIME[ext]
      : kind === 'audio' ? AUDIO_MIME[ext] : 'application/octet-stream';
    if (kind === 'text') {
      const value = await entry.getData(new zip.TextWriter());
      const card = renderArchiveEntryHeader(entry);
      const pre = el('pre', 'archive-text');
      pre.textContent = value;
      card.appendChild(pre);
      app.replaceChildren(card);
      return;
    }

    const blob = await entry.getData(new zip.BlobWriter(mime));
    const url = URL.createObjectURL(blob);
    state.archiveObjectUrls.push(url);
    const card = renderArchiveEntryHeader(entry);
    if (kind === 'image') {
      const image = el('img', 'archive-image');
      image.src = url;
      image.alt = entry.filename;
      card.appendChild(image);
    } else if (kind === 'pdf') {
      const frame = el('iframe', 'archive-pdf');
      frame.src = url;
      frame.title = entry.filename;
      frame.loading = 'lazy';
      card.appendChild(frame);
    } else if (kind === 'video') {
      const media = el('video', 'archive-video');
      media.src = url;
      media.controls = true;
      media.playsInline = true;
      media.preload = 'metadata';
      card.appendChild(media);
    } else if (kind === 'audio') {
      const media = el('audio', 'archive-audio');
      media.src = url;
      media.controls = true;
      media.preload = 'metadata';
      card.appendChild(media);
    }
    app.replaceChildren(card);
  } catch (error) {
    app.replaceChildren(renderArchiveEntryHeader(entry));
    app.appendChild(el('p', 'notice error', `预览失败：${String(error && error.message || error)}。文件可能已加密、损坏或使用了不支持的编码。`));
  }
}

function renderArchiveEntryHeader(entry) {
  const card = el('section', 'card');
  const actions = el('div', 'actions');
  const back = el('button', 'btn', '← 返回压缩包');
  back.type = 'button';
  back.onclick = () => {
    cleanupArchiveUrls();
    renderArchive(state.archiveFile, state.archiveEntries);
  };
  actions.appendChild(back);
  const download = el('button', 'btn primary', '提取下载此文件');
  download.type = 'button';
  download.disabled = Number(entry.uncompressedSize || 0) > MAX_ENTRY_DOWNLOAD;
  download.onclick = () => extractArchiveEntry(entry);
  actions.appendChild(download);
  card.appendChild(actions);
  card.appendChild(el('h1', null, entry.filename));
  card.appendChild(el('p', 'meta', formatBytes(entry.uncompressedSize || 0)));
  return card;
}

function renderArchiveEntryLoading(entry) {
  app.replaceChildren();
  const card = renderArchiveEntryHeader(entry);
  card.appendChild(el('p', 'meta', '正在读取选中项…'));
  card.appendChild(el('div', 'skeleton'));
  app.appendChild(card);
}

async function extractArchiveEntry(entry) {
  const size = Number(entry.uncompressedSize || 0);
  if (size > MAX_ENTRY_DOWNLOAD) {
    showArchiveError('这个文件较大，为避免手机内存不足，请下载整个压缩包后在本机解压。');
    return;
  }
  try {
    const zip = await loadZipJs();
    const blob = await entry.getData(new zip.BlobWriter('application/octet-stream'));
    const url = URL.createObjectURL(blob);
    state.archiveObjectUrls.push(url);
    const link = el('a');
    link.href = url;
    link.download = String(entry.filename || 'file').split('/').pop() || 'file';
    document.body.appendChild(link);
    link.click();
    link.remove();
  } catch (error) {
    showArchiveError(`提取失败：${String(error && error.message || error)}`);
  }
}

function showArchiveError(message) {
  const notice = el('div', 'notice error', message);
  const current = app.querySelector('.card');
  if (current) current.appendChild(notice);
  else app.prepend(notice);
}

// 分享页只展示文件清单，并通过原始下载链接直连对象存储。

load();
