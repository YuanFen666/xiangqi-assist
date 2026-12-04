"""独立的中国象棋规则实现（用于交叉校验 Kotlin 引擎）。

刻意不复用主程序的任何代码，只用最朴素的写法：
- 走法生成：车/炮滑行、马蹩腿、象塞眼且不过河、士九宫斜走、将九宫直走、兵过河可横
- 合法性：走后己方将/帅不能被任何敌子攻击（含对脸将规则）
"""

K = 'K'; A = 'A'; B = 'B'; N = 'N'; R = 'R'; C = 'C'; P = 'P'
START = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w"


def parse_fen(fen):
    parts = fen.split()
    rows = parts[0].split('/')
    assert len(rows) == 10, fen
    b = ['.'] * 90
    for r, row in enumerate(rows):
        c = 0
        for ch in row:
            if ch.isdigit():
                c += int(ch)
            else:
                b[r * 9 + c] = ch
                c += 1
    side = 'b' if len(parts) > 1 and parts[1].startswith('b') else 'w'
    return b, side


def fen(b, side):
    out = []
    for r in range(10):
        s = ''
        empty = 0
        for c in range(9):
            p = b[r * 9 + c]
            if p == '.':
                empty += 1
            else:
                if empty:
                    s += str(empty); empty = 0
                s += p
        if empty:
            s += str(empty)
        out.append(s)
    return '/'.join(out) + (' b' if side == 'b' else ' w')


def is_red(p):
    return p != '.' and p.isupper()


def side_of(p):
    return 'w' if p.isupper() else 'b'


def inside(r, c):
    return 0 <= r < 10 and 0 <= c < 9


def in_palace(side, r, c):
    if not (3 <= c <= 5):
        return False
    return (7 <= r <= 9) if side == 'w' else (0 <= r <= 2)


def crossed(side, r):
    return r <= 4 if side == 'w' else r >= 5


def gen_moves(b, side):
    """返回 (from, to) 伪合法着法（未过滤自将）"""
    out = []
    for sq in range(90):
        p = b[sq]
        if p == '.' or side_of(p) != side:
            continue
        r, c = divmod(sq, 9)
        t = p.upper()
        if t == R:
            for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                rr, cc = r + dr, c + dc
                while inside(rr, cc):
                    q = b[rr * 9 + cc]
                    if q == '.':
                        out.append((sq, rr * 9 + cc))
                    else:
                        if side_of(q) != side:
                            out.append((sq, rr * 9 + cc))
                        break
                    rr += dr; cc += dc
        elif t == C:
            for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                rr, cc = r + dr, c + dc
                jumped = False
                while inside(rr, cc):
                    q = b[rr * 9 + cc]
                    if not jumped:
                        if q == '.':
                            out.append((sq, rr * 9 + cc))
                        else:
                            jumped = True
                    else:
                        if q != '.':
                            if side_of(q) != side:
                                out.append((sq, rr * 9 + cc))
                            break
                    rr += dr; cc += dc
        elif t == N:
            for dr, dc in ((-2, -1), (-2, 1), (2, -1), (2, 1), (-1, -2), (1, -2), (-1, 2), (1, 2)):
                rr, cc = r + dr, c + dc
                if not inside(rr, cc):
                    continue
                # 蹩腿：先走长边一步
                if abs(dr) == 2:
                    lr, lc = r + dr // 2, c
                else:
                    lr, lc = r, c + dc // 2
                if b[lr * 9 + lc] != '.':
                    continue
                q = b[rr * 9 + cc]
                if q == '.' or side_of(q) != side:
                    out.append((sq, rr * 9 + cc))
        elif t == B:
            for dr, dc in ((-2, -2), (-2, 2), (2, -2), (2, 2)):
                rr, cc = r + dr, c + dc
                if not inside(rr, cc):
                    continue
                er, ec = r + dr // 2, c + dc // 2
                if b[er * 9 + ec] != '.':
                    continue
                if crossed(side, rr):   # 象不过河
                    continue
                q = b[rr * 9 + cc]
                if q == '.' or side_of(q) != side:
                    out.append((sq, rr * 9 + cc))
        elif t == A:
            for dr, dc in ((-1, -1), (-1, 1), (1, -1), (1, 1)):
                rr, cc = r + dr, c + dc
                if inside(rr, cc) and in_palace(side, rr, cc):
                    q = b[rr * 9 + cc]
                    if q == '.' or side_of(q) != side:
                        out.append((sq, rr * 9 + cc))
        elif t == K:
            for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                rr, cc = r + dr, c + dc
                if inside(rr, cc) and in_palace(side, rr, cc):
                    q = b[rr * 9 + cc]
                    if q == '.' or side_of(q) != side:
                        out.append((sq, rr * 9 + cc))
        elif t == P:
            fwd = -1 if side == 'w' else 1
            rr, cc = r + fwd, c
            if inside(rr, cc):
                q = b[rr * 9 + cc]
                if q == '.' or side_of(q) != side:
                    out.append((sq, rr * 9 + cc))
            if crossed(side, r):
                for dc in (-1, 1):
                    cc = c + dc
                    if inside(r, cc):
                        q = b[r * 9 + cc]
                        if q == '.' or side_of(q) != side:
                            out.append((sq, r * 9 + cc))
    return out


def attacked(b, sq, by):
    """sq 是否被 by 方攻击（含对脸将）"""
    r, c = divmod(sq, 9)
    enemy_king = 'k' if by == 'b' else 'K'
    # 对脸将：同列直视，中间无子则为攻击
    for dr in (-1, 1):
        rr = r + dr
        while inside(rr, c):
            q = b[rr * 9 + c]
            if q != '.':
                if q == enemy_king:
                    return True
                break
            rr += dr
    for frm, to in gen_moves(b, by):
        if to == sq:
            return True
    return False


def king_sq(b, side):
    target = K if side == 'w' else 'k'
    for i, p in enumerate(b):
        if p == target:
            return i
    return -1


def gen_legal(b, side):
    out = []
    for frm, to in gen_moves(b, side):
        p = b[frm]
        cap = b[to]
        b[frm] = '.'
        b[to] = p
        ks = king_sq(b, side)
        ok = ks >= 0 and not attacked(b, ks, 'b' if side == 'w' else 'w')
        b[frm] = p
        b[to] = cap
        if ok:
            out.append((frm, to))
    return out


def perft(b, side, depth):
    if depth == 0:
        return 1
    n = 0
    for frm, to in gen_legal(b, side):
        p = b[frm]; cap = b[to]
        b[frm] = '.'; b[to] = p
        n += perft(b, 'b' if side == 'w' else 'w', depth - 1)
        b[frm] = p; b[to] = cap
        if n > 10 ** 9:
            break
    return n


if __name__ == '__main__':
    b, side = parse_fen(START)
    print('perft1', len(gen_legal(b, side)))
    print('perft2', perft([x for x in b], side, 2))
    print('perft3', perft([x for x in b], side, 3))


def apply_move(b, m):
    """m = (frm, to)，返回 (被吃子, 走的子)"""
    frm, to = m
    cap = b[to]
    p = b[frm]
    b[frm] = "."
    b[to] = p
    return cap, p


def undo_move(b, m, cap, p):
    frm, to = m
    b[frm] = p
    b[to] = cap
