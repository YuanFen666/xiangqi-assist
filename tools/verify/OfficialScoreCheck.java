import xq.*;

/** 官方评分口径回归：拟合曲线、±9999 封顶、杀棋与浮窗文本。 */
public class OfficialScoreCheck {
  static int errs = 0;
  static void near(int raw, int official) {
    int got = EvalText.INSTANCE.officialScore(raw);
    boolean ok = Math.abs(Math.abs(got) - official) <= 12;
    System.out.println((ok ? "OK " : "FAIL ") + raw + " -> " + got + " (official " + official + ")");
    if (!ok) errs++;
  }
  static void eq(Object a, Object b) {
    if (!a.equals(b)) { System.out.println("FAIL expected [" + b + "] got [" + a + "]"); errs++; }
    else System.out.println("OK " + a);
  }
  public static void main(String[] args) {
    EvalText e = EvalText.INSTANCE;
    int[][] pairs = {{9,9},{49,29},{89,31},{200,76},{218,87},{235,101},{236,92},{249,107},{268,117},{299,124},{577,194},{21,10}};
    for (int[] p : pairs) near(p[0], p[1]);
    for (int[] p : pairs) near(-p[0], p[1]);
    near(12345, 468); near(-12345, 468); near(0, 0);
    eq(e.normalizeScore(10005, null), 9999);
    eq(e.normalizeScore(-10005, null), -9999);
    eq(e.normalizeScore(340, null), 340);
    eq(e.scoreLabel(0, 1), "红优9999分·1步杀");
    eq(e.scoreLabel(-30000, -3), "黑优9999分·3步杀");
    eq(e.panelLine(0, -1, 22, "Pikafish"), "黑优9999分·1步杀　d22Pikafish");
    eq(e.panelLine(235, null, 18, "算分"), "红优99分　d18算分");
    eq(e.panelLine(-577, null, 24, "预测"), "黑优190分　d24预测");
    eq(e.advantageText(21), "红优11分");
    eq(e.advantageText(-236), "黑优99分");
    if (e.winRate(200) <= 50.0) { System.out.println("FAIL winRate still uses raw cp"); errs++; }
    System.out.println(errs == 0 ? "ALL PASS" : ("FAILURES " + errs));
    if (errs != 0) System.exit(1);
  }
}
