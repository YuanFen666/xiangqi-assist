import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * 从一张「已知局面」的手机截图里裁出模板，写成 BoardVision 认识的 XQT1 二进制。
 * 是 vision/export_jj.py 的 Java 版（本机 python 没有 numpy/PIL，装不了）。
 *
 * 用法：java MakeTpl <截图> <x0> <dx> <y0> <dy> <FEN> <输出.bin>
 * 网格参数由 `java -cp ... xq.pc.VisionMainKt <截图> <模板.bin>` 打出来的「网格 x0= dx= y0= dy=」给出。
 *
 * 采样必须和 BoardVision.scan / feature 完全一致，否则模板和运行时特征不在一个尺度上：
 *   圆心：先 ±12 步长 2 找圆盘均值最大的点，再 ±3 步长 1 细化
 *   特征：以圆心为中心、半宽 half=0.40*min(dx,dy) 的方框，双线性采样 48×48，
 *         灰度与 R-B 两路各自 z 归一化后拼接。
 */
public class MakeTpl {
    static final int TPL = 48;

    public static void main(String[] a) throws Exception {
        if (a.length < 7) {
            System.out.println("用法: MakeTpl <截图> <x0> <dx> <y0> <dy> <FEN> <输出.bin>");
            return;
        }
        BufferedImage im = ImageIO.read(new File(a[0]));
        int w = im.getWidth(), h = im.getHeight();
        double x0 = Double.parseDouble(a[1]), dx = Double.parseDouble(a[2]);
        double y0 = Double.parseDouble(a[3]), dy = Double.parseDouble(a[4]);
        String fen = a[5];
        String out = a[6];

        float[] g = new float[w * h];
        float[] rb = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = im.getRGB(x, y);
                int r = (c >> 16) & 0xFF, gg = (c >> 8) & 0xFF, b = c & 0xFF;
                g[y * w + x] = (float) (0.299 * r + 0.587 * gg + 0.114 * b);
                rb[y * w + x] = r - b;
            }
        }

        double R = 0.40 * Math.min(dx, dy);
        int rad = (int) R;

        // FEN → (file, rank) → 字母
        List<int[]> cells = new ArrayList<>();
        List<Character> pieces = new ArrayList<>();
        String[] rows = fen.split(" ")[0].split("/");
        for (int rank = 0; rank < rows.length; rank++) {
            int f = 0;
            for (char ch : rows[rank].toCharArray()) {
                if (ch >= '1' && ch <= '9') { f += ch - '0'; }
                else { cells.add(new int[]{f, rank}); pieces.add(ch); f++; }
            }
        }

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int n = 0;
        for (int i = 0; i < cells.size(); i++) {
            int file = cells.get(i)[0], rank = cells.get(i)[1];
            char piece = pieces.get(i);
            int cx = (int) Math.round(x0 + file * dx);
            int cy = (int) Math.round(y0 + rank * dy);

            double bestV = -1; int bx = cx, by = cy;
            for (int oy = -12; oy <= 12; oy += 2) for (int ox = -12; ox <= 12; ox += 2) {
                int px = clamp(cx + ox, rad, w - rad - 1), py = clamp(cy + oy, rad, h - rad - 1);
                double v = discMean(g, w, px, py, R);
                if (v > bestV) { bestV = v; bx = px; by = py; }
            }
            double fineV = -1; int fx = bx, fy = by;
            for (int oy = -3; oy <= 3; oy++) for (int ox = -3; ox <= 3; ox++) {
                int px = clamp(bx + ox, rad, w - rad - 1), py = clamp(by + oy, rad, h - rad - 1);
                double v = discMean(g, w, px, py, R);
                if (v > fineV) { fineV = v; fx = px; fy = py; }
            }

            float[] vg = zNorm(sampleSquare(g, w, h, fx, fy, R));
            float[] vr = zNorm(sampleSquare(rb, w, h, fx, fy, R));
            ByteBuffer bb = ByteBuffer.allocate(4 + (vg.length + vr.length) * 4).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(piece);
            for (float v : vg) bb.putFloat(v);
            for (float v : vr) bb.putFloat(v);
            body.write(bb.array());
            n++;
            System.out.printf("  (%d,%d) %c @ %d,%d%n", file, rank, piece, fx, fy);
        }

        ByteBuffer head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        head.put("XQT1".getBytes("US-ASCII"));
        head.putInt(n);
        try (FileOutputStream fo = new FileOutputStream(out)) {
            fo.write(head.array());
            fo.write(body.toByteArray());
        }
        System.out.println(n + " 个模板 -> " + out);
    }

    static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    static double discMean(float[] g, int w, int cx, int cy, double R) {
        int r = (int) R;
        double s = 0; int n = 0;
        for (int dy = -r; dy <= r; dy++) for (int dx = -r; dx <= r; dx++) {
            if (dx * dx + dy * dy > R * R) continue;
            s += g[(cy + dy) * w + (cx + dx)]; n++;
        }
        return n == 0 ? -1 : s / n;
    }

    static float[] sampleSquare(float[] src, int w, int h, int cx, int cy, double half) {
        float[] out = new float[TPL * TPL];
        for (int ty = 0; ty < TPL; ty++) {
            double sy = cy - half + (ty + 0.5) * (2 * half) / TPL;
            for (int tx = 0; tx < TPL; tx++) {
                double sx = cx - half + (tx + 0.5) * (2 * half) / TPL;
                out[ty * TPL + tx] = bilinear(src, w, h, sx, sy);
            }
        }
        return out;
    }

    static float bilinear(float[] src, int w, int h, double x, double y) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        double fx = x - x0, fy = y - y0;
        int x1 = clamp(x0 + 1, 0, w - 1), y1 = clamp(y0 + 1, 0, h - 1);
        x0 = clamp(x0, 0, w - 1); y0 = clamp(y0, 0, h - 1);
        double v00 = src[y0 * w + x0], v10 = src[y0 * w + x1];
        double v01 = src[y1 * w + x0], v11 = src[y1 * w + x1];
        double a = v00 + (v10 - v00) * fx;
        double b = v01 + (v11 - v01) * fx;
        return (float) (a + (b - a) * fy);
    }

    static float[] zNorm(float[] v) {
        double m = 0;
        for (float x : v) m += x;
        m /= v.length;
        double s = 0;
        for (float x : v) s += (x - m) * (x - m);
        s = Math.sqrt(s / v.length);
        if (s < 1e-6) s = 1;
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) out[i] = (float) ((v[i] - m) / s);
        return out;
    }
}
