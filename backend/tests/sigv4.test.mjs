// 用 AWS 官方文档给出的 S3 预签名示例向量校验自研 SigV4 实现
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { presign, canonicalQuery, rfc3986, amzDate } from '../worker/src/sigv4.js';

const vector = {
  accessKeyId: 'AKIAIOSFODNN7EXAMPLE',
  secretAccessKey: 'wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY',
  host: 'examplebucket.s3.amazonaws.com',
  path: '/test.txt',
  region: 'us-east-1',
  date: new Date(Date.UTC(2013, 4, 24, 0, 0, 0)),
  expiresIn: 86400,
  expectedSignature: 'aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404',
};

test('SigV4: AWS 官方预签名示例签名一致', async () => {
  const url = await presign(vector);
  const u = new URL(url);
  assert.equal(u.searchParams.get('X-Amz-Signature'), vector.expectedSignature);
});

test('SigV4: 预签名 URL 结构完整', async () => {
  const url = await presign(vector);
  const u = new URL(url);
  assert.equal(u.protocol, 'https:');
  assert.equal(u.host, 'examplebucket.s3.amazonaws.com');
  assert.equal(u.pathname, '/test.txt');
  assert.equal(u.searchParams.get('X-Amz-Algorithm'), 'AWS4-HMAC-SHA256');
  assert.equal(u.searchParams.get('X-Amz-Expires'), '86400');
  assert.equal(u.searchParams.get('X-Amz-SignedHeaders'), 'host');
  assert.equal(
    u.searchParams.get('X-Amz-Credential'),
    'AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request',
  );
});

test('SigV4: 带分片查询参数时 uploadId/partNumber 参与签名', async () => {
  const a = await presign({ ...vector, method: 'PUT', query: { partNumber: '1', uploadId: 'abc' } });
  const b = await presign({ ...vector, method: 'PUT', query: { partNumber: '2', uploadId: 'abc' } });
  assert.notEqual(new URL(a).searchParams.get('X-Amz-Signature'), new URL(b).searchParams.get('X-Amz-Signature'));
  assert.match(a, /partNumber=1/);
});

test('canonicalQuery: 排序与 RFC3986 编码', () => {
  assert.equal(canonicalQuery({ b: '2', a: '1' }), 'a=1&b=2');
  assert.equal(rfc3986('a b'), 'a%20b');
  assert.equal(rfc3986("a/b!*'()"), 'a%2Fb%21%2A%27%28%29');
  assert.equal(amzDate(new Date(Date.UTC(2020, 0, 2, 3, 4, 5))), '20200102T030405Z');
});

test('SigV4: 时间变化会改变签名（不缓存、不复用）', async () => {
  const a = await presign(vector);
  const b = await presign({ ...vector, date: new Date(Date.UTC(2013, 4, 24, 0, 0, 30)) });
  assert.notEqual(new URL(a).searchParams.get('X-Amz-Signature'), new URL(b).searchParams.get('X-Amz-Signature'));
});
