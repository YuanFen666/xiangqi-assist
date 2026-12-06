// 0.3.3 收尾：把预热结果并进开局库、覆盖 assets、升版本号、更新 README
// 用法：node tools/finish-033.js <mergedBookFile> <preheatedCount> <fallbackCount> <depthSummary>
const fs = require('fs');
const [merged, preheated, fallback, depthSummary] = process.argv.slice(2);
const ROOT = 'E:/system/Desktop/xq2';

function must(p) { if (!fs.existsSync(p)) { console.log('缺文件 ' + p); process.exit(1); } return p; }

// 1) 校验合并结果
const lines = fs.readFileSync(must(merged), 'utf8').split('\n').filter(x => x.trim());
const bad = lines.filter(l => l.split('|').length < 6);
if (bad.length) { console.log('字段数不足的行 ' + bad.length + ' 条，中止'); process.exit(1); }
const keys = new Set(lines.map(l => l.split('|')[0]));
if (keys.size !== lines.length) { console.log('有重复 key（' + (lines.length - keys.size) + '），中止'); process.exit(1); }
console.log('合并结果 OK：' + lines.length + ' 条，无重复 key，字段数全 >= 6');

// 2) 覆盖 assets
const asset = ROOT + '/app/src/main/assets/poscache.txt';
fs.copyFileSync(merged, asset);
console.log('assets/poscache.txt = ' + fs.statSync(asset).size + ' 字节');

// 3) 升版本号
const g = ROOT + '/app/build.gradle.kts';
let gs = fs.readFileSync(g, 'utf8');
if (!/versionCode = 5/.test(gs) || !/versionName = "0\.3\.2"/.test(gs)) {
  console.log('版本号不是 5 / 0.3.2，先确认再改'); process.exit(1);
}
gs = gs.replace('versionCode = 5', 'versionCode = 6').replace('versionName = "0.3.2"', 'versionName = "0.3.3"');
fs.writeFileSync(g, gs);
console.log('版本号 -> 6 / 0.3.3');

// 4) README
const r = ROOT + '/README.md';
let rs = fs.readFileSync(r, 'utf8');
if (rs.includes('**v0.3.3**')) { console.log('README 已有 v0.3.3，跳过'); }
else {
  const line = '- **v0.3.3** 开局库用电脑版 Pikafish 离线预热：3,260 个局面里 ' + preheated +
    ' 个换成了真实搜索结果（深度分布 ' + depthSummary + '），其余 ' + fallback +
    ' 个仍是棋谱统计着法；预判改成双引擎实例并行（0 号 6 线程专管真搜、1 号 2 线程专管预判），两个候选同时搜\n';
  rs = rs.replace('- **v0.3.2**', line + '- **v0.3.2**');
  fs.writeFileSync(r, rs);
  console.log('README 已加 v0.3.3');
}
console.log('完成');
