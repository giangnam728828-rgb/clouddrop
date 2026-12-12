import { proxyPublicShare } from '../../../_lib/proxy.js';

export async function onRequest({ request, env, params }) {
  return proxyPublicShare(request, env, `${params.token}/files/${params.fileId}/download`);
}
