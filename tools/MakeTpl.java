import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 从一张「已知局面」的手机截图里裁出模板，写成 BoardVision 认识的 XQT1 二进制。
 *
 * 用法：java MakeTpl <截图> <位置文件> <FEN> <输出.bin>
 *
 * 位置文件来自 `VisionMain <截图> x dump`：每行 `file rank cx cy`，另有一行 `# <子数> <dx> <dy>`。
 * 圆心直接用识别时的定位结果 —— 这个工具不再自己猜位置。
 *
 * 为什么不让它自己猜：以前这里用「方框均值 ±32 + 圆盘均值 ±3」重新找一遍圆心，
 * 判据是亮度。可新皮肤（青石板 + 木质圆棋）的亮度和盘面完全分不开
 * （盘 142~174 / 子 148~174），判据基本是噪声 —— 实测把 (7,2) 的红炮定到 982,1033，
 * 真实是 1023,1062，偏了 41px，模板自然对不上。现在 BoardVision 用「棋子度图」定位，
 * 两套皮肤都准，直接把结果拿过来最省事也不会不一致。
 *
 * 采样必须和 BoardVision.feature 完全一致，否则模板和运行时特征不在一个尺度上：
 *   特征：以圆心为中心、半宽 half=0.40*min(dx,dy) 的方框，双线性采样 48×48，
 *         灰度与 R-B 两路各自 z 归一化后拼接。
 */
public class MakeTpl {
    static final int TPL = 48;

    public static void main(String[] a) throws Exception {
        if (a.length < 4) {
            System.out.println("用法: MakeTpl <截图> <位置文件> <FEN> <输出.bin>");
            return;
        }
        BufferedImage im = ImageIO.read(new File(a[0]));
        int w = im.getWidth(), h = im.getHeight();
        String fen = a[2];
        String out = a[3];

        // 位置文件：# 行给网格间距，其余行给每颗子的圆心
        double dx = 0, dy = 0;
        List<int[]> pos = new ArrayList<>();
        for (String ln : Files.readAllLines(Paths.get(a[1]))) {
            ln = ln.trim();
            if (ln.isEmpty()) continue;
            if (ln.startsWith("#")) {
                String[] t = ln.substring(1).trim().split("\\s+");
                if (t.length >= 3) { dx = Double.parseDouble(t[1]); dy = Double.parseDouble(t[2]); }
                continue;
            }
            String[] t = ln.split("\\s+");
            if (t.length < 4) continue;
            pos.add(new int[]{Integer.parseInt(t[0]), Integer.parseInt(t[1]),
                              Integer.parseInt(t[2]), Integer.parseInt(t[3])});
        }
        if (dx <= 0 || dy <= 0) { System.out.println("位置文件里没有 # <子数> <dx> <dy> 这一行"); return; }

        float[] g = new float[w * h];
        float[] rb = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = im.getRGB(x, y);
                int r = (c >> 16) & 0xFF, gg = (c >> 8) & 0xFF, b = c & 0xFF;
                g[y * w + x] = (float) (0.299 * r + 0.587 * gg + 0.114 * b);
                // 与 BoardVision.read() 的 rb 完全一致：R-B，夹在 ±120
                int v = r - b;
                rb[y * w + x] = (float) (v < -120 ? -120 : (v > 120 ? 120 : v));
            }
        }

        double R = 0.40 * Math.min(dx, dy);

        // FEN → (file, rank) → 字母
        char[][] board = new char[10][9];
        for (char[] row : board) java.util.Arrays.fill(row, ' ');
        String[] rows = fen.split(" ")[0].split("/");
        for (int rank = 0; rank < rows.length && rank < 10; rank++) {
            int f = 0;
            for (char ch : rows[rank].toCharArray()) {
                if (ch >= '1' && ch <= '9') { f += ch - '0'; }
                else { if (f < 9) board[rank][f] = ch; f++; }
            }
        }

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int n = 0, miss = 0;
        for (int[] p : pos) {
            int file = p[0], rank = p[1], cx = p[2], cy = p[3];
            char piece = board[rank][file];
            if (piece == ' ') {
                System.out.printf("  !! 定位到 (%d,%d) @ %d,%d 但 FEN 这一格是空的 —— 跳过%n", file, rank, cx, cy);
                miss++;
                continue;
            }
            float[] vg = zNorm(sampleSquare(g, w, h, cx, cy, R));
            float[] vr = zNorm(sampleSquare(rb, w, h, cx, cy, R));
            ByteBuffer bb = ByteBuffer.allocate(4 + (vg.length + vr.length) * 4).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(piece);
            for (float v : vg) bb.putFloat(v);
            for (float v : vr) bb.putFloat(v);
            body.write(bb.array());
            n++;
            System.out.printf("  (%d,%d) %c @ %d,%d%n", file, rank, piece, cx, cy);
        }

        // 反过来查：FEN 里有子但没定位到的
        for (int rank = 0; rank < 10; rank++) for (int file = 0; file < 9; file++) {
            if (board[rank][file] == ' ') continue;
            boolean found = false;
            for (int[] p : pos) if (p[0] == file && p[1] == rank) { found = true; break; }
            if (!found) {
                System.out.printf("  !! FEN 里 (%d,%d)=%c 没被定位到%n", file, rank, board[rank][file]);
                miss++;
            }
        }

        ByteBuffer head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        head.put("XQT1".getBytes("US-ASCII"));
        head.putInt(n);
        try (FileOutputStream fo = new FileOutputStream(out)) {
            fo.write(head.array());
            fo.write(body.toByteArray());
        }
        System.out.println(n + " 个模板 -> " + out + (miss > 0 ? "  （" + miss + " 处对不上）" : "  （全部对得上）"));
    }

    static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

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
        float v00 = src[y0 * w + x0], v10 = src[y0 * w + x1];
        float v01 = src[y1 * w + x0], v11 = src[y1 * w + x1];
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
