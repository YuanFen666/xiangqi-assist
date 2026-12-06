// 棋谱局面离线预热：用电脑版 Pikafish 把开局库里的局面搜到指定深度，
// 产出 PosCache 格式（key|ucci|depth|cp|mate|pv），推到手机后命中即落子、零等待。
//
// 用法：node preheat.js <bookFile> <outFile> <depth> <threads> <shard> <shardCount> [limit]
//   shard/shardCount 用来把局面分给多个 pikafish 进程并行跑。
//   可断点续跑：已经在 outFile 里的局面会跳过。
'use strict';
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const [bookFile, outFile, depthArg, threadsArg, shardArg, shardCountArg, limitArg] = process.argv.slice(2);
if (!bookFile || !outFile) { console.error('参数不够'); process.exit(1); }
const DEPTH = parseInt(depthArg || '24', 10);
const THREADS = parseInt(threadsArg || '2', 10);
const SHARD = parseInt(shardArg || '0', 10);
const SHARDS = parseInt(shardCountArg || '1', 10);
const LIMIT = limitArg ? parseInt(limitArg, 10) : 0;

const DIR = 'E:/system/Desktop/xq-tools/pikafish';
const EXE = path.join(DIR, 'Pikafish-Windows-x86-64-universal.exe');

// 读局面：书里每行 key|ucci|... ，key = 盘面 + 轮到谁
const all = [];
for (const line of fs.readFileSync(bookFile, 'utf8').split(/\r?\n/)) {
  const t = line.split('|');
  if (t.length < 6) continue;
  all.push(t[0].trim());
}
const mine = all.filter((_, i) => i % SHARDS === SHARD);

// 断点续跑
const done = new Set();
if (fs.existsSync(outFile)) {
  for (const line of fs.readFileSync(outFile, 'utf8').split(/\r?\n/)) {
    const i = line.indexOf('|');
    if (i > 0) done.add(line.slice(0, i));
  }
}
let todo = mine.filter(k => !done.has(k));
if (LIMIT > 0) todo = todo.slice(0, LIMIT);
console.log(`[shard ${SHARD}/${SHARDS}] 总 ${all.length}，本片 ${mine.length}，已完成 ${done.size}，待跑 ${todo.length}`);

const out = fs.createWriteStream(outFile, { flags: 'a' });
const p = spawn(EXE, [], { cwd: DIR, stdio: ['pipe', 'pipe', 'ignore'] });
let buf = '';
let onLine = null;
p.stdout.on('data', d => {
  buf += d.toString('latin1');
  let i;
  while ((i = buf.indexOf('\n')) >= 0) {
    const l = buf.slice(0, i).replace(/\r$/, '');
    buf = buf.slice(i + 1);
    if (onLine) onLine(l);
  }
});
const send = s => p.stdin.write(s + '\n');

function waitFor(token, ms) {
  return new Promise(res => {
    let timer = null;
    onLine = l => {
      if (l.startsWith(token)) { if (timer) clearTimeout(timer); onLine = null; res(true); }
    };
    timer = setTimeout(() => { onLine = null; res(false); }, ms);
  });
}

function search(fen, depth) {
  return new Promise(res => {
    let last = null;
    let timer = null;
    const finish = () => { if (timer) clearTimeout(timer); onLine = null; };
    onLine = l => {
      if (l.startsWith('info ') && l.includes(' pv ')) last = l;
      else if (l.startsWith('bestmove')) {
        const bm = l.split(' ')[1];
        finish();
        res({ bestmove: bm, info: last });
      }
    };
    timer = setTimeout(() => { send('stop'); }, 120000);
    send('position fen ' + fen + ' - - 0 1');
    send('go depth ' + depth);
  });
}

function parseInfo(info, bestmove) {
  let d = 0, cp = null, mate = null;
  const md = / depth (\d+)/.exec(info || '');
  if (md) d = parseInt(md[1], 10);
  const mc = / score cp (-?\d+)/.exec(info || '');
  if (mc) cp = parseInt(mc[1], 10);
  const mm = / score mate (-?\d+)/.exec(info || '');
  if (mm) mate = parseInt(mm[1], 10);
  let pv = [];
  const mp = / pv (.+)$/.exec(info || '');
  if (mp) pv = mp[1].trim().split(/\s+/).filter(x => x.length >= 4).slice(0, 8);
  return { depth: d, cp, mate, pv };
}

(async () => {
  send('uci');
  if (!await waitFor('uciok', 20000)) { console.error('等不到 uciok'); process.exit(1); }
  send('setoption name Threads value ' + THREADS);
  send('setoption name Hash value 256');
  send('setoption name MultiPV value 1');
  send('isready');
  if (!await waitFor('readyok', 30000)) { console.error('等不到 readyok'); process.exit(1); }
  send('ucinewgame');
  send('isready');
  await waitFor('readyok', 30000);

  const t0 = Date.now();
  let n = 0;
  for (const key of todo) {
    const r = await search(key, DEPTH);
    const pi = parseInfo(r.info, r.bestmove);
    const ucci = (r.bestmove || '').trim();
    if (!ucci || ucci === 'none' || ucci === '0000') continue;
    out.write(`${key}|${ucci}|${pi.depth}|${pi.cp === null ? '-' : pi.cp}|${pi.mate === null ? '-' : pi.mate}|${pi.pv.join(' ')}\n`);
    n++;
    if (n % 25 === 0) {
      const el = (Date.now() - t0) / 1000;
      const per = el / n;
      console.log(`[shard ${SHARD}] ${n}/${todo.length}  已用 ${el.toFixed(0)}s  每个 ${per.toFixed(2)}s  预计剩余 ${(per * (todo.length - n) / 60).toFixed(1)} 分钟`);
    }
  }
  out.end();
  send('quit');
  const el = (Date.now() - t0) / 1000;
  console.log(`[shard ${SHARD}] 完成 ${n} 个，用时 ${el.toFixed(0)}s，平均 ${(n ? el / n : 0).toFixed(2)}s/个`);
  setTimeout(() => process.exit(0), 500);
})();
