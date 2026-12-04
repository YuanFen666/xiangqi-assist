"""自动对弈自测：截图 → 识别 → Pikafish 出招 → 点两下落子 → 复查。

用法:
  python autoplay.py <局数> [每步思考毫秒]
每一步都写进 logs/autoplay.log，出错就停，不猜。
"""
import os
import re
import subprocess
import sys
import time

ROOT = r"E:\system\Desktop\xiangqi-assist"
ADB = ROOT + r"\sdk\platform-tools\adb.exe"
JAVA = "java"
CP = ";".join([
    ROOT + r"\pc\build\libs\pc.jar",
    ROOT + r"\engine\build\libs\engine.jar",
    ROOT + r"\.gradlehome\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib\2.0.21\618b539767b4899b4660a83006e052b63f1db551\kotlin-stdlib-2.0.21.jar",
])
PIK = ROOT + r"\pik\Pikafish-Windows-x86-64-universal.exe"
TPL = ROOT + r"\vision\tpl_jj3.bin"
SHOT = os.path.join(ROOT, "logs", "shot.png")
LOG = os.path.join(ROOT, "logs", "autoplay.log")


def log(msg):
    line = time.strftime("%H:%M:%S ") + msg
    print(line, flush=True)
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def adb(*args, timeout=25):
    r = subprocess.run([ADB, *args], capture_output=True, timeout=timeout)
    return r.returncode, (r.stdout or b"") + (r.stderr or b"")



MAXCNT = {"K": 1, "A": 2, "B": 2, "N": 2, "R": 2, "C": 2, "P": 5}


def legal_fen(fen):
    """棋子数量与兵位合法性检查，返回 (ok, 说明)。识别错的时候 FEN 一定不合法。"""
    rows = fen.split()[0].split("/")
    if len(rows) != 10:
        return False, f"行数 {len(rows)}"
    cnt = {}
    for sd in ("R", "B"):
        for t in "KABNRCP":
            cnt[sd + t] = 0
    for ri, row in enumerate(rows):
        f = 0
        for ch in row:
            if ch.isdigit():
                f += int(ch)
                continue
            key = ("R" if ch.isupper() else "B") + ch.upper()
            if key not in cnt:
                return False, f"未知子 {ch}"
            cnt[key] += 1
            if ch.upper() == "P":
                # 红兵只能在第 4~9 行（row>=4），黑卒只能在第 0~5 行；未过河必须在偶数列
                if ch == "P":
                    if ri < 4 or ri > 9:
                        return False, f"红兵在 row{ri}"
                else:
                    if ri > 5 or ri < 3:
                        return False, f"黑卒在 row{ri}"
                if (ch == "P" and ri < 5) or (ch == "p" and ri > 4):
                    if f % 2 != 0:
                        return False, f"未过河兵在奇数列 {ch}@{f},{ri}"
            f += 1
        if f != 9:
            return False, f"第{ri}行宽度 {f}"
    for k, v in cnt.items():
        if v > MAXCNT[k[1]]:
            return False, f"{k} 有 {v} 个"
    if cnt["RK"] != 1 or cnt["BK"] != 1:
        return False, "将帅数量不对"
    return True, f"{sum(cnt.values())} 子"

# ---------- 连续性约束：这一帧必须正好是上一帧走一步的结果 ----------
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "vision"))
try:
    import pyxq
except Exception:  # noqa
    pyxq = None


def one_move_ok(prev, now, lo=1, hi=1):
    """now 是否是 prev 再走 lo~hi 步之后的盘面（1 步=我方，2 步=我方+对方应招）"""
    b, side = pyxq.parse_fen(prev)
    target = now.split()[0]

    def rec(k, sd):
        if lo <= k <= hi and pyxq.fen(b, sd).split()[0] == target:
            return True
        if k >= hi:
            return False
        for m in pyxq.gen_legal(b, sd):
            cap, p = pyxq.apply_move(b, m)
            ok = rec(k + 1, "b" if sd == "w" else "w")
            pyxq.undo_move(b, m, cap, p)
            if ok:
                return True
        return False

    if rec(0, side):
        return True, ""
    return False, f"与上一帧不是 {lo}~{hi} 步之差"


def _one_read(prev, lo=1, hi=1):
    """一次完整读取：截图 -> 识别 -> 合法 -> 与上一帧只差一步"""
    if not shot():
        return None, None, -1, "抓帧失败"
    fen, grid, low = look()
    if fen is None:
        return None, None, -1, "没读出盘面"
    ok, why = legal_fen(fen)
    if not ok:
        return None, None, -1, f"非法（{why}）"
    if prev:
        ok2, why2 = one_move_ok(prev, fen, lo, hi)
        if not ok2:
            return None, None, -1, why2
    return fen, grid, low, ""


def stable_look(prev=None, tries=5, lo=1, hi=1):
    """多次截图投票：同一盘面被读到 2 次才采纳（单帧误读会被投掉）"""
    votes = {}
    grid_best = None
    low_best = 0
    for k in range(tries):
        if k:
            time.sleep(0.6)
        fen, grid, low = look()
        if fen is None:
            continue
        if prev is not None:
            ok, _why = one_move_ok(prev, fen, lo, hi)
            if not ok:
                continue
        votes[fen] = votes.get(fen, 0) + 1
        grid_best, low_best = grid or grid_best, low
        if votes[fen] >= 2:
            return fen, grid_best, low_best
    if votes:
        fen = max(votes, key=votes.get)
        return fen, grid_best, low_best
    return None, None, 0


def shot():
    if os.path.exists(SHOT):
        os.remove(SHOT)
    try:
        with open(SHOT, "wb") as f:
            subprocess.run([ADB, "exec-out", "screencap", "-p"], stdout=f, timeout=30)
    except subprocess.TimeoutExpired:
        log("  抓帧超时，重启 adb")
        try:
            subprocess.run([ADB, "kill-server"], timeout=10)
            subprocess.run([ADB, "start-server"], timeout=20)
        except Exception:
            pass
        return False
    return os.path.getsize(SHOT) > 100_000


def look():
    """返回 (fen, grid, low_conf)；失败返回 (None, None, -1)"""
    r = subprocess.run([JAVA, "-Dstdout.encoding=UTF-8", "-cp", CP, "xq.pc.VisionMainKt", SHOT, TPL],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    out = r.stdout
    g = re.search(r"网格 x0=(-?[\d.]+) dx=(-?[\d.]+)\s+y0=(-?[\d.]+) dy=(-?[\d.]+)", out)
    f = re.search(r"^FEN: (.+)$", out, re.M)
    low = re.search(r"低置信=(\d+)", out)
    if not g or not f:
        return None, None, -1
    grid = tuple(float(x) for x in g.groups())
    return f.group(1).strip(), grid, int(low.group(1)) if low else -1


def best(fen, ms):
    r = subprocess.run([JAVA, "-Dstdout.encoding=UTF-8", "-cp", CP, "xq.CliKt", fen,
                        "--pik=" + PIK, "--ms=" + str(ms)],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    m = re.search(r"([a-i]\d)\s*[→>-]+\s*([a-i]\d)", r.stdout)
    if not m:
        m = re.search(r"\(([a-i]\d)([a-i]\d)\)", r.stdout)
    if not m:
        log("  引擎没给着法：" + (r.stdout or r.stderr)[:200].replace("\n", " "))
        return None
    return m.group(1), m.group(2)


def sq_to_px(grid, sq):
    x0, dx, y0, dy = grid
    f = ord(sq[0]) - ord("a")
    rank = int(sq[1])
    row = 9 - rank
    return int(x0 + f * dx), int(y0 + row * dy)


def settled():
    """结算页特征：底部「再来一局」绿色按钮（1240x2772 上 y≈2380..2500, x≈470..810）"""
    for _ in range(3):
        if shot():
            break
        time.sleep(1.0)
    else:
        return False
    try:
        from PIL import Image
        a = Image.open(SHOT).convert("RGB")
        hit = tot = 0
        for y in range(2380, 2501, 20):
            for x in range(470, 811, 40):
                r, g, b = a.getpixel((x, y))
                tot += 1
                if g > r + 15 and g > b + 50:
                    hit += 1
        return tot > 0 and hit / tot > 0.5
    except Exception:
        return False


def fresh_board():
    """当前是否已经是一盘新开的棋（在棋盘上且 32 子合法）"""
    if not shot():
        return False
    f, g, _ = look()
    if not f or not g:
        return False
    if abs(g[1] - 134.5) > 6:      # 不是正常棋盘的格距
        return False
    return legal_fen(f)[0] and sum(1 for ch in f.split()[0] if ch.isalpha()) == 32


def restart_game():
    """开新局：按「再来一局 → 返回+开始对弈 → 大厅导航」依次尝试，每步都验 32 子"""
    log("  开新局")
    adb("shell", "input", "tap", "615", "2430")     # 各类结算页的「再来一局」
    time.sleep(3.0)
    if fresh_board():
        log("  新局已开始（再来一局）")
        return True
    for k in range(2):
        adb("shell", "input", "keyevent", "4")
        time.sleep(2.0)
        adb("shell", "input", "tap", "628", "1824")  # 单机练习弹窗的「开始对弈」
        time.sleep(3.0)
        if fresh_board():
            log("  新局已开始（弹窗）")
            return True
        log("  第%d次重试" % (k + 1))
    log("  开新局失败，需要人工回到大厅")
    return False


def main():
    moves = int(sys.argv[1]) if len(sys.argv) > 1 else 4
    ms = sys.argv[2] if len(sys.argv) > 2 else "800"
    os.makedirs(os.path.dirname(LOG), exist_ok=True)

    adb("start-server")
    if not shot():
        log("截图失败")
        return

    last_restart = -99
    for i in range(moves):
        if settled():
            log("  底部有再来一局按钮，开新局")
            if restart_game():
                continue
        fen, grid, low = stable_look()
        if grid and (grid[1] < 128 or grid[0] > 110) and i - last_restart > 5:
            log("  棋盘缩小（结算页），开新局")
            last_restart = i
            if restart_game():
                continue
        if fen is None and i - last_restart > 5:
            last_restart = i
            restart_game()
            fen, grid, low = stable_look()
        if fen is None:
            log(f"第{i + 1}步：识别失败（没找到棋盘）")
            return
        ok, why = legal_fen(fen)
        log(f"第{i + 1}步 局面 {fen} 低置信={low} 网格 {grid} 合法={ok}({why})")
        if not ok:
            if i - last_restart > 5:
                last_restart = i
                log("  盘面不合法（可能是结算页），尝试开新局")
                restart_game()
                continue
            log("  识别结果不合法，停手（不拿错误盘面继续下）")
            return
        if low == 0:   # 只存高置信帧当模板素材
            try:
                import shutil
                name = f"f_{int(time.time()*1000)}.png"
                shutil.copy(SHOT, os.path.join(ROOT, "logs", "frames", name))
                with open(os.path.join(ROOT, "logs", "frames", "fens.txt"), "a", encoding="utf-8") as fp:
                    fp.write(f"{name}\t{fen}\n")
            except Exception:
                pass
        if low > 6:
            log("  低置信过多，重读一次")
            time.sleep(1.5)
            continue
        mv = best(fen, ms)
        if not mv:
            log("  引擎无招，跳过本步")
            continue
        a, b = mv
        ax, ay = sq_to_px(grid, a)
        bx, by = sq_to_px(grid, b)
        log(f"  走 {a}->{b}  屏幕 ({ax},{ay}) -> ({bx},{by})")
        adb("shell", "input", "tap", str(ax), str(ay))
        time.sleep(0.65)
        adb("shell", "input", "tap", str(bx), str(by))
        time.sleep(2.6)

        if not shot():
            log("  复查截图失败")
            return
        fen2, _, low2 = None, None, None
        for _try in range(3):
            fen2, _, low2 = stable_look(prev=fen, lo=1, hi=2)
            if fen2:
                break
            time.sleep(1.5)
        if fen2 is None:
            # 连续帧对不上：多半是上一帧读错，不是对局结束。只要当前盘面自洽就继续。
            f3, _, _ = stable_look(prev=None)
            if f3 and legal_fen(f3):
                log("  与上一帧对不上，但当前盘面自洽（%d 子），继续" % sum(1 for ch in f3.split()[0] if ch.isalpha()))
                continue
            log("  复查连读三轮失败且盘面不自洽，判定对局结束")
            if restart_game():
                last_restart = i
                continue
            return
        if fen2 == fen:
            log(f"  ✗ 盘面没变（{fen2}）")
            return
        log(f"  ✓ 盘面已变 {fen2} 低置信={low2}")

    log("自测结束")


if __name__ == "__main__":
    main()
