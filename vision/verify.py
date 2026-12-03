"""用独立内核暴力验证：某局面下红方是否有 N 步杀、有哪些。

用法: python verify.py "<FEN>" [N]
"""
import sys
from pyxq import (parse_fen, fen, gen_legal, gen_moves, king_sq, attacked,
                  inside, R, C, N as N_, B, A, K, P)

CN_NUM = "一二三四五六七八九"
NAME = {'K': '帅', 'A': '仕', 'B': '相', 'N': '马', 'R': '车', 'C': '炮', 'P': '兵'}
NAME_B = {'K': '将', 'A': '士', 'B': '象', 'N': '马', 'R': '车', 'C': '炮', 'P': '卒'}


def sq_name(sq):
    r, c = divmod(sq, 9)
    return chr(ord('a') + c) + str(9 - r)


def ucci(m):
    return sq_name(m[0]) + sq_name(m[1])


def notation(b, side, m):
    frm, to = m
    p = b[frm]
    red = p.isupper()
    name = (NAME if red else NAME_B)[p.upper()]
    fr, fc = divmod(frm, 9)
    tr, tc = divmod(to, 9)
    num = (lambda col: CN_NUM[8 - col]) if red else (lambda col: str(col + 1))
    # 同列双子用前后
    same = [rr for rr in range(10) if b[rr * 9 + fc] == p]
    head = ''
    filepart = num(fc)
    if len(same) >= 2 and p.upper() != 'K':
        idx = same.index(fr)
        front = (idx == 0) if red else (idx == len(same) - 1)
        head = '前' if front else '后'
        filepart = ''
    if fr == tr:
        act = '平' + num(tc)
    else:
        fwd = (tr < fr) if red else (tr > fr)
        act = ('进' if fwd else '退')
        if p.upper() in ('N', 'B', 'A'):
            act += num(tc)
        else:
            act += (CN_NUM[abs(tr - fr) - 1] if red else str(abs(tr - fr)))
    return head + name + filepart + act


def apply_move(b, m):
    frm, to = m
    cap = b[to]
    p = b[frm]
    b[frm] = '.'
    b[to] = p
    return cap, p


def undo_move(b, m, cap, p):
    frm, to = m
    b[frm] = p
    b[to] = cap


def in_check(b, side):
    ks = king_sq(b, side)
    if ks < 0:
        return True
    return attacked(b, ks, 'b' if side == 'w' else 'w')


def is_mate(b, side):
    return in_check(b, side) and not gen_legal(b, side)


def mates_in_1(b, side):
    out = []
    for m in gen_legal(b, side):
        cap, p = apply_move(b, m)
        opp = 'b' if side == 'w' else 'w'
        if is_mate(b, opp):
            out.append(m)
        undo_move(b, m, cap, p)
    return out


def forced_mates_in_2(b, side):
    """红走一手后，无论黑怎么应，红都能一步杀 → 两步杀"""
    out = []
    opp = 'b' if side == 'w' else 'w'
    for m in gen_legal(b, side):
        cap, p = apply_move(b, m)
        opp_moves = gen_legal(b, opp)
        ok = True
        if not opp_moves:
            ok = False  # 已经将死/困毙，不算两步杀
        else:
            for m2 in opp_moves:
                cap2, p2 = apply_move(b, m2)
                if not mates_in_1(b, side):
                    ok = False
                undo_move(b, m2, cap2, p2)
                if not ok:
                    break
        undo_move(b, m, cap, p)
        if ok:
            out.append(m)
    return out


if __name__ == '__main__':
    f = sys.argv[1]
    n = int(sys.argv[2]) if len(sys.argv) > 2 else 2
    b, side = parse_fen(f)
    print('局面:', fen(b, side))
    print('轮走:', '红' if side == 'w' else '黑')
    lm = gen_legal(b, side)
    print(f'合法着法 {len(lm)}')
    m1 = mates_in_1(b, side)
    print('一步杀:', '无' if not m1 else ' '.join(f'{notation(b, side, m)}({ucci(m)})' for m in m1))
    if n >= 2:
        m2 = forced_mates_in_2(b, side)
        print('两步杀(无论对方怎么应):', '无' if not m2 else ' | '.join(f'{notation(b, side, m)}({ucci(m)})' for m in m2))
    # 逐个着法的对手最佳应对（只列出一手后的对方应着数）
    print('\n各着法：走后对方应着数 / 红是否一步杀')
    for m in lm:
        cap, p = apply_move(b, m)
        opp = 'b' if side == 'w' else 'w'
        om = gen_legal(b, opp)
        mm = mates_in_1(b, side) if om else []
        undo_move(b, m, cap, p)
        print(f'  {notation(b, side, m):8s} {ucci(m)}  应着 {len(om):2d}  红一步杀 {len(mm)}')
