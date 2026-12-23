import xq.vision.jj.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * 回归：单帧动画误读不得污染之后的独立读屏。
 * 用法：FreshReadCheck <动画误读帧> <清晰残局帧> <jj_templates.bin> <TLx,TLy,...,BLy>
 */
public class FreshReadCheck {
  static int[] pixels(File f) throws Exception {
    BufferedImage im = ImageIO.read(f);
    if (im == null) throw new IllegalArgumentException("不能解码 " + f);
    int w = im.getWidth(), h = im.getHeight();
    int[] argb = im.getRGB(0, 0, w, h, null, 0, w);
    // 与 Android Bitmap.getPixels / FrameReplay 一致：每格是 ARGB。
    return argb;
  }
  public static void main(String[] args) throws Exception {
    File poisonFile = new File(args[0]), cleanFile = new File(args[1]), tpl = new File(args[2]);
    String[] cs = args[3].split(",");
    float[] corners = new float[8];
    for (int i = 0; i < 8; i++) corners[i] = Float.parseFloat(cs[i]);
    int[] poison = pixels(poisonFile), clean = pixels(cleanFile);
    JjEngine oldEngine = new JjEngine();
    oldEngine.attachLearnedTemplates(tpl);
    oldEngine.setCorners(corners);
    oldEngine.reset(null);
    JjProcess first = oldEngine.process(clean, 1240, 2772, false, 1000L, true);
    JjProcess dirty = oldEngine.process(poison, 1240, 2772, false, 2000L, true);
    JjProcess after = oldEngine.process(clean, 1240, 2772, false, 3000L, true);
    boolean poisoned = !String.valueOf(after.getEngineFen()).equals(String.valueOf(first.getEngineFen()));
    System.out.println("旧路径 清晰初读=" + first.getEngineFen());
    System.out.println("旧路径 动画后=" + dirty.getEngineFen() + " recognized=" + dirty.getRecognized());
    System.out.println("旧路径 再读清晰=" + after.getEngineFen() + " recognized=" + after.getRecognized() + " 被污染=" + poisoned);

    JjEngine baseline = new JjEngine();
    baseline.attachLearnedTemplates(tpl);
    baseline.setCorners(corners);
    String expected = baseline.processFresh(clean, 1240, 2772, false, 3500L, true).getEngineFen();
    JjEngine fresh = new JjEngine();
    fresh.attachLearnedTemplates(tpl);
    fresh.setCorners(corners);
    JjProcess a = fresh.processFresh(poison, 1240, 2772, false, 4000L, true);
    JjProcess b = fresh.processFresh(clean, 1240, 2772, false, 5000L, true);
    System.out.println("隔离路径 动画=" + a.getEngineFen() + " recognized=" + a.getRecognized());
    System.out.println("隔离路径 清晰=" + b.getEngineFen() + " recognized=" + b.getRecognized());
    String fen = b.getEngineFen() == null ? "" : b.getEngineFen();
    if (!poisoned || !b.getRecognized() || !fen.equals(expected)) {
      throw new AssertionError("对照失败: 旧路径污染=" + poisoned + " 独立读屏=" + fen + " 期望=" + expected);
    }
    System.out.println("FreshReadCheck PASS：旧路径读同一清晰帧被动画帧带偏；独立读屏与无污染基线逐字相同");
  }
}
