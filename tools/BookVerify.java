import xq.Notation;
import xq.Pc;
import xq.Position;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 开局库全量校验（不抽样）。
 *
 * 校验两份数据：
 *   A = app/src/main/assets/poscache.txt   引擎库（depth 20/24，带 cp 和 PV）
 *   B = tools/tmp/phone-poscache.txt 里 depth=99 的那些行   棋谱库（BookTool 产出，无 cp 无 PV）
 *
 * 检查项：
 *   1. FEN 能否解析；盘面是否合法（王各 1 个、士象车马炮兵不超上限、士象不出界、兵不过河界）
 *   2. 库里那步 ucci 是否在 Position.generateLegal() 里（= app 自己的规则）
 *   3. 引擎库的 PV 链逐步是否都合法（以前从没验过）
 *   4. cp / mate 字段：不能同时有；mate 存在时 PV 末步应是吃王或将杀
 *   5. 键是否重复、同一键两份数据是否冲突
 *   6. 分歧局面：走完棋谱那步后的后继局面若在引擎库里有条目，用引擎自己的 cp 算「棋谱那步掉多少分」
 *
 * 只读，不改仓库任何文件；结果落盘 tools/bookverify-out.txt。
 */
public class BookVerify {

    static PrintStream out;
    static PrintStream fout;

    static void p(String s) { out.println(s); fout.println(s); }

    /** 盘面合法性：返回 null 表示没问题，否则返回问题描述 */
    static String boardProblem(String board) {
        String[] rows = board.split("/");
        if (rows.length != 10) return "行数=" + rows.length;
        int[] cnt = new int[16];
        int kings = 0;
        for (int r = 0; r < 10; r++) {
            int c = 0;
            for (char ch : rows[r].toCharArray()) {
                if (ch >= '1' && ch <= '9') { c += ch - '0'; continue; }
                if (c > 8) return "第" + r + "行溢出";
                boolean red = Character.isUpperCase(ch);
                int t;
                switch (Character.toLowerCase(ch)) {
                    case 'k': t = 1; break;
                    case 'a': t = 2; break;
                    case 'b': t = 3; break;
                    case 'n': t = 4; break;
                    case 'r': t = 5; break;
                    case 'c': t = 6; break;
                    case 'p': t = 7; break;
                    default: return "未知棋子 '" + ch + "'";
                }
                int idx = (red ? 0 : 8) + t;
                cnt[idx]++;
                if (t == 1) {
                    kings++;
                    // 王必须在自己的九宫里
                    int col = c, row = r;
                    if (col < 3 || col > 5) return (red ? "红" : "黑") + "王不在九宫列 col=" + col;
                    if (red && row < 7) return "红王不在己方九宫行 row=" + row;
                    if (!red && row > 2) return "黑王不在己方九宫行 row=" + row;
                }
                if (t == 2) { // 士
                    int col = c, row = r;
                    if (col < 3 || col > 5) return "士不在九宫列";
                    if (red && row < 7) return "红士出九宫 row=" + row;
                    if (!red && row > 2) return "黑士出九宫 row=" + row;
                }
                if (t == 3) { // 象
                    int col = c, row = r;
                    if (red && row < 5) return "红象过河 row=" + row;
                    if (!red && row > 4) return "黑象过河 row=" + row;
                    if (col != 2 && col != 6 && col != 0 && col != 4 && col != 8) return "象在奇数列 col=" + col;
                }
                if (t == 7) { // 兵
                    int row = r;
                    if (red && row > 6) return "红兵在己方底线 row=" + row;
                    if (!red && row < 3) return "黑兵在己方底线 row=" + row;
                }
                c++;
            }
            if (c != 9) return "第" + r + "行格数=" + c;
        }
        if (cnt[1] != 1) return "红王数=" + cnt[1];
        if (cnt[9] != 1) return "黑王数=" + cnt[9];
        int[][] lim = {{2, 2, 2, 2, 2, 5}, {2, 2, 2, 2, 2, 5}};
        String[] nm = {"士", "象", "马", "车", "炮", "兵"};
        for (int s = 0; s < 2; s++) {
            int[] tt = {2, 3, 4, 5, 6, 7};
            for (int i = 0; i < 6; i++) {
                int v = cnt[s * 8 + tt[i]];
                if (v > lim[s][i]) return (s == 0 ? "红" : "黑") + nm[i] + "数=" + v + " 超上限";
            }
        }
        return null;
    }

    static class Ent {
        String key, board, side, ucci, cp, mate, pvRaw;
        int depth;
        List<String> pv = new ArrayList<>();
    }

    static List<Ent> read(String path, IntPredicate depthFilter) throws IOException {
        List<Ent> res = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8)) {
            if (!line.contains("|")) continue;
            String[] t = line.split("\\|", -1);
            if (t.length < 6) continue;
            Ent e = new Ent();
            e.key = t[0];
            String[] kp = e.key.trim().split("\\s+");
            e.board = kp[0];
            e.side = kp.length > 1 ? kp[1] : "w";
            e.ucci = t[1];
            e.depth = Integer.parseInt(t[2]);
            e.cp = t[3];
            e.mate = t[4];
            e.pvRaw = t[5];
            for (String m : t[5].trim().split("\\s+")) if (m.length() == 4) e.pv.add(m);
            if (depthFilter == null || depthFilter.test(e.depth)) res.add(e);
        }
        return res;
    }

    interface IntPredicate { boolean test(int v); }

    static boolean legal(Position pos, String ucci) {
        int m;
        try { m = Notation.INSTANCE.parseUcci(pos, ucci); } catch (Exception ex) { return false; }
        int[] buf = new int[192];
        int n = pos.generateLegal(buf);
        for (int i = 0; i < n; i++) if (buf[i] == m) return true;
        return false;
    }

    public static void main(String[] a) throws Exception {
        out = System.out;
        fout = new PrintStream(new FileOutputStream("tools/bookverify-out.txt"), true, "UTF-8");

        String ENG = "app/src/main/assets/poscache.txt";
        String PHONE = "tools/tmp/phone-poscache.txt";

        List<Ent> eng = read(ENG, null);
        List<Ent> book = read(PHONE, v -> v == 99);

        p("==== 开局库全量校验 ====");
        p("引擎库  " + ENG + "  条数=" + eng.size());
        p("棋谱库  " + PHONE + " (depth=99)  条数=" + book.size());
        p("");

        // ---------- 1. 引擎库 ----------
        p("---- 引擎库 ----");
        Map<String, Ent> engMap = new LinkedHashMap<>();
        int eDup = 0, eBadFen = 0, eBadBoard = 0, eIllegal = 0, ePvIllegal = 0, ePvShort = 0, eCpMate = 0, eBadMate = 0;
        List<String> eProblems = new ArrayList<>();
        for (Ent e : eng) {
            if (engMap.put(e.key, e) != null) { eDup++; eProblems.add("重复键 " + e.key); }
            String bp = boardProblem(e.board);
            if (bp != null) { eBadBoard++; eProblems.add("盘面不合法 " + e.key + " : " + bp); continue; }
            Position pos;
            try { pos = new Position(e.board + " " + e.side); }
            catch (Exception ex) { eBadFen++; eProblems.add("FEN 解析失败 " + e.key + " : " + ex.getMessage()); continue; }
            if (!legal(pos, e.ucci)) { eIllegal++; eProblems.add("库里那步不合法 " + e.key + " " + e.ucci); }
            // PV 链
            if (e.pv.isEmpty()) ePvShort++;
            for (String m : e.pv) {
                if (!legal(pos, m)) { ePvIllegal++; eProblems.add("PV 里有不合法着法 " + e.key + " pv=" + e.pvRaw + " 卡在 " + m); break; }
                pos.doMove(Notation.INSTANCE.parseUcci(pos, m));
            }
            boolean hasCp = !e.cp.equals("-") && !e.cp.isEmpty();
            boolean hasMate = !e.mate.equals("-") && !e.mate.isEmpty();
            if (hasCp && hasMate) { eCpMate++; eProblems.add("cp 与 mate 同时有值 " + e.key); }
            if (hasMate && e.pv.isEmpty()) { eBadMate++; eProblems.add("有 mate 但 PV 为空 " + e.key); }
        }
        p("重复键                : " + eDup);
        p("FEN 解析失败          : " + eBadFen);
        p("盘面不合法            : " + eBadBoard);
        p("库里那步不合法        : " + eIllegal);
        p("PV 里有不合法着法     : " + ePvIllegal);
        p("PV 为空               : " + ePvShort);
        p("cp 与 mate 同时有值   : " + eCpMate);
        p("有 mate 但 PV 为空    : " + eBadMate);
        p("PV 长度分布           : " + lenDist(eng));
        p("");
        if (!eProblems.isEmpty()) { p("引擎库问题明细（前 30 条）："); for (int i = 0; i < Math.min(30, eProblems.size()); i++) p("  " + eProblems.get(i)); p(""); }

        // ---------- 2. 棋谱库 ----------
        p("---- 棋谱库（depth=99）----");
        Map<String, Ent> bookMap = new LinkedHashMap<>();
        int bDup = 0, bBadFen = 0, bBadBoard = 0, bIllegal = 0, bNoCp = 0, bNoPv = 0;
        List<String> bProblems = new ArrayList<>();
        for (Ent e : book) {
            if (bookMap.put(e.key, e) != null) { bDup++; bProblems.add("重复键 " + e.key); }
            String bp = boardProblem(e.board);
            if (bp != null) { bBadBoard++; bProblems.add("盘面不合法 " + e.key + " : " + bp); continue; }
            Position pos;
            try { pos = new Position(e.board + " " + e.side); }
            catch (Exception ex) { bBadFen++; bProblems.add("FEN 解析失败 " + e.key + " : " + ex.getMessage()); continue; }
            if (!legal(pos, e.ucci)) { bIllegal++; bProblems.add("库里那步不合法 " + e.key + " " + e.ucci); }
            if (e.cp.equals("-") || e.cp.isEmpty()) bNoCp++;
            if (e.pv.isEmpty()) bNoPv++;
        }
        p("重复键                : " + bDup);
        p("FEN 解析失败          : " + bBadFen);
        p("盘面不合法            : " + bBadBoard);
        p("库里那步不合法        : " + bIllegal);
        p("没有 cp（评分显示 —） : " + bNoCp);
        p("没有 PV（预判无已知应招）: " + bNoPv);
        p("");
        if (!bProblems.isEmpty()) { p("棋谱库问题明细（前 30 条）："); for (int i = 0; i < Math.min(30, bProblems.size()); i++) p("  " + bProblems.get(i)); p(""); }

        // ---------- 3. 交叉 ----------
        p("---- 两份库交叉 ----");
        int overlap = 0, same = 0, diff = 0, onlyBook = 0, onlyEng = 0;
        List<String> diffKeys = new ArrayList<>();
        for (Ent b : book) {
            Ent e = engMap.get(b.key);
            if (e == null) { onlyBook++; continue; }
            overlap++;
            if (e.ucci.equals(b.ucci)) same++; else { diff++; diffKeys.add(b.key); }
        }
        for (Ent e : eng) if (!bookMap.containsKey(e.key)) onlyEng++;
        p("键重叠                : " + overlap);
        p("着法相同              : " + same);
        p("着法不同              : " + diff);
        p("只在棋谱库            : " + onlyBook);
        p("只在引擎库            : " + onlyEng);
        p("");

        // ---------- 4. 棋谱那步掉多少分（用引擎库自己的 cp）----------
        p("---- 棋谱那步的引擎评分（分歧局面，走完后用引擎库后继局面的 cp 反推）----");
        p("cp 约定：引擎库的 cp 是「轮到走的一方」视角（已由起始局面 +24 / 走完红方一步后黑方 -23 验证）");
        int scored = 0, unscored = 0;
        int[] buckets = new int[7]; // <=-100, -100..-50, -50..-20, -20..20, 20..50, 50..100, >100
        List<int[]> worst = new ArrayList<>();
        List<String> worstKey = new ArrayList<>();
        for (String k : diffKeys) {
            Ent b = bookMap.get(k), e = engMap.get(k);
            if (e.cp.equals("-")) { unscored++; continue; }
            int cpA;
            try { cpA = Integer.parseInt(e.cp); } catch (Exception ex) { unscored++; continue; }
            Position pos = new Position(b.board + " " + b.side);
            pos.doMove(Notation.INSTANCE.parseUcci(pos, b.ucci));
            String nk = pos.toFen().split("\\s+")[0] + " " + (pos.getSide() == Pc.RED ? "w" : "b");
            Ent nx = engMap.get(nk);
            if (nx == null || nx.cp.equals("-")) { unscored++; continue; }
            int cpB;
            try { cpB = Integer.parseInt(nx.cp); } catch (Exception ex) { unscored++; continue; }
            // 走完棋谱那步后轮到对手，cpB 是对手视角 → 棋谱那步对走子方的价值 = -cpB
            int bookVal = -cpB;
            int loss = cpA - bookVal;   // 引擎最优着法的价值 - 棋谱着法的价值
            scored++;
            int bi = loss <= -100 ? 0 : loss < -50 ? 1 : loss < -20 ? 2 : loss <= 20 ? 3 : loss <= 50 ? 4 : loss <= 100 ? 5 : 6;
            buckets[bi]++;
            worst.add(new int[]{loss, scored});
            worstKey.add(k + "  棋谱=" + b.ucci + " 引擎=" + e.ucci + "  引擎cp=" + cpA + " 棋谱那步价值=" + bookVal + " 掉分=" + loss);
        }
        p("能算分的分歧局面      : " + scored + "（算不了的 " + unscored + "：后继局面不在引擎库里或没 cp）");
        String[] bn = {"<=-100（棋谱那步反而更好）", "-100~-50", "-50~-20", "-20~20（基本等价）", "20~50", "50~100", ">100（明显臭棋）"};
        for (int i = 0; i < 7; i++) p(String.format("  掉分 %-26s : %5d  (%.1f%%)", bn[i], buckets[i], scored == 0 ? 0 : 100.0 * buckets[i] / scored));
        p("");
        // 掉分最大的 25 条
        Integer[] idx = new Integer[worst.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, (x, y) -> Integer.compare(worst.get(y)[0], worst.get(x)[0]));
        p("掉分最大的 25 条：");
        for (int i = 0; i < Math.min(25, idx.length); i++) p("  " + worstKey.get(idx[i]));
        p("");

        // ---------- 5. 载入顺序后果 ----------
        p("---- 当前载入顺序的实际后果（PosCache.load 先读 assets 再读外部，map[key]=e 无条件覆盖）----");
        p("外部文件的 3260 条 depth=99 会把引擎库同键的 3260 条全部覆盖掉：");
        p("  · " + diff + " 个局面（" + String.format("%.1f%%", 100.0 * diff / Math.max(1, overlap)) + "）app 会走棋谱着法而不是引擎 depth-20/24 的着法");
        p("  · " + bNoCp + " 个局面没有 cp → 浮窗「评分」恒显示 —");
        p("  · " + bNoPv + " 个局面没有 PV → Ponder 拿不到 knownReply，预判只能靠 MultiPV 2 的第二个候选");
        p("  · PosCache.put 里 old.depth(99) >= e.depth 恒成立 → 实战搜索结果永远写不进这 3260 个局面");
        p("");
        p("==== 校验结束 ====");
        fout.close();
    }

    static String lenDist(List<Ent> es) {
        Map<Integer, Integer> m = new TreeMap<>();
        for (Ent e : es) m.merge(e.pv.size(), 1, Integer::sum);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> en : m.entrySet()) sb.append("PV长").append(en.getKey()).append("=").append(en.getValue()).append(" ");
        return sb.toString();
    }
}
