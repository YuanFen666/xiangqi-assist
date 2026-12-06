#!/usr/bin/env node
// 电脑侧算棋服务：手机把盘面 POST 过来，这里用 Windows 版 Pikafish（8 线程 / 512MB 哈希）算，
// 再把 UCCI 着法回给手机。手机那点算力（约 20 万 nps）跟电脑（百万级 nps）差着一个数量级，
// 同样的 4 秒能多搜 5~8 层，这才是「时间不变、棋力变强」的唯一出路。
//
// 用法：
//   node tools/pcbridge.js [--port=18321] [--exe=<pikafish.exe>] [--threads=8] [--hash=512]
// 配套：adb reverse tcp:18321 tcp:18321   （插着 USB 时手机就能用 127.0.0.1:18321）
//
// 接口：
//   POST /bestmove  {"fen":"<完整FEN>","ms":4000,"depth":20}
//   回： {"ok":true,"move":"h7h4","score":35,"mate":null,"depth":20,"pv":"...","elapsedMs":3980}
//   GET  /health -> {"ok":true,"engine":"ready"}
const http = require('http');
const { spawn } = require('child_process');
const path = require('path');

const arg = (name, def) => {
  const hit = process.argv.find(a => a.startsWith('--' + name + '='));
  return hit ? hit.slice(name.length + 3) : def;
};

const PORT = parseInt(arg('port', '18321'), 10);
const EXE = arg('exe', path.join(__dirname, '..', '..', 'xq-tools', 'pikwin', 'Pikafish-Windows-x86-64-universal.exe'));
const THREADS = arg('threads', '8');
const HASH = arg('hash', '512');

let proc = null;
let booted = false;
let queue = Promise.resolve();

function log(...a) { console.log(new Date().toISOString().slice(11, 19), ...a); }

function startEngine() {
  proc = spawn(EXE, [], { cwd: path.dirname(EXE), stdio: ['pipe', 'pipe', 'pipe'] });
  let buf = '';
  const waiters = [];
  proc.stdout.on('data', d => {
    buf += d.toString();
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i).trim();
      buf = buf.slice(i + 1);
      const w = waiters[0];
      if (w && w.match(line)) { waiters.shift(); w.resolve(line); }
      for (const l of listeners) l(line);
    }
  });
  proc.stderr.on('data', d => process.stderr.write('[engine] ' + d));
  proc.on('exit', c => { log('引擎退出，code=', c); booted = false; proc = null; });
  let listeners = [];
  function readUntil(match, timeoutMs) {
    return new Promise((resolve, reject) => {
      const t = setTimeout(() => reject(new Error('timeout: ' + match)), timeoutMs);
      waiters.push({ match, resolve: v => { clearTimeout(t); resolve(v); } });
    });
  }
  function send(s) { proc.stdin.write(s + '\n'); }
  return { readUntil, send, onLine: f => listeners.push(f), clearLines: () => { listeners = []; } };
}

async function boot() {
  const e = startEngine();
  e.send('uci');
  await e.readUntil(l => l === 'uciok', 10000);
  e.send(`setoption name Threads value ${THREADS}`);
  e.send(`setoption name Hash value ${HASH}`);
  e.send('isready');
  await e.readUntil(l => l === 'readyok', 20000);
  booted = true;
  global.__eng = e;
  log(`引擎就绪 threads=${THREADS} hash=${HASH}MB`);
}

function bestmove(fen, ms, depth) {
  return new Promise((resolve, reject) => {
    const e = global.__eng;
    if (!e || !booted) return reject(new Error('engine not ready'));
    const t0 = Date.now();
    let score = null, mate = null, bestDepth = 0, pv = '';
    const onLine = l => {
      if (l.startsWith('info ') && l.includes(' score ')) {
        const m = l.match(/depth (\d+)/); if (m) bestDepth = +m[1];
        const cp = l.match(/score cp (-?\d+)/); if (cp) { score = +cp[1]; mate = null; }
        const mt = l.match(/score mate (-?\d+)/); if (mt) { mate = +mt[1]; score = null; }
        const p = l.match(/ pv (.+)$/); if (p) pv = p[1];
      }
    };
    e.onLine(onLine);
    e.send(`position fen ${fen}`);
    e.send(`go depth ${depth} movetime ${ms}`);
    e.readUntil(l => l.startsWith('bestmove'), ms + 15000)
      .then(line => {
        e.clearLines();
        const mv = line.split(/\s+/)[1];
        resolve({ move: mv, score, mate, depth: bestDepth, pv, elapsedMs: Date.now() - t0 });
      })
      .catch(err => { e.clearLines(); reject(err); });
  });
}

const server = http.createServer((req, res) => {
  const j = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
  if (req.method === 'GET' && req.url.startsWith('/health')) return j(200, { ok: booted, engine: booted ? 'ready' : 'booting' });
  if (req.method !== 'POST') return j(404, { ok: false, error: 'not found' });
  let body = '';
  req.on('data', d => { body += d; if (body.length > 65536) req.destroy(); });
  req.on('end', () => {
    let q;
    try { q = JSON.parse(body); } catch { return j(400, { ok: false, error: 'bad json' }); }
    if (!q.fen) return j(400, { ok: false, error: 'no fen' });
    const ms = Math.max(100, Math.min(60000, q.ms | 0 || 4000));
    const depth = Math.max(1, Math.min(40, q.depth | 0 || 24));
    queue = queue.then(() => bestmove(q.fen, ms, depth)).then(r => j(200, Object.assign({ ok: true }, r)))
      .catch(err => j(500, { ok: false, error: String(err && err.message || err) }));
  });
});

(async () => {
  await boot();
  server.listen(PORT, '0.0.0.0', () => log('监听 0.0.0.0:' + PORT + '（手机端 adb reverse tcp:' + PORT + ' 即可用 127.0.0.1）'));
})();
