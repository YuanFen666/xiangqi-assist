// 生成七图金标准：用 vendor/jjcheat/dist/engine.js（已打 H1/H2/H3 + redTh 0.20 补丁）
// 逐图记录 setCorners → learnBoard → classifyBoard → process(live) → gridPoints 的全部关键输出，
// 供 Kotlin 移植版逐项比对。输出 tools/tmp/emu/jj_golden.txt（扁平 key=value 格式，Kotlin 好解析）。
const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..');
const DIST = path.join(ROOT, 'vendor/jjcheat/dist/engine.js');
const EMU = path.join(ROOT, 'tools/tmp/emu');
const gt = JSON.parse(fs.readFileSync(path.join(EMU, 'gt7.json'), 'utf8'));

function loadFresh() {
  const SRC = DIST;
  const code = fs.readFileSync(SRC, 'utf8');
  const Module = require('module');
  const m = new Module(SRC, null);
  m.filename = SRC;
  m.paths = Module._nodeModulePaths(path.dirname(SRC));
  m._compile(code, SRC);
  return m.exports;
}

const r4 = v => (Math.round(v * 10000) / 10000).toString();
const r2 = v => (Math.round(v * 100) / 100).toString();
const arr = (a, f) => Array.from(a).map(f).join(',');

let out = '';
for (const name of Object.keys(gt)) {
  const { grid, truth } = gt[name];
  const [x0, dx, y0, dy] = grid;
  const W = 1145, H = 2560;
  const px = fs.readFileSync(path.join(EMU, name + '.rgba'));
  const corners = [[x0, y0], [x0 + 8 * dx, y0], [x0 + 8 * dx, y0 + 9 * dy], [x0, y0 + 9 * dy]];

  const E = loadFresh();
  E.setCorners(corners);
  const lb = E.learnBoard(px, W, H);
  const cl = E.classifyBoard(px, W, H);
  const proc = E.process(px, W, H, { live: true });
  const pts = E.gridPoints();
  const ptsFlat = [];
  for (let i = 0; i < pts.length; i++) { ptsFlat.push(pts[i][0]); ptsFlat.push(pts[i][1]); }
  const sample = E.debugSample(px, W, H);

  out += `IMAGE ${name}\n`;
  out += `SIZE ${W} ${H}\n`;
  out += `TRUTH ${truth.trim().split(/\s+/).join('')}\n`;
  out += `CORNERS ${[x0, y0, x0 + 8 * dx, y0, x0 + 8 * dx, y0 + 9 * dy, x0, y0 + 9 * dy].map(r4).join(' ')}\n`;
  out += `LEARN learned=${lb.learned ? 1 : 0} warmThreshold=${r4(lb.warmThreshold)} templateCount=${lb.templateCount} verifyDiff=${lb.verifyDiff} ok=${lb.ok ? 1 : 0} isOpening=${lb.isOpening ? 1 : 0} flipped=${lb.flipped ? 1 : 0} mySide=${lb.mySide} diffNormal=${lb.diffNormal} diffFlipped=${lb.diffFlipped} bottomRed=${lb.bottomRed} bottomBlack=${lb.bottomBlack} topRed=${lb.topRed} topBlack=${lb.topBlack}\n`;
  out += `CLASS codes=${arr(cl.codes, v => v)} fen=${cl.fen} redN=${cl.redN} blkN=${cl.blkN} valid=${cl.valid ? 1 : 0} usable=${cl.usable ? 1 : 0} occupied=${cl.occupied}\n`;
  out += `CONF ${arr(cl.conf, r4)}\n`;
  out += `PROC grid=${arr(proc.grid, v => v)} fen=${proc.fen.replace(/ /g, '_')} recognized=${proc.recognized} codesValid=${proc.codesValid} codesSettled=${proc.codesSettled} moveDetected=${proc.moveDetected ? 1 : 0} mySide=${proc.mySide} stable=${proc.stable} engineFen=${(proc.engineFen || '').replace(/ /g, '_')}\n`;
  out += `CONF90 ${proc.conf90 ? arr(proc.conf90, r4) : ''}\n`;
  out += `POINTS ${arr(ptsFlat, r2)}\n`;
  // 再连续跑两帧（同状态续跑，live 模式），验证有状态的落地逻辑
  for (let k = 2; k <= 3; k++) {
    const p2 = E.process(px, W, H, { live: true });
    out += `SEQ k=${k} recognized=${p2.recognized} moveDetected=${p2.moveDetected ? 1 : 0} move=${p2.move || ''} codesSettled=${p2.codesSettled} codesValid=${p2.codesValid} stable=${p2.stable} fen=${(p2.fen || '').replace(/ /g, '_')} engineFen=${(p2.engineFen || '').replace(/ /g, '_')}\n`;
  }
  // 照片模式（live=false）独立一套引擎：learnBoard 后连跑 3 帧，验证 3 帧稳定门槛/首帧落地/限流
  {
    const E2 = loadFresh();
    E2.setCorners(corners);
    E2.learnBoard(px, W, H);
    for (let k = 1; k <= 3; k++) {
      const p3 = E2.process(px, W, H, { live: false });
      out += `PHOTO k=${k} recognized=${p3.recognized} moveDetected=${p3.moveDetected ? 1 : 0} move=${p3.move || ''} codesSettled=${p3.codesSettled} codesValid=${p3.codesValid} stable=${p3.stable} fen=${(p3.fen || '').replace(/ /g, '_')} engineFen=${(p3.engineFen || '').replace(/ /g, '_')}\n`;
    }
  }
  out += `SAMPLE\n`;
  for (let i = 0; i < 90; i++) {
    const s = sample[i];
    out += `S ${s[0]} ${s[1]} ${s[2]} ${s[3]} ${s[4]} ${s[5]} ${s[6]}\n`;
  }
  out += `END\n`;
  console.log(name, 'learn ok=' + lb.ok, 'flipped=' + lb.flipped, 'proc.recognized=' + proc.recognized, 'moveDetected=' + proc.moveDetected, 'fen=' + proc.fen);
}
fs.writeFileSync(path.join(EMU, 'jj_golden.txt'), out);
console.log('written', path.join(EMU, 'jj_golden.txt'), out.length, 'chars');
