// 按思考档位统计：真搜深度、预判深度、来源分布
// 用法：node tools/depthstat.js <log.txt>
const fs = require('fs');
const f = process.argv[2];
const lines = fs.readFileSync(f, 'utf8').split('\n').map(l => l.replace(/\r/g, ''));

let cur = null;           // 当前思考档
const real = {};          // thinkMs -> [depth]
const pond = {};          // thinkMs -> [depth]
const src = {};           // thinkMs -> {预判: n, 缓存: n, 真搜: n}
const pondStart = {};     // thinkMs -> 次数

function push(o, k, v) { (o[k] = o[k] || []).push(v); }

for (const l of lines) {
  let m;
  if ((m = l.match(/思考档 thinkMs=(\d+)/))) { cur = m[1]; continue; }
  if (!cur) continue;
  if ((m = l.match(/引擎意见 评\S* d(\d+) 用时(\d+)ms/))) {
    if (+m[1] !== 99) push(real, cur, +m[1]);
    continue;
  }
  if ((m = l.match(/预判启动 .*用时上限(\d+)ms 深度上限(\d+)/))) {
    pondStart[cur] = (pondStart[cur] || 0) + 1;
    continue;
  }
  if ((m = l.match(/预判完成 #\d+ d(\d+) 用时(\d+)ms/))) { push(pond, cur, +m[1]); continue; }
  if ((m = l.match(/出招 [a-i][0-9][a-i][0-9] = .*（(预判命中|局面缓存|Pikafish) d(\d+)）/))) {
    const s = src[cur] = src[cur] || { '预判命中': 0, '局面缓存': 0, 'Pikafish': 0 };
    s[m[1]]++;
    continue;
  }
}

function stat(a) {
  if (!a || !a.length) return '无';
  const s = [...a].sort((x, y) => x - y);
  const sum = s.reduce((p, c) => p + c, 0);
  return `n=${s.length} 最小${s[0]} 中位${s[s.length >> 1]} 最大${s[s.length - 1]} 均值${(sum / s.length).toFixed(1)}`;
}

const keys = [...new Set([...Object.keys(real), ...Object.keys(pond), ...Object.keys(src)])]
  .sort((a, b) => +a - +b);
const out = [];
out.push('档位(ms)  真搜深度                        预判深度                        预判启动  出招来源');
for (const k of keys) {
  const s = src[k] || {};
  out.push(`${k.padEnd(9)} ${stat(real[k]).padEnd(31)} ${stat(pond[k]).padEnd(31)} ${String(pondStart[k] || 0).padEnd(9)} 预判${s['预判命中'] || 0} 缓存${s['局面缓存'] || 0} 真搜${s['Pikafish'] || 0}`);
}
console.log(out.join('\n'));
