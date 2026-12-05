import xq.*;
public class Eng {
  public static void main(String[] a) throws Exception {
    Position p = new Position(a[0]);
    p.setSide(Integer.parseInt(a[1]));
    Engine e = new Engine(p, 16);
    Engine.Result r = e.think(64, Long.parseLong(a[2]));
    System.out.println("move=" + Notation.INSTANCE.ucci(r.getMove()) + " depth=" + r.getDepth()
      + " nodes=" + r.getNodes() + " ms=" + r.getTimeMs() + " score=" + r.getScore());
  }
}
