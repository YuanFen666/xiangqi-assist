const fs = require('fs');

function patch(p, pairs) {
  let s = fs.readFileSync(p, 'utf8');
  for (const [a, b] of pairs) {
    if (!s.includes(a)) { console.log('MISS in ' + p + ': ' + a.slice(0, 60)); continue; }
    s = s.replace(a, b);
  }
  fs.writeFileSync(p, s);
  console.log('patched ' + p);
}

// 1) Grid 加 flipped 与取点函数
patch('engine/src/main/kotlin/xq/vision/BoardVision.kt', [[
`    class Grid(val xs: IntArray, val ys: IntArray) {
        val dx: Double = (xs[8] - xs[0]) / 8.0
        val dy: Double = (ys[9] - ys[0]) / 9.0
        fun sane(): Boolean = dx in 40.0..400.0 && dy in 40.0..400.0
    }`,
`    class Grid(val xs: IntArray, val ys: IntArray, val flipped: Boolean = false) {
        val dx: Double = (xs[8] - xs[0]) / 8.0
        val dy: Double = (ys[9] - ys[0]) / 9.0
        fun sane(): Boolean = dx in 40.0..400.0 && dy in 40.0..400.0
        /** 棋盘坐标（0,0 = 黑方底线左端）→ 屏幕 x */
        fun xOf(file: Int): Int = if (flipped) xs[8 - file] else xs[file]
        /** 棋盘坐标 → 屏幕 y */
        fun yOf(rank: Int): Int = if (flipped) ys[9 - rank] else ys[rank]
    }`
], [
`        low = cells.count { it.score < 0.55 }
        return Result(fen(board), grid, cells, unknown, low)`,
`        // 朝向归一：真人对战轮到执黑时，JJ 会把棋盘转 180°（红在上、黑在下）。
        // FEN 约定第 0 行是黑方底线，所以先找红帅：帅跑到上半盘就说明整盘是倒的，
        // 把每个子的 file/rank 翻 180°，网格标记 flipped（AutoPlayer 落点时按它换向）。
        // 不翻的后果：红相/仕被写到对方阵地，Pikafish 判非法局面直接退出进程
        // —— 2026-12-05 17:53 真人对战执黑实测，引擎连退 5 次、一步没算出来。
        run {
            val k = cells.firstOrNull { it.piece == 'K' }
            if (k != null && k.rank < 5) {
                for (i in cells.indices) {
                    val c = cells[i]
                    cells[i] = Cell(8 - c.file, 9 - c.rank, c.cx, c.cy, c.piece, c.score, c.bright)
                }
                board.fill(null)
                for (c in cells) board[c.rank * 9 + c.file] = c.piece
                grid = Grid(grid.xs, grid.ys, flipped = true)
            }
        }
        low = cells.count { it.score < 0.55 }
        return Result(fen(board), grid, cells, unknown, low)`
]]);

// 2) 落点按 flipped 换向
patch('app/src/main/java/com/xq/assist/AutoPlayer.kt', [[
`        val p1 = PointF(jitter(grid.xs[from % 9]), jitter(grid.ys[from / 9]))
        val p2 = PointF(jitter(grid.xs[to % 9]), jitter(grid.ys[to / 9]))`,
`        val p1 = PointF(jitter(grid.xOf(from % 9)), jitter(grid.yOf(from / 9)))
        val p2 = PointF(jitter(grid.xOf(to % 9)), jitter(grid.yOf(to / 9)))`
]]);
