import xq.*;
public class Count2 {
  public static void main(String[] a) throws Exception {
    Position p = new Position(a[0]);
    p.setSide(Integer.parseInt(a[1]));
    int[] buf = new int[192];
    int n = p.generateMoves(buf);
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < n; i++) sb.append(Notation.INSTANCE.ucci(buf[i])).append(' ');
    System.out.println("pseudo=" + n + " : " + sb);
    // 逐个试：走完之后是否还将军
    for (int i = 0; i < n; i++) {
      int cap = p.doMove(buf[i]);
      boolean chk = p.inCheck(1 - p.getSide());
      p.undoMove(buf[i], cap);
      System.out.println("  " + Notation.INSTANCE.ucci(buf[i]) + " leavesCheck=" + chk);
    }
  }
}
