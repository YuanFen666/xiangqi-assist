#!/usr/bin/env node
/**
 * xq2 交付回归入口：编译 tools/verify 下的 Java 校验器，并串行跑引擎/规则/评分/识别网格校验。
 * 需要先有 engine/build/classes/kotlin/main（由 :engine:compileKotlin 生成）。
 *
 * 用法：node tools/verify/run-regression.mjs [--replay <png> [--templates <bin>] [--corners <file|8floats|auto>] [--require-recognized] [--expect-fen <FEN>]]
 * 环境变量：JAVA_HOME 指定 JDK；GRADLE_USER_HOME 或 KOTLIN_STDLIB 指定 Kotlin 运行库。
 */
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..', '..');
const exe = process.platform === 'win32' ? '.exe' : '';
const out = path.join(here, 'out');
fs.mkdirSync(out, { recursive: true });

function firstFile(list) {
  for (const p of list) if (p && fs.existsSync(p) && fs.statSync(p).isFile()) return p;
  return null;
}
function walkForJar(d, acc = []) {
  if (!fs.existsSync(d)) return acc;
  for (const e of fs.readdirSync(d, { withFileTypes: true })) {
    const p = path.join(d, e.name);
    if (e.isDirectory()) walkForJar(p, acc);
    else if (/^kotlin-stdlib-\d[\w.-]*\.jar$/.test(e.name)) acc.push(p);
  }
  return acc;
}

const javaHome = process.env.JAVA_HOME;
const java = firstFile([
  process.env.XQ_JAVA,
  javaHome && path.join(javaHome, 'bin', 'java' + exe),
  'C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot/bin/java.exe',
  'E:/system/Desktop/xq-tools/jdk/bin/java.exe',
]);
const javac = firstFile([
  javaHome && path.join(javaHome, 'bin', 'javac' + exe),
  java?.replace(/java(\.exe)?$/, (m) => m.replace('java', 'javac')),
  'C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot/bin/javac.exe',
  'E:/system/Desktop/xq-tools/jdk/bin/javac.exe',
]);
if (!java || !javac) {
  console.error('找不到 java/javac：请设置 JAVA_HOME 后再运行。');
  process.exit(2);
}

const classes = path.join(root, 'engine', 'build', 'classes', 'kotlin', 'main');
if (!fs.existsSync(path.join(classes, 'xq', 'MoveSafetyCheckKt.class'))) {
  console.error('缺少引擎编译产物 engine/build/classes/kotlin/main。请先运行 :engine:compileKotlin。');
  process.exit(2);
}

let stdlib = process.env.KOTLIN_STDLIB || null;
if (!stdlib) {
  const gh = process.env.GRADLE_USER_HOME || 'E:/system/Desktop/xq-tools/gradle-home';
  const jars = walkForJar(path.join(gh, 'caches', 'modules-2', 'files-2.1', 'org.jetbrains.kotlin', 'kotlin-stdlib'));
  stdlib = jars.sort().pop() || null;
}
if (!stdlib || !fs.existsSync(stdlib)) {
  console.error('找不到 kotlin-stdlib：请设置 KOTLIN_STDLIB 或 GRADLE_USER_HOME。');
  process.exit(2);
}

const sep = process.platform === 'win32' ? ';' : ':';
const cp = [classes, out, stdlib].join(sep);
const log = [];
function run(title, cmd, args, echo = true) {
  const t0 = Date.now();
  const r = spawnSync(cmd, args, { cwd: root, encoding: 'utf8', env: process.env, timeout: 180000 });
  const text = ((r.stdout || '') + (r.stderr || '')).trim();
  if (echo && text) console.log(text);
  const ok = r.status === 0;
  log.push(`\n===== ${title} =====\n${text}\n[exit=${r.status}, ${Date.now() - t0}ms]`);
  return ok;
}

console.log('== 编译离线回放器/评分校验器 ==');
const javacArgs = ['-encoding', 'UTF-8', '-cp', cp, '-d', out,
  path.join(here, 'OfficialScoreCheck.java'), path.join(here, 'FrameReplay.java')];
if (!run('compile verify tools', javac, javacArgs)) process.exit(1);

const checks = [
  ['每手安全审查', 'xq.MoveSafetyCheckKt'],
  ['开局库', 'xq.OpeningBookCheck'],
  ['重复/长将长捉规则', 'xq.RepetitionCheck'],
  ['连续将军复审规则（真搜/预判/缓存统一适用）', 'xq.CheckCadenceCheck'],
  ['质量收敛搜索状态机（不靠固定深度/时长的早停边界）', 'xq.SmartSearchCheck'],
  ['杀棋步数语义与显示（UCI mate N=2N-1 ply、浅层不报步数）', 'xq.MateStepsCheck'],
  ['质量收敛搜索 UCI 跨层协议（假引擎走停/超时/杀棋）', 'xq.UciSmartCheck',
    [path.join(root, 'tools', 'checks', 'UciFakeEngine.exe')]],
  ['官方评分口径', 'OfficialScoreCheck'],
  ['识别网格金标准', 'xq.vision.jj.JjAutoGridCheckKt'],
  ['出招复查语义快路（占用/字形防误放行）', 'xq.vision.jj.JjRecheckCheckKt'],
  ['吃子动效门控（强光遮挡不得进入盘面差分）', 'xq.vision.jj.JjAnimationGateCheckKt'],
];
let pass = 0;
for (const [title, main, args = []] of checks) {
  console.log(`\n== ${title} (${main}) ==`);
  if (run(title, java, ['-Dfile.encoding=UTF-8', '-cp', cp, main, ...args])) pass++;
}

// 可选：对单帧做离线复算，参数原样交给 FrameReplay。
const i = process.argv.indexOf('--replay');
if (i >= 0) {
  const png = process.argv[i + 1];
  if (!png) { console.error('--replay 后要接 PNG 路径'); process.exit(2); }
  console.log('\n== 离线逐像素回放 ==');
  const ok = run('FrameReplay', java, ['-Dfile.encoding=UTF-8', '-cp', cp, 'FrameReplay', path.resolve(png), ...process.argv.slice(i + 2)]);
  if (ok) pass++;
}
fs.writeFileSync(path.join(out, 'last-regression.log'), log.join('\n'), 'utf8');
const total = checks.length + (i >= 0 ? 1 : 0);
console.log(`\nSUMMARY pass=${pass}/${total}; log=tools/verify/out/last-regression.log`);
if (pass !== total) process.exit(1);
