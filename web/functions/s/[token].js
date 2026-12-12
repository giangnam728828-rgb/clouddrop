// Cloudflare Pages Function: /s/:token
// 服务端预渲染分享清单，让不执行 JavaScript 的 AI/阅读器也能读取文件信息。
const DEFAULT_API_BASE = 'https://clouddrop-api.2127795416.workers.dev';

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  })[ch]);
}

function apiUrl(env, token) {
  const base = String(env.CLOUDDROP_API_BASE || DEFAULT_API_BASE).replace(/\/+$/, '');
  return `${base}/api/public/share/${encodeURIComponent(token)}`;
}

function jsonResponse(response, body) {
  const headers = new Headers(response.headers);
  headers.set('content-type', 'application/json; charset=utf-8');
  headers.set('cache-control', 'no-store');
  headers.set('access-control-allow-origin', '*');
  return new Response(JSON.stringify(body), { status: response.status, headers });
}

export async function onRequestGet({ request, env, params }) {
  const token = typeof params?.token === 'string' ? params.token : '';
  if (!token || !/^[A-Za-z0-9_-]{20,128}$/.test(token)) {
    return new Response('Invalid share link', {
      status: 400,
      headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    });
  }

  let apiResponse;
  try {
    apiResponse = await fetch(apiUrl(env, token), {
      headers: { accept: 'application/json' },
      cf: { cacheTtl: 0, cacheEverything: false },
    });
  } catch {
    return new Response('Share service temporarily unavailable', {
      status: 502,
      headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    });
  }

  let payload;
  try {
    payload = await apiResponse.json();
  } catch {
    payload = null;
  }

  const url = new URL(request.url);
  const archiveManifests = {};
  const archiveErrors = {};
  // Do not parse large ZIP archives while rendering the ordinary share page.
  // ZIP manifests are fetched only when the caller explicitly requests format=json.
  if (url.searchParams.get('format') === 'json' && apiResponse.ok && payload?.ok && Array.isArray(payload.files)) {
    const zipFiles = payload.files.filter((file) => /\.zip$/i.test(file.name || '')).slice(0, 10);
    for (const file of payload.files.filter((item) => /\.zip$/i.test(item.name || '')).slice(10)) archiveErrors[file.id] = { code: 'ZIP_LIMIT', message: '单个分享最多自动解析前 10 个 ZIP' };
    await Promise.all(zipFiles.map(async (file) => {
      const manifestUrl = `${new URL(apiUrl(env, token)).origin}/api/public/share/${encodeURIComponent(token)}/archives/${encodeURIComponent(file.id)}/manifest`;
      try {
        const response = await fetch(manifestUrl, {
          headers: { accept: 'application/json' },
          cf: { cacheTtl: 0, cacheEverything: false },
        });
        const body = await response.json().catch(() => null);
        if (response.ok && body?.ok && Array.isArray(body.entries)) {
          archiveManifests[file.id] = body;
        } else {
          archiveErrors[file.id] = body?.error || { code: 'ZIP_MANIFEST_HTTP_ERROR', message: `ZIP 目录接口返回 HTTP ${response.status}` };
        }
      } catch (error) {
        archiveErrors[file.id] = { code: 'ZIP_MANIFEST_FETCH_FAILED', message: String(error?.message || error) };
      }
    }));
    payload.archives = archiveManifests;
    payload.archiveErrors = archiveErrors;
  }
  if (url.searchParams.get('format') === 'json') {
    // Keep machine-readable links on Pages so readers use the deployed same-origin proxy.
    for (const archive of Object.values(payload?.archives || {})) {
      for (const entry of archive?.entries || []) {
        for (const field of ['url', 'textUrl']) {
          if (!entry[field]) continue;
          const target = new URL(entry[field], url.origin);
          entry[field] = url.origin + target.pathname + target.search;
        }
      }
    }
    return jsonResponse(apiResponse, payload || { ok: false, error: { code: 'BAD_RESPONSE', message: '分享服务返回了无效数据' } });
  }

  const assetUrl = new URL('/s.html', request.url);
  const asset = await env.ASSETS.fetch(new Request(assetUrl, { method: 'GET' }));
  if (!asset.ok) return asset;

  let html = await asset.text();
  const scriptTag = '<script src="/assets/share.js?v=1.1.2" type="module"></script>';
  if (!html.includes(scriptTag)) {
    return new Response('Share page template is missing its client script', {
      status: 500,
      headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    });
  }

  let serverRendered = '';
  if (apiResponse.ok && payload?.ok && payload?.files?.length) {
    const files = payload.files;
    const links = files.map((file) => {
      const base = `${url.origin}/api/public/share/${encodeURIComponent(token)}/files/${encodeURIComponent(file.id)}/download`;
      const previewUrl = `${base}?inline=1`;
      const downloadUrl = base;
      const size = Number(file.sizeBytes || 0);
      const formattedSize = size >= 1073741824 ? `${(size / 1073741824).toFixed(1)} GB`
        : size >= 1048576 ? `${(size / 1048576).toFixed(1)} MB`
        : size >= 1024 ? `${(size / 1024).toFixed(1)} KB` : `${size} B`;
      const archive = archiveManifests[file.id];
      const archiveError = archiveErrors[file.id];
      const nested = archive ? `<details open><summary>ZIP 内部文件（${archive.entries.length} 项）</summary><ul>${archive.entries.slice(0, 10000).map((entry) => {
        const sizeLabel = Number(entry.sizeBytes || 0) >= 1048576 ? `${(Number(entry.sizeBytes) / 1048576).toFixed(1)} MB` : `${Math.round(Number(entry.sizeBytes || 0) / 1024)} KB`;
        return entry.directory
          ? `<li>📁 ${escapeHtml(entry.path)}</li>`
          : `<li>📄 <strong>${escapeHtml(entry.path)}</strong> <span>(${sizeLabel})</span> ${entry.url ? (() => { const entryUrl = new URL(entry.url); const sameOriginEntry = url.origin + entryUrl.pathname + entryUrl.search; const textUrl = entry.textUrl ? (() => { const parsedText = new URL(entry.textUrl); return url.origin + parsedText.pathname + parsedText.search; })() : sameOriginEntry + (entryUrl.search ? '&' : '?') + 'format=text'; return `<a href="${escapeHtml(sameOriginEntry)}">直接读取文件内容（原始文件）</a> <a href="${escapeHtml(textUrl)}">纯文本直读</a> <a href="${escapeHtml(sameOriginEntry + (entryUrl.search ? '&' : '?') + 'format=ai')}">AI JSON</a>`; })() : ''}</li>`;
      }).join('')}</ul></details>` : (/\.zip$/i.test(file.name || '') ? `<div class="archive-read-error"><strong>ZIP 内部目录读取失败</strong><p>${escapeHtml(archiveError?.code || 'ZIP_MANIFEST_UNAVAILABLE')}: ${escapeHtml(archiveError?.message || '后端没有返回目录数据')}</p><p>机器读取接口：<a href="${escapeHtml(new URL(request.url).origin + '/api/public/share/' + encodeURIComponent(token) + '/archives/' + encodeURIComponent(file.id) + '/manifest')}">直接查看 ZIP 目录 JSON</a></p></div>` : '');
      return `<li><strong>${escapeHtml(file.name)}</strong> <span>(${formattedSize})</span> <a href="${escapeHtml(previewUrl)}">在线读取/预览</a> <a href="${escapeHtml(downloadUrl)}">下载原文件</a>${nested}</li>`;
    }).join('');
    const manifestUrl = new URL(request.url);
    manifestUrl.searchParams.set('format', 'json');
    serverRendered = `<section class="card" id="ai-readable-share"><h2>文件清单</h2><p>${escapeHtml(payload.share?.title || 'CloudDrop 分享')} · ${files.length} 个文件</p><p><a href="${escapeHtml(manifestUrl.toString())}">机器可读清单（JSON，供 AI / 阅读工具读取）</a></p><ul>${links}</ul></section>`;
  } else if (!apiResponse.ok || !payload?.ok) {
    serverRendered = `<section class="card"><h2>暂时无法读取分享清单</h2><p>${escapeHtml(payload?.error?.message || `HTTP ${apiResponse.status}`)}</p></section>`;
  }

  const injection = `<script>window.CLOUDDROP_SHARE_TOKEN=${JSON.stringify(token)};</script>`;
  html = html.replace(scriptTag, injection + scriptTag);
  html = html.replace('<div id="app" aria-live="polite">', `<div id="app" aria-live="polite">${serverRendered}`);
  html = html.replace('name="robots" content="noindex, nofollow"', 'name="robots" content="noindex, follow"');

  const headers = new Headers(asset.headers);
  headers.delete('content-length');
  headers.delete('content-encoding');
  headers.delete('etag');
  headers.set('content-type', 'text/html; charset=utf-8');
  headers.set('cache-control', 'no-store');
  headers.set('x-content-type-options', 'nosniff');
  return new Response(html, { status: 200, headers });
}

// ZIP entry links are rewritten to the same-origin Pages proxy in server-rendered HTML.
