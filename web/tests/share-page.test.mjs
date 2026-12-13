import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

const source = fs.readFileSync(new URL('../src/assets/share.js', import.meta.url), 'utf8');
const pageSource = fs.readFileSync(new URL('../functions/s/[token].js', import.meta.url), 'utf8');
const contentProxySource = fs.readFileSync(new URL('../functions/api/public/share/[token]/files/[fileId]/content.js', import.meta.url), 'utf8');

test('share pages do not rebuild archives in the browser', () => {
  assert.doesNotMatch(source, /buildZip|FetchStreamReader|ZipWriter|showSaveFilePicker|正在本地流式打包|全部下载（ZIP）/);
});

test('ZIP archives are opened online through HTTP range reads', () => {
  assert.match(source, /new zip\.HttpRangeReader/);
  assert.match(source, /new zip\.ZipReader/);
  assert.match(source, /useRangeHeader: true/);
  assert.match(source, /preventHeadRequest: true/);
  assert.match(source, /function openArchive\(file\)/);
  assert.match(source, /function previewArchiveEntry\(entry\)/);
});

test('archive previews stay bounded and keep the original package downloadable', () => {
  assert.match(source, /MAX_TEXT_PREVIEW/);
  assert.match(source, /MAX_IMAGE_PREVIEW/);
  assert.match(source, /下载整个压缩包/);
});

test('single-file shares expose a direct link to the original file', () => {
  assert.match(source, /files\.length === 1/);
  assert.match(source, /primary\.href = downloadUrl\(files\[0\]\.id\)/);
});

test('multi-file shares open their file list and each file has a direct download anchor', () => {
  assert.match(source, /primary\.href = '#shared-files'/);
  assert.match(source, /const link = el\('a', 'btn', '下载原文件'\)/);
  assert.match(source, /link\.href = downloadUrl\(file\.id\)/);
  assert.doesNotMatch(source, /a\.download = file\.name/);
});


test('ZIP preview supports range failure fallback and uses bounded memory', () => {
  assert.match(source, /forceRangeRequests: true/);
  assert.match(source, /MAX_ARCHIVE_FALLBACK/);
  assert.match(source, /new zip\.BlobReader\(blob\)/);
  const packageJson = JSON.parse(fs.readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
  assert.equal(packageJson.dependencies['@zip.js/zip.js'], '2.8.35');
});

test('archive preview supports video and audio in addition to text, images and PDF', () => {
  assert.match(source, /VIDEO_MIME/);
  assert.match(source, /AUDIO_MIME/);
  assert.match(source, /archive-video/);
  assert.match(source, /archive-audio/);
});

test('archive directory includes search and larger preview limits', () => {
  assert.match(source, /archive-search/);
  assert.match(source, /MAX_TEXT_PREVIEW = 8/);
  assert.match(source, /MAX_IMAGE_PREVIEW = 64/);
  assert.match(source, /MAX_PDF_PREVIEW = 100/);
});


test('share pages reuse the server-rendered manifest instead of repeating the metadata fetch', () => {
  assert.match(source, /window\.CLOUDDROP_SHARE_DATA/);
  assert.match(source, /preloaded && preloaded\.ok/);
});


test('share JSON manifest exposes AI readers for text, archive and binary files', () => {
  assert.match(pageSource, /payload\.aiReader/);
  assert.match(pageSource, /contentUrl/);
  assert.match(pageSource, /archiveManifestUrl/);
  assert.match(pageSource, /inlineUrl/);
  assert.match(pageSource, /entry\.aiUrl/);
  assert.match(pageSource, /window\.CLOUDDROP_SHARE_DATA/);
  assert.match(contentProxySource, /proxyPublicShare/);
});
