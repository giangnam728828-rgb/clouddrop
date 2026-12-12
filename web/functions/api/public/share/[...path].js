// Cloudflare Pages same-origin proxy for public share APIs.
// Keeps AI/readers on the pages.dev hostname; the Worker talks to B2 privately.
const DEFAULT_API_BASE = 'https://clouddrop-api.2127795416.workers.dev';

export async function onRequest({ request, env, params }) {
  if (request.method !== 'GET' && request.method !== 'HEAD' && request.method !== 'OPTIONS') {
    return new Response('Method Not Allowed', { status: 405, headers: { allow: 'GET, HEAD, OPTIONS' } });
  }

  const tail = Array.isArray(params?.path) ? params.path.join('/') : String(params?.path || '');
  // Only proxy public share endpoints; never expose an arbitrary Worker path.
  if (!/^[A-Za-z0-9_-]{20,128}\/(?:archives\/[A-Za-z0-9_-]{1,128}\/(?:manifest|entries\/[0-9]{1,6})|files\/[A-Za-z0-9_-]{1,128}\/download)$/.test(tail)) {
    return new Response('Not Found', { status: 404 });
  }

  const apiBase = String(env.CLOUDDROP_API_BASE || DEFAULT_API_BASE).replace(/\/+$/, '');
  const incoming = new URL(request.url);
  const target = new URL(apiBase + '/api/public/share/' + tail);
  target.search = incoming.search;

  try {
    const headers = new Headers();
    for (const name of ['accept', 'range', 'if-range', 'if-none-match']) {
      const value = request.headers.get(name);
      if (value) headers.set(name, value);
    }
    const upstream = await fetch(target.toString(), {
      method: request.method,
      headers,
      redirect: 'manual',
      cf: { cacheTtl: 0, cacheEverything: false },
    });
    const responseHeaders = new Headers(upstream.headers);
    responseHeaders.set('cache-control', 'no-store');
    responseHeaders.set('access-control-allow-origin', '*');
    responseHeaders.set('x-content-type-options', 'nosniff');
    return new Response(upstream.body, {
      status: upstream.status,
      statusText: upstream.statusText,
      headers: responseHeaders,
    });
  } catch (error) {
    return new Response(JSON.stringify({
      ok: false,
      error: { code: 'SHARE_PROXY_FAILED', message: String(error?.message || error) },
    }), {
      status: 502,
      headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
    });
  }
}
