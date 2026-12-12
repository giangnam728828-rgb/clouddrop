import { proxyPublicShare } from '../../../../_lib/proxy.js';

export async function onRequest({ request, env, params }) {
  return proxyPublicShare(request, env, `${params.token}/archives/${params.fileId}/entries/${params.entryId}`);
}
