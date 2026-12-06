const fs = require('fs');
let ok = 0, fail = 0;
function rep(name, file, a, b) {
  let s = fs.readFileSync(file, 'utf8');
  if (!s.includes(a)) { console.log('MISS  ' + name); fail++; return; }
  fs.writeFileSync(file, s.replace(a, b));
  console.log('OK    ' + name);
  ok++;
}

const AR = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/AutoReader.kt';
const AD = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/AutoDriver.kt';

// 识别耗时的分解打进日志，方便确认提速到底发生在哪一步
rep('AutoReader 打耗时分解', AR,
`                    LogFile.w("AutoTap", "识别结束 \${System.currentTimeMillis() - t1}ms")`,
`                    LogFile.w("AutoTap", "识别结束 \${System.currentTimeMillis() - t1}ms  \${xq.vision.BoardVision.lastPhases}")`);

// 轮询间隔：识别从 ~750ms 降到 ~150ms 之后，一轮读屏只要 ~400ms，
// 450ms 的轮询间隔反而成了主要等待。降到 300ms。
rep('pollMs 450->300', AD,
`    private var pollMs: Long = 450L`,
`    private var pollMs: Long = 300L`);

console.log('\n成功 ' + ok + ' / 失败 ' + fail);
