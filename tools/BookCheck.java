import xq.Engine;
import xq.Notation;
import xq.Position;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 抽查开局库着法是不是臭棋。
 *
 * 输入：tools/poscache-book.txt，每行 key|ucci|depth|cp|mate|pv
 *   key = 盘面FEN(空格前那一段) + " " + 轮到谁("w"/"b")
 *
 * 抽样：前 30 行全取；第 31 行到末尾每隔 350 行取 1 行（31、381、731…）。
 *
 * 每个局面：new Position(key) 重建 → new Engine(pos, 18).rootAll(5) 给全部根着法打分，
 * 找出库里那步 ucci 的分数和最高分，差值 = 最高分 - 库里那步分数。
 *
 * 只读开局库文件，不改仓库任何已有文件；结果同时落盘 tools/bookcheck-out.txt。
 */
public class BookCheck {

    static final String BOOK = "tools/poscache-book.txt";
    static final String OUT = "tools/bookcheck-out.txt";
    static final int DEPTH = 5;

    static PrintStream out;
    static PrintStream fileOut;

    static void p(String s) {
        System.out.println(s);
        if (fileOut != null) fileOut.println(s);
    }

    /** 一条差值 >300 的记录 */
    static class Bad {
        String key, ucci, bestUcci;
        int libScore, maxScore, diff;
    }

    public static void main(String[] args) throws Exception {
        List<String> lines = Files.readAllLines(Paths.get(BOOK), StandardCharsets.UTF_8);

        // ---- 抽样 ----
        List<String> sample = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            int lineNo = i + 1;
            String ln = lines.get(i);
            if (ln.trim().isEmpty()) continue;
            if (lineNo <= 30) sample.add(ln);
            else if ((lineNo - 31) % 350 == 0) sample.add(ln);
        }

        fileOut = new PrintStream(new FileOutputStream(OUT), true, "UTF-8");

        p("==== 开局库着法抽查 ====");
        p("文件: " + BOOK + "  总行数: " + lines.size());
        p("抽样: " + sample.size() + " 个局面（前 30 行全取 + 第 31 行起每隔 350 行取 1 行）");
        p("搜索深度: rootAll(" + DEPTH + ")");
        p("");

        int notFound = 0, errors = 0;
        int gt300 = 0, b200_300 = 0, b100_200 = 0, b50_100 = 0, lt50 = 0;
        List<Bad> bads = new ArrayList<>();

        long t0 = System.currentTimeMillis();
        int idx = 0;
        for (String ln : sample) {
            idx++;
            String[] f = ln.split("\\|", -1);
            if (f.length < 2) { errors++; continue; }
            String key = f[0];
            String ucci = f[1].trim();
            try {
                Position pos = new Position(key);
                Engine eng = new Engine(pos, 18);
                List<kotlin.Pair<Integer, Integer>> all = eng.rootAll(DEPTH);
                int want = Notation.INSTANCE.parseUcci(pos, ucci);

                int libScore = Integer.MIN_VALUE;
                int maxScore = Integer.MIN_VALUE;
                int bestMove = 0;
                boolean found = false;
                for (kotlin.Pair<Integer, Integer> pr : all) {
                    int m = pr.getFirst();
                    int s = pr.getSecond();
                    if (s > maxScore) { maxScore = s; bestMove = m; }
                    if (m == want) { libScore = s; found = true; }
                }

                if (!found) {
                    notFound++;
                    continue;
                }
                int diff = maxScore - libScore;
                if (diff > 300) { gt300++; Bad b = new Bad(); b.key = key; b.ucci = ucci;
                    b.libScore = libScore; b.maxScore = maxScore; b.diff = diff;
                    b.bestUcci = Notation.INSTANCE.ucci(bestMove); bads.add(b); }
                else if (diff >= 200) b200_300++;
                else if (diff >= 100) b100_200++;
                else if (diff >= 50) b50_100++;
                else lt50++;

                if (idx % 20 == 0) {
                    p("  ... 已处理 " + idx + "/" + sample.size() + "  用时 "
                            + ((System.currentTimeMillis() - t0) / 1000) + "s");
                }
            } catch (Throwable t) {
                errors++;
                p("  [异常] " + key + " | " + ucci + " -> " + t);
            }
        }

        p("");
        p("==== 统计 ====");
        p("抽样局面数: " + sample.size());
        p("库里那步在 rootAll 里找不到（不合法）: " + notFound);
        p("异常（无法处理）: " + errors);
        p("差值(最高分 - 库里那步分数) 分布:");
        p("  >300     : " + gt300);
        p("  200~300  : " + b200_300);
        p("  100~200  : " + b100_200);
        p("  50~100   : " + b50_100);
        p("  <50      : " + lt50);
        p("");

        bads.sort((a, b) -> Integer.compare(b.diff, a.diff));
        p("==== 差值 >300 的前 5 条 ====");
        int show = Math.min(5, bads.size());
        if (show == 0) p("（无）");
        for (int i = 0; i < show; i++) {
            Bad b = bads.get(i);
            p("#" + (i + 1) + "  差值=" + b.diff);
            p("    key      : " + b.key);
            p("    库里着法 : " + b.ucci + "  分数=" + b.libScore);
            p("    最高分   : " + b.maxScore + "  着法=" + b.bestUcci);
        }

        p("");
        p("==== 结论 ====");
        int ok = sample.size() - notFound - errors;
        p("有效打分数: " + ok);
        if (ok > 0) {
            p("差值>300（明显臭棋）占比: " + gt300 + "/" + ok
                    + " = " + String.format("%.2f%%", 100.0 * gt300 / ok));
            p("差值>=100 占比: " + (gt300 + b200_300 + b100_200) + "/" + ok
                    + " = " + String.format("%.2f%%", 100.0 * (gt300 + b200_300 + b100_200) / ok));
        }
        p("总用时: " + ((System.currentTimeMillis() - t0) / 1000) + "s");

        fileOut.flush();
        fileOut.close();
    }
}
