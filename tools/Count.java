import xq.*;
public class Count {
  static int[] buf = new int[192];
  public static void main(String[] a) throws Exception {
    Position p = new Position(a[0]);
    for (int side = 0; side < 2; side++) {
      p.setSide(side);
      int n = p.generateLegal(buf);
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < n; i++) sb.append(Notation.INSTANCE.ucci(buf[i])).append(' ');
      System.out.println("side=" + side + " legal=" + n + " check=" + p.inCheck(side) + " : " + sb);
    }
  }
}
