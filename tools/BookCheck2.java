import xq.Engine;
import xq.Notation;
import xq.Position;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 抽查开局库里的着法是不是臭棋。
 * 每个局面跑两次自研引擎搜索：一次拿「引擎自己认为最好的着法 + 分数」，
 * 一次把库里的着法走出去、再让对手应一步，拿它的分数。
 * 差值 = 引擎最好分 - 库里那步分（都是轮走方视角）。
 */
public class BookCheck2 {

    static PrintStream out;

    public static void main(String[] args) throws Exception {
        String book = args.length > 0 ? args[0] : "tools/poscache-book.txt";
        int head = args.length > 1 ? Integer.parseInt(args[1]) : 40;
        int step = args.length > 2 ? Integer.parseInt(args[2]) : 500;
        int depth = args.length > 3 ? Integer.parseInt(args[3]) : 6;
        long tms = args.length > 4 ? Long.parseLong(args[4]) : 500L;

        out = new PrintStream(new FileOutputStream("tools/bookcheck-out.txt"), true, "UTF-8");
        PrintStream orig = System.out;
        System.setOut(out);

        List<String> lines = Files.readAllLines(Paths.get(book), StandardCharsets.UTF_8);
        List<String> sample = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (i < head || (i >= head && (i - head) % step == 0)) sample.add(lines.get(i));
        }

        System.out.println("==== 开局库着法抽查 ====");
        System.out.println("文件: " + book + "  总行数: " + lines.size());
        System.out.println("抽样: " + sample.size() + " 个局面（前 " + head + " 行全取 + 之后每隔 " + step + " 行取 1 行）");
        System.out.println("引擎: 自研 Alpha-Beta，depth=" + depth + " 单次限时 " + tms + "ms");
        System.out.println();

        int illegal = 0, parseFail = 0;
        int[] buckets = new int[5];           // >300 / 200-300 / 100-200 / 50-100 / <50
        String[] bucketName = {">300", "200~300", "100~200", "50~100", "<50"};
        List<String> bad = new ArrayList<>();
        long t0 = System.currentTimeMillis();
        int done = 0;

        for (String ln : sample) {
            String[] t = ln.split("\\|", -1);
            if (t.length < 6) { parseFail++; continue; }
            String key = t[0], ucci = t[1];
            int sp = key.lastIndexOf(' ');
            if (sp < 0) { parseFail++; continue; }
            String board = key.substring(0, sp);
            String side = key.substring(sp + 1).trim();
            String fen = board + " " + side + " - - 0 1";

            Position pos;
            try { pos = new Position(fen); } catch (Throwable e) { parseFail++; continue; }

            int bm;
            try { bm = Notation.INSTANCE.parseUcci(pos, ucci); } catch (Throwable e) { parseFail++; continue; }
            int[] buf = new int[192];
            int n = pos.generateLegal(buf);
            boolean legal = false;
            for (int i = 0; i < n; i++) if (buf[i] == bm) { legal = true; break; }
            if (!legal) { illegal++; System.out.println("不合法: " + key + " -> " + ucci); continue; }

            // ① 引擎自己觉得最好的是多少
            int bestScore;
            String bestUcci;
            try {
                Engine e1 = new Engine(pos, 16);
                Engine.Result r1 = e1.think(depth, tms);
                bestScore = r1.getScore();
                bestUcci = Notation.INSTANCE.ucci(r1.getMove());
            } catch (Throwable e) { parseFail++; continue; }

            // ② 把库里的着法走出去，让对手应一手
            int bookScore;
            try {
                pos.doMove(bm);
                Engine e2 = new Engine(pos, 16);
                Engine.Result r2 = e2.think(depth, tms);
                bookScore = -r2.getScore();
            } catch (Throwable e) { parseFail++; continue; }

            int diff = bestScore - bookScore;
            int b = diff > 300 ? 0 : diff > 200 ? 1 : diff > 100 ? 2 : diff > 50 ? 3 : 4;
            buckets[b]++;
            if (diff > 300) {
                bad.add(String.format("%-72s %s  库=%+d 最好=%+d (%s) 差=%d",
                        key, ucci, bookScore, bestScore, bestUcci, diff));
            }
            done++;
            if (done % 20 == 0) {
                System.out.printf("  ... 已处理 %d/%d  用时 %ds%n", done, sample.size(),
                        (System.currentTimeMillis() - t0) / 1000);
                System.out.flush();
            }
        }

        System.out.println();
        System.out.println("==== 统计 ====");
        System.out.println("抽查局面数        : " + sample.size());
        System.out.println("库里那步不合法    : " + illegal);
        System.out.println("解析失败          : " + parseFail);
        System.out.println();
        System.out.println("「引擎最好分 - 库里那步分」分布（越大说明库里那步越差）：");
        for (int i = 0; i < 5; i++) {
            System.out.printf("  %-10s %4d  (%.1f%%)%n", bucketName[i], buckets[i],
                    100.0 * buckets[i] / Math.max(1, done));
        }
        System.out.println();
        System.out.println("差值 >300 的共 " + bad.size() + " 条，前 15 条：");
        for (int i = 0; i < Math.min(15, bad.size()); i++) System.out.println("  " + bad.get(i));
        System.out.println();
        System.out.printf("总用时 %ds%n", (System.currentTimeMillis() - t0) / 1000);
        out.flush();
        System.setOut(orig);
    }
}
