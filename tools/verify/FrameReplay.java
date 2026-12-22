import xq.*;
import xq.vision.jj.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * 对诊断包里的无损 PNG 做离线逐像素复算（不连手机、不重新拟合棋盘）。
 *
 * 用法：FrameReplay <frame.png> [--templates <bin>] [--corners <calibration.txt|8个浮点数|auto>]
 *                     [--require-recognized] [--expect-fen <开局部分或完整FEN>]
 *
 * 不给 --templates 时，会从图片目录向上最多两层找 config/jj_templates.bin；
 * 不给 --corners 时，会找 calibration.txt，找不到才自动定位四角。
 * 注意：模板与四角都会影响分类，复现手机当时结果必须同时带入诊断包里的这两份材料。
 */
public class FrameReplay {
  static final String[] PC = {"", "K", "A", "B", "N", "R", "C", "P", "k", "a", "b", "n", "r", "c", "p"};

  static String row(int[] codes, int r) {
    StringBuilder sb = new StringBuilder();
    for (int c = 0; c < 9; c++) {
      int v = codes[r * 9 + c];
      sb.append(v >= 1 && v <= 14 ? PC[v] : ".");
    }
    return sb.toString();
  }

  static String board(int[] codes) {
    StringBuilder sb = new StringBuilder();
    for (int r = 0; r < 10; r++) {
      if (r > 0) sb.append('/');
      sb.append(row(codes, r));
    }
    return sb.toString();
  }

  static float[] parseCorners(String text) throws Exception {
    String v = text.trim();
    Matcher m = Pattern.compile("(?m)^corners=(.*)$").matcher(v);
    if (m.find()) v = m.group(1).trim();
    if (v.isEmpty() || v.equals("auto")) return null;
    String[] parts = v.split(",");
    if (parts.length != 8) throw new IllegalArgumentException("四角必须是 8 个数：TL,TR,BR,BL 的 x,y");
    float[] out = new float[8];
    for (int k = 0; k < 8; k++) out[k] = Float.parseFloat(parts[k].trim());
    return out;
  }

  static File findUp(File start, String... rels) {
    File d = start.getAbsoluteFile().getParentFile();
    for (int up = 0; up < 3 && d != null; up++, d = d.getParentFile()) {
      for (String rel : rels) {
        File f = new File(d, rel);
        if (f.isFile()) return f;
      }
    }
    return null;
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 1) {
      System.err.println("用法: FrameReplay <frame.png> [--templates bin] [--corners calibration.txt|8floats|auto] [--require-recognized] [--expect-fen FEN]");
      System.exit(2);
    }
    File png = new File(args[0]);
    String tplArg = null, cornersArg = null, expectFen = null;
    boolean require = false, forceAuto = false;
    for (int k = 1; k < args.length; k++) {
      switch (args[k]) {
        case "--templates": tplArg = args[++k]; break;
        case "--corners": cornersArg = args[++k]; break;
        case "--require-recognized": require = true; break;
        case "--expect-fen": expectFen = args[++k]; require = true; break;
        case "--auto-corners": forceAuto = true; break;
        default: throw new IllegalArgumentException("未知参数: " + args[k]);
      }
    }
    BufferedImage im = ImageIO.read(png);
    if (im == null) throw new IllegalArgumentException("不是可解码图片: " + png);
    int w = im.getWidth(), h = im.getHeight();
    int[] px = im.getRGB(0, 0, w, h, null, 0, w);
    JjAutoGridResult g = JjAutoGrid.INSTANCE.detect(px, w, h);
    System.out.println("FILE " + png.getName() + " " + w + "x" + h + " grid.ok=" + g.getOk()
        + " reason=" + g.getReason() + " x0=" + g.getX0() + " dx=" + g.getDx()
        + " y0=" + g.getY0() + " dy=" + g.getDy() + " col=" + g.getColHits() + " row=" + g.getRowHits());

    File tpl = null;
    String tplSource = "none";
    if (tplArg != null) {
      tpl = new File(tplArg);
      tplSource = "arg:" + tplArg;
      if (!tpl.isFile()) throw new IllegalArgumentException("模板文件不存在: " + tplArg);
    } else {
      tpl = findUp(png, "config/jj_templates.bin", "jj_templates.bin");
      if (tpl != null) tplSource = "bundle:" + tpl.getPath();
    }

    float[] corners;
    String cornerSource;
    if (forceAuto) {
      corners = null;
      cornerSource = "forced-auto";
    } else if (cornersArg != null) {
      if (cornersArg.equals("auto")) {
        corners = null;
        cornerSource = "arg:auto";
      } else {
        String txt = new File(cornersArg).isFile()
            ? new String(Files.readAllBytes(new File(cornersArg).toPath()), StandardCharsets.UTF_8) : cornersArg;
        corners = parseCorners(txt);
        cornerSource = corners == null ? "arg:auto" : "arg:" + cornersArg;
      }
    } else {
      File cal = findUp(png, "calibration.txt");
      if (cal != null) {
        corners = parseCorners(new String(Files.readAllBytes(cal.toPath()), StandardCharsets.UTF_8));
        cornerSource = corners == null ? "calibration-auto:" + cal.getPath() : "bundle:" + cal.getPath();
      } else {
        corners = null;
        cornerSource = "no-calibration";
      }
    }
    if (corners == null) {
      if (!g.getOk()) throw new IllegalStateException("诊断包没有四角且自动定位失败: " + g.getReason());
      corners = g.corners();
      cornerSource += "->auto-grid";
    }
    System.out.println("corners=" + Arrays.toString(corners) + " source=" + cornerSource);

    JjRecognizer rec = new JjRecognizer(corners, true);
    int learned = 0;
    if (tpl != null) learned = rec.loadLearned(tpl);
    System.out.println("templates.source=" + tplSource + " loaded=" + learned + " templateCount=" + rec.getTemplateCount());
    JjSample[] st = rec.sampleAll(px, w, h, true);
    JjClassifyResult cls = rec.classify(st);
    System.out.println("codes=" + board(cls.getCodes()));
    System.out.println("grid =" + board(cls.getGrid()));
    System.out.println("tplFail=" + cls.getTplFail() + " repaired=" + cls.getRepaired()
        + " repairedSq=" + Arrays.toString(cls.getRepairedSquares()) + " hidden=" + cls.getHiddenCount());

    JjEngine en = new JjEngine();
    if (tpl != null) en.attachLearnedTemplates(tpl);
    en.setCorners(corners);
    en.reset(null);
    JjProcess pr = en.process(px, w, h, false, System.currentTimeMillis(), true);
    System.out.println("engine.fen=" + pr.getFen() + " rec=" + pr.getRecognized() + " stable=" + pr.getStable()
        + " valid=" + pr.getCodesValid() + " settled=" + pr.getCodesSettled()
        + " flipped=" + en.getFlipped() + " mySide=" + en.getMySide());
    System.out.println("engine.dbg=" + pr.getDbg());
    StringBuilder sb = new StringBuilder();
    for (int sq = 0; sq < 90; sq++) {
      int v = cls.getCodes()[sq];
      if (v != 0) sb.append("r" + (sq / 9) + "c" + (sq % 9) + "=" + PC[v]
          + " conf=" + String.format("%.2f", cls.getConf()[sq]) + " ");
    }
    System.out.println(sb);

    if (require && !pr.getRecognized()) {
      System.err.println("REPLAY FAIL: 要求识别成功，但 rec=false");
      System.exit(3);
    }
    String actualFen = pr.getFen() == null ? "" : pr.getFen();
    if (expectFen != null && !actualFen.startsWith(expectFen)) {
      System.err.println("REPLAY FAIL: 期望 FEN 前缀 [" + expectFen + "]，实际 [" + actualFen + "]");
      System.exit(3);
    }
    System.out.println("REPLAY OK");
  }
}
