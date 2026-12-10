#!/usr/bin/env node
// 生成可放进 Worker Secret 的管理员密码哈希：
//   node scripts/hash-password.mjs "你的强密码"
// 或者从环境变量读（避免进 shell history）：
//   ADMIN_PASSWORD='xxx' node scripts/hash-password.mjs
import { hashPassword } from '../worker/src/auth.js';

const hashOnly = process.argv.includes('--hash-only');
const fromArgs = process.argv.slice(2).filter((arg) => arg !== '--hash-only').join(' ').trim();
const pw = fromArgs || process.env.ADMIN_PASSWORD || '';

if (!pw) {
  console.error('用法: node scripts/hash-password.mjs "<密码>"  或  ADMIN_PASSWORD=xxx node scripts/hash-password.mjs');
  process.exit(1);
}
if (pw.length < 10) {
  console.error('密码太短：至少 10 个字符（建议 16+ 或 4 个随机单词）。');
  process.exit(2);
}

const hash = await hashPassword(pw);
if (hashOnly) console.log(hash);
else {
  console.log('把下面这一行整体写入 Worker Secret ADMIN_PASSWORD_HASH：');
  console.log(hash);
}
