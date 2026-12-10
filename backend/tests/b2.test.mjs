import { test } from 'node:test';
import assert from 'node:assert/strict';
import { b2Config, presignPartUrl, presignDownloadUrl } from '../worker/src/r2.js';

const env = {
  B2_ENDPOINT: 'https://s3.us-east-005.backblazeb2.com',
  B2_REGION: 'us-east-005',
  B2_BUCKET_NAME: 'clouddrop-files',
  B2_ACCESS_KEY_ID: 'test-key-id',
  B2_SECRET_ACCESS_KEY: 'test-secret-key',
  UPLOAD_URL_TTL_SECONDS: '900',
  DOWNLOAD_URL_TTL_SECONDS: '3600',
};

test('B2 config parses the regional S3 endpoint and path-style bucket', () => {
  const cfg = b2Config(env);
  assert.equal(cfg.host, 's3.us-east-005.backblazeb2.com');
  assert.equal(cfg.region, 'us-east-005');
  assert.equal(cfg.bucket, 'clouddrop-files');
});

test('B2 config rejects an endpoint whose host and SigV4 region disagree', () => {
  assert.throws(
    () => b2Config({ ...env, B2_REGION: 'us-west-004' }),
    /B2_ENDPOINT_REGION_MISMATCH/,
  );
});

test('B2 multipart part URL uses path-style addressing and the B2 region in SigV4 scope', async () => {
  const url = new URL(await presignPartUrl(env, 'objects/file_123.bin', 'upload-123', 2));
  assert.equal(url.hostname, 's3.us-east-005.backblazeb2.com');
  assert.equal(url.pathname, '/clouddrop-files/objects/file_123.bin');
  assert.equal(url.searchParams.get('partNumber'), '2');
  assert.equal(
    url.searchParams.get('X-Amz-Credential'),
    'test-key-id/' + url.searchParams.get('X-Amz-Date').slice(0, 8) + '/us-east-005/s3/aws4_request',
  );
  assert.equal(url.searchParams.get('X-Amz-Expires'), '900');
});

test('B2 download URL signs the same regional endpoint and bucket path', async () => {
  const url = new URL(await presignDownloadUrl(env, 'objects/file_123.bin', 'file.bin', false));
  assert.equal(url.hostname, 's3.us-east-005.backblazeb2.com');
  assert.equal(url.pathname, '/clouddrop-files/objects/file_123.bin');
  assert.equal(url.searchParams.get('X-Amz-Expires'), '3600');
  assert.match(url.searchParams.get('X-Amz-Credential'), /\\/us-east-005\\/s3\\/aws4_request$/);
  assert.match(url.searchParams.get('response-content-disposition'), /attachment/);
});
