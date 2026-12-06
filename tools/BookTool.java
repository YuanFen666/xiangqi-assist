import xq.Notation;
import xq.Position;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 棋谱 → 开局库（PosCache 格式）。
 *
 * 输入：extract_xqf.py 产出的 TSV，每行一个 ply：
 *        branchId \t fileId \t board \t side \t move
 * 输出：poscache.txt，每行 key|ucci|depth|cp|mate|pv
 *
 * 做法：不信任外部坐标约定。每个 ply 用本项目的 Position 枚举合法着法，
 * 逐个在盘面副本上落子，看哪一步能把「当前盘面」变成「棋谱里下一步的盘面」。
 * 找到唯一的一步才收录；同时拿 Notation.ucci() 和棋谱里自带的坐标串对一遍，
 * 对不上就记为「约定不一致」并丢弃，不静默产出错数据。
 *
 * 统计按「文件」去重：同一个文件里多条分支走过同一个局面，只算一局、同一着法只算一次。
 * 否则布局谱里一个文件几十条分支会把开局库刷成「这个文件说了算」。
 *
 * 收录门槛：同一局面至少 minGames 个文件走过，且最常见的那一步占比 ≥ minShare。
 * depth 填 99，让 PosCache.get(fen, minDepth) 的深度闸门永远放行（开局库不参与深度比较）。
 */
public class BookTool {

    static int[] parseBoard(String board) {
        int[] b = new int[90];
        String[] rows = board.split("/");
        if (rows.length != 10) return null;
        for (int r = 0; r < 10; r++) {
            int c = 0;
            for (char ch : rows[r].toCharArray()) {
                if (ch >= '1' && ch <= '9') { c += ch - '0'; continue; }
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
                    default: return null;
                }
                if (c > 8) return null;
                b[r * 9 + c] = red ? t : (t | 8);
                c++;
            }
            if (c != 9) return null;
        }
        return b;
    }

    static String key(String board, String side) {
        return board + " " + (side.startsWith("b") ? "b" : "w");
    }

    static long[] stat = new long[9];   // plies, used, noMove, ambiguous, convMismatch, fenBad, sideBad, branches, tooDeep
    static Map<String, Map<String, Integer>> counts = new HashMap<>();
    static Map<String, Set<Integer>> filesOf = new HashMap<>();
    static Map<String, Integer> minPly = new HashMap<>();   // 该局面最早出现在第几个 ply（0 = 初始局面）
    static Set<String> seenInFile = new HashSet<>();
    static int curFile = -1;

    /** 处理一条分支（着法线）：最后一个 ply 没有「下一步盘面」可对，直接丢弃。 */
    static void processBranch(List<String[]> br) {
        stat[7]++;
        int[] buf = new int[192];
        for (int i = 0; i + 1 < br.size(); i++) {
            String board = br.get(i)[0], side = br.get(i)[1], mvStr = br.get(i)[2];
            String nBoard = br.get(i + 1)[0], nSide = br.get(i + 1)[1];
            stat[0]++;
            if (side.startsWith("b") == nSide.startsWith("b")) { stat[6]++; continue; }
            int[] target = parseBoard(nBoard);
            if (target == null) { stat[5]++; continue; }
            Position pos;
            try { pos = new Position(board + " " + side); } catch (Throwable t) { stat[5]++; continue; }
            int n = pos.generateLegal(buf);
            int found = -1, matches = 0;
            int[] src = pos.getB();
            for (int j = 0; j < n; j++) {
                int m = buf[j];
                int from = m >> 8, to = m & 255;
                int[] b2 = src.clone();
                b2[to] = b2[from];
                b2[from] = 0;
                if (Arrays.equals(b2, target)) { matches++; found = m; }
            }
            if (matches == 0) { stat[2]++; continue; }
            if (matches > 1) { stat[3]++; continue; }
            String ucci = Notation.INSTANCE.ucci(found);
            if (!ucci.equals(mvStr)) { stat[4]++; continue; }
            String k = key(board, side);
            minPly.merge(k, i, Math::min);
            String tag = k + "|" + ucci;
            if (!seenInFile.add(tag)) continue;      // 同一文件里已经算过这一对了
            counts.computeIfAbsent(k, x -> new HashMap<>()).merge(ucci, 1, Integer::sum);
            filesOf.computeIfAbsent(k, x -> new HashSet<>()).add(curFile);
            stat[1]++;
        }
    }

    public static void main(String[] args) throws Exception {
        String in = args[0], out = args[1];
        int minFiles = Integer.parseInt(args[2]);
        double minShare = Double.parseDouble(args[3]);
        int cap = Integer.parseInt(args[4]);
        int maxPly = args.length > 5 ? Integer.parseInt(args[5]) : 0;   // 0 = 不限深度
        int plyStep = args.length > 6 ? Integer.parseInt(args[6]) : 0;  // 每 100 ply 增加的门槛，0 = 不随深度加严

        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(in), StandardCharsets.UTF_8), 1 << 20);
        String line;
        int curBranch = -1;
        List<String[]> cur = new ArrayList<>();
        int files = 0;
        Set<Integer> fileSet = new HashSet<>();
        while ((line = br.readLine()) != null) {
            String[] t = line.split("\t");
            if (t.length < 5) continue;
            int bid = Integer.parseInt(t[0]);
            int fid = Integer.parseInt(t[1]);
            if (fid != curFile) {
                if (!cur.isEmpty()) processBranch(cur);
                cur = new ArrayList<>();
                curBranch = -1;
                curFile = fid;
                seenInFile = new HashSet<>();
                files++;
                fileSet.add(fid);
            }
            if (bid != curBranch) {
                if (!cur.isEmpty()) processBranch(cur);
                cur = new ArrayList<>();
                curBranch = bid;
            }
            cur.add(new String[]{t[2], t[3], t[4]});
        }
        if (!cur.isEmpty()) processBranch(cur);
        br.close();

        System.out.println("=== 解析 ===");
        System.out.println("文件数          : " + files);
        System.out.println("分支（着法线）数 : " + stat[7]);
        System.out.println("可用 ply        : " + stat[0]);
        System.out.println("成功推出着法    : " + stat[1]);
        System.out.println("推不出着法      : " + stat[2]);
        System.out.println("多解（歧义）    : " + stat[3]);
        System.out.println("坐标约定不一致  : " + stat[4]);
        System.out.println("FEN 解析失败    : " + stat[5]);
        System.out.println("轮次没交替      : " + stat[6]);
        System.out.println("不同局面数      : " + counts.size());

        List<String[]> keep = new ArrayList<>();   // {key, ucci, files, total, share}
        for (Map.Entry<String, Map<String, Integer>> e : counts.entrySet()) {
            String k = e.getKey();
            int f = filesOf.get(k).size();
            int ply = minPly.getOrDefault(k, 0);
            int need = minFiles + (ply * plyStep) / 100;
            if (f < need) continue;
            if (maxPly > 0 && ply > maxPly) { stat[8]++; continue; }
            int total = 0;
            String best = null; int bestN = 0;
            for (Map.Entry<String, Integer> m : e.getValue().entrySet()) {
                total += m.getValue();
                if (m.getValue() > bestN) { bestN = m.getValue(); best = m.getKey(); }
            }
            double share = bestN / (double) total;
            if (share < minShare) continue;
            keep.add(new String[]{k, best, String.valueOf(f), String.valueOf(total), String.format(Locale.ROOT, "%.3f", share)});
        }
        keep.sort((a, b) -> Integer.compare(Integer.parseInt(b[2]), Integer.parseInt(a[2])));
        System.out.println("=== 收录 ===");
        System.out.println("过门槛局面数    : " + keep.size() + "（门槛：≥" + minFiles + " 个文件走过，且占比 ≥" + (int) (minShare * 100) + "%）");
        if (plyStep > 0) System.out.println("门槛随深度加严  : 每 100 ply +" + plyStep + "（ply10 需 " + (minFiles + plyStep / 10) + " 个文件，ply25 需 " + (minFiles + plyStep / 4) + " 个）");
        if (maxPly > 0) System.out.println("超出 ply 上限丢弃: " + stat[8] + "（只收前 " + maxPly + " 个 ply 以内的局面）");
        int n = Math.min(keep.size(), cap);
        System.out.println("写盘条数        : " + n);

        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            for (int i = 0; i < n; i++) {
                String[] k = keep.get(i);
                w.write(k[0] + "|" + k[1] + "|99|-|-|\n");
            }
        }
        System.out.println("已写 -> " + out);
        System.out.println("=== 前 20 条（附中文记谱）===");
        for (int i = 0; i < Math.min(20, n); i++) {
            String[] k = keep.get(i);
            String cn = "";
            try {
                String[] p = k[0].split(" ");
                Position pos = new Position(p[0] + " " + p[1]);
                cn = Notation.INSTANCE.move(pos, Notation.INSTANCE.parseUcci(pos, k[1]));
            } catch (Throwable t) { cn = "?"; }
            System.out.println(String.format(Locale.ROOT, "  %-6s %-8s 文件数=%-4s 占比=%-6s %s",
                    k[1], cn, k[2], k[4], k[0]));
        }
    }
}
