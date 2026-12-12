import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

const source = fs.readFileSync(new URL('../src/assets/share.js', import.meta.url), 'utf8');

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
