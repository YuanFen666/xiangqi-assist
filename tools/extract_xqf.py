# -*- coding: utf-8 -*-
"""
把 chess_book 里的 .XQF 棋谱抽成「每一步的 (盘面, 轮到谁, 走的着法)」。

输出：每行一个 ply，制表符分隔： branchId \t fileId \t board \t side \t move

要点：
- dump_fen_iccs_moves() 返回的是「分支列表」，每个分支是一条完整的着法线（[[fen, move], ...]），
  不是「每步一条」。布局谱里一个文件常有几十条分支，全都要。
- 只保留初始局面就是标准开局的棋谱（残局/让子局/中局谱的初始局面不是标准开局，自然被过滤掉）。
- fileId 用来在统计时去重：同一个文件里多条分支走过同一个局面，只算一局。
- 着法坐标用 cchess 给的（h2e2 这种），Java 端会用自己的规则引擎重新推导并交叉核对，
  约定不一致的话核对会失败、不会静默产出错数据。
"""
import sys, os, io, time, traceback

sys.path.insert(0, r"E:/system/Desktop/xq-tools/pylib")
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding="utf-8", errors="replace")

import cchess

ROOT = r"E:/system/Desktop/xq-tools/booksrc/zgz"
OUT = r"E:/system/Desktop/xq-tools/book_plies.tsv"
MAX_PLIES = 32
START_BOARD = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"


def main():
    files = []
    for d, _, fs in os.walk(ROOT):
        for f in fs:
            if f.lower().endswith(".xqf"):
                files.append(os.path.join(d, f))
    print("找到 XQF 文件:", len(files), flush=True)

    ok = skip_notstart = skip_empty = err = 0
    written = 0
    branch_id = 0
    t0 = time.time()
    out = open(OUT, "w", encoding="utf-8", newline="\n", buffering=1 << 20)
    for i, path in enumerate(files):
        if i % 200 == 0:
            print(f"  {i}/{len(files)}  成功 {ok}  非标准开局 {skip_notstart}  无着法 {skip_empty}  "
                  f"报错 {err}  已写 {written} 行  用时 {time.time()-t0:.0f}s", flush=True)
        try:
            g = cchess.read_from_xqf(path)
            fen0 = g.init_board.to_fen().strip().split()
            board0 = fen0[0]
            if board0 != START_BOARD:
                skip_notstart += 1
                continue
            branches = g.dump_fen_iccs_moves()
            if not branches:
                skip_empty += 1
                continue
            n_br = 0
            for br in branches:
                if not br:
                    continue
                branch_id += 1
                n_br += 1
                for k in range(min(len(br), MAX_PLIES)):
                    fen, mv = br[k]
                    parts = fen.strip().split()
                    b = parts[0]
                    s = parts[1] if len(parts) > 1 else "w"
                    out.write(f"{branch_id}\t{i}\t{b}\t{s}\t{mv}\n")
                    written += 1
            if n_br == 0:
                skip_empty += 1
            else:
                ok += 1
        except Exception:
            err += 1
            if err <= 5:
                print("  报错文件:", path, flush=True)
                traceback.print_exc(limit=3)
    out.close()
    print(f"完成：成功 {ok} 个文件，非标准开局 {skip_notstart}，无着法 {skip_empty}，报错 {err}，"
          f"分支 {branch_id} 条，共写 {written} 行，用时 {time.time()-t0:.0f}s -> {OUT}", flush=True)


if __name__ == "__main__":
    main()
