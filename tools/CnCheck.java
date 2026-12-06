import xq.*;

public class CnCheck {
    static int bad = 0;

    static void t(String label, String fen, int from, int to, String want) {
        Position p = new Position(fen);
        int m = (from << 8) | to;
        String got = Notation.INSTANCE.move(p, m);
        boolean ok = got.equals(want);
        if (!ok) bad++;
        System.out.println((ok ? "OK   " : "BAD  ") + label + "  " + Notation.INSTANCE.ucci(m) + " -> " + got + "   期望: " + want);
    }

    public static void main(String[] a) {
        String open = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
        t("红中炮", open, 70, 67, "炮二平五");
        t("黑起马", open, 7, 24, "马8进7");
        t("红挺兵", open, 60, 51, "兵三进一");
        t("红平炮", open, 7 * 9 + 1, 7 * 9 + 4, "炮八平五");
        String twoR = "4k4/9/9/9/9/8R/9/9/8R/4K4 w - - 0 1";
        t("前车", twoR, 53, 44, "前车进一");
        t("后车", twoR, 80, 71, "后车进一");
        String blk = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR b - - 0 1";
        t("黑平炮", blk, 2 * 9 + 1, 2 * 9 + 4, "炮2平5");
        t("黑挺卒", blk, 3 * 9 + 6, 4 * 9 + 6, "卒7进1");
        t("黑马退", blk, 0 * 9 + 7, 2 * 9 + 6, "马8进7");
        String adv = "4k4/9/9/9/9/9/9/4B4/9/4K4 w - - 0 1";
        t("相飞", adv, 7 * 9 + 4, 5 * 9 + 2, "相五进七");
        System.out.println("BAD_COUNT=" + bad);
    }
}
