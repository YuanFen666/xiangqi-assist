// 补丁：AutoDriver.start() 里提前在后台拉起预判专用的 1 号引擎实例。
const fs = require('fs');
const file = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/AutoDriver.kt';
let src = fs.readFileSync(file, 'utf8');
const crlf = src.indexOf('\r\n') >= 0;
if (crlf) src = src.replace(/\r\n/g, '\n');

const oldS = `        tpl = TemplateStore.load(ctx)
        PosCache.load(ctx)
        Ponder.abort()`;
const newS = `        tpl = TemplateStore.load(ctx)
        PosCache.load(ctx)
        // 预判专用的 1 号引擎实例提前在后台拉起来（首次要加载 50MB NNUE，1~3 秒），
        // 不然第一手预判会白等这段时间。
        Thread {
            try { PikafishHost.engine(ctx.applicationContext, 1) } catch (_: Throwable) { }
        }.apply { isDaemon = true; name = "engine1-warm" }.start()
        Ponder.abort()`;

const n = src.split(oldS).length - 1;
if (n !== 1) {
  console.log(`[失败] 出现 ${n} 次（应为 1 次）`);
  process.exit(1);
}
src = src.replace(oldS, newS);
if (crlf) src = src.replace(/\n/g, '\r\n');
fs.writeFileSync(file, src, 'utf8');
console.log('[成功] AutoDriver.start() 已加 1 号引擎预热');
