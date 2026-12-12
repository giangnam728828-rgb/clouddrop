// Cloudflare Pages Function: /s/:token
// 不依赖静态重写后的 window.location.pathname；直接从路由参数取得分享密钥。
export async function onRequestGet({ request, env, params }) {
  const token = typeof params?.token === 'string' ? params.token : '';
  if (!token || !/^[A-Za-z0-9_-]{20,128}$/.test(token)) {
    return new Response('Invalid share link', {
      status: 400,
      headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    });
  }

  const assetUrl = new URL('/s.html', request.url);
  const asset = await env.ASSETS.fetch(new Request(assetUrl, { method: 'GET' }));
  if (!asset.ok) return asset;

  let html = await asset.text();
  const scriptTag = '<script src="/assets/share.js?v=1.1.0" type="module"></script>';
  if (!html.includes(scriptTag)) {
    return new Response('Share page template is missing its client script', {
      status: 500,
      headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    });
  }

  // token 仅接受 URL-safe 字符；JSON.stringify 防止把路由参数拼成可执行代码。
  const injection = `<script>window.CLOUDDROP_SHARE_TOKEN=${JSON.stringify(token)};</script>`;
  html = html.replace(scriptTag, injection + scriptTag);

  const headers = new Headers(asset.headers);
  // HTML 已注入 token，长度、ETag 和压缩状态都已改变，不能沿用原静态资源头。
  headers.delete('content-length');
  headers.delete('content-encoding');
  headers.delete('etag');
  headers.set('content-type', 'text/html; charset=utf-8');
  headers.set('cache-control', 'no-store');
  headers.set('x-content-type-options', 'nosniff');
  return new Response(html, { status: 200, headers });
}
