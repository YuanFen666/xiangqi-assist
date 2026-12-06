// 并行预热调度：把开局库局面分给 N 个 pikafish 进程，各自产出 preheat-s<i>.txt。
// 全部用 Windows 绝对路径（MSYS 下 /e/... 会被 node 当成 E:\e\...）。
// 用法：node preheat-all.js <bookFile> <outPrefix> <depth> <threads> <shards>
'use strict';
const path = require('path');
const { spawn } = require('child_process');

const [book, prefix, depth, threads, shards] = process.argv.slice(2);
const N = parseInt(shards || '4', 10);
const here = __dirname;

const jobs = [];
for (let i = 0; i < N; i++) {
  const out = `${prefix}-s${i}.txt`;
  const log = `${prefix}-s${i}.log`;
  const args = [path.join(here, 'preheat.js'), book, out, depth, threads, String(i), String(N)];
  const fs = require('fs');
  const fd = fs.openSync(log, 'w');
  const p = spawn(process.execPath, args, { stdio: ['ignore', fd, fd] });
  jobs.push(new Promise(res => p.on('exit', c => { fs.closeSync(fd); res({ i, code: c, out, log }); })));
  console.log(`启动 shard ${i}/${N} -> ${out}`);
}

Promise.all(jobs).then(rs => {
  console.log('=== 全部结束 ===');
  for (const r of rs) {
    let n = 0;
    try { n = fs.readFileSync(r.out, 'utf8').split('\n').filter(x => x.trim()).length; } catch (e) {}
    console.log(`shard ${r.i}: 退出码 ${r.code}  产出 ${n} 条  日志 ${r.log}`);
  }
});
