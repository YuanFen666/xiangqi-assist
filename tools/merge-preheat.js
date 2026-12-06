// 把离线预热的结果合并成最终的 poscache.txt。
// 规则：按书里的顺序输出（流行度高的在前）；某个局面有预热结果就用预热结果
// （Pikafish 真搜出来的着法 + 真实深度），没有就退回书里那条（depth=99）。
// 用法：node merge-preheat.js <bookFile> <outFile> <preheatFile...>
const fs = require('fs');

const [bookFile, outFile, ...shards] = process.argv.slice(2);
if (!bookFile || !outFile || shards.length === 0) {
  console.log('用法：node merge-preheat.js <bookFile> <outFile> <preheatFile...>');
  process.exit(1);
}

// 书：key -> 整行（保持顺序）
const bookLines = fs.readFileSync(bookFile, 'utf8').split(/\r?\n/).filter(l => l.trim().length > 0);
const bookOrder = [];
const bookByKey = new Map();
for (const l of bookLines) {
  const key = l.split('|')[0];
  if (!bookByKey.has(key)) { bookOrder.push(key); bookByKey.set(key, l); }
}

// 预热：key -> 深度最深的那一行
const preByKey = new Map();
let preLines = 0, dupKey = 0, foreignKey = 0;
for (const f of shards) {
  if (!fs.existsSync(f)) { console.log('  跳过不存在的文件：' + f); continue; }
  for (const l of fs.readFileSync(f, 'utf8').split(/\r?\n/)) {
    if (l.trim().length === 0) continue;
    const t = l.split('|');
    if (t.length < 6) continue;
    preLines++;
    const key = t[0], d = parseInt(t[2], 10) || 0;
    if (!bookByKey.has(key)) { foreignKey++; continue; }
    const old = preByKey.get(key);
    if (old) {
      dupKey++;
      if ((parseInt(old.split('|')[2], 10) || 0) >= d) continue;
    }
    preByKey.set(key, l);
  }
}

const out = [];
let fromPre = 0, fromBook = 0;
for (const key of bookOrder) {
  const p = preByKey.get(key);
  if (p) { out.push(p); fromPre++; } else { out.push(bookByKey.get(key)); fromBook++; }
}

fs.writeFileSync(outFile, out.join('\n') + '\n', 'utf8');

// 深度分布
const dist = {};
for (const l of out) {
  const d = l.split('|')[2];
  dist[d] = (dist[d] || 0) + 1;
}

console.log(`书局面数        ${bookOrder.length}`);
console.log(`预热读入行数    ${preLines}（重复 key ${dupKey}，书里没有的 key ${foreignKey}）`);
console.log(`采用预热结果    ${fromPre}`);
console.log(`退回书里条目    ${fromBook}`);
console.log(`输出            ${outFile}  ${out.length} 行  ${fs.statSync(outFile).size} 字节`);
console.log('深度分布        ' + Object.keys(dist).sort((a, b) => b - a).map(d => `d${d}:${dist[d]}`).join('  '));
