import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

public class Prof {
    public static void main(String[] a) throws Exception {
        BufferedImage bi = ImageIO.read(new File(a[0]));
        int w = bi.getWidth(), h = bi.getHeight();
        int[] argb = bi.getRGB(0, 0, w, h, null, 0, w);
        int cx = Integer.parseInt(a[1]), cy = Integer.parseInt(a[2]);
        double r = Double.parseDouble(a[3]);
        for (double k = 1.0; k <= 2.1; k += 0.15) {
            double r0 = r * k, r1 = r * (k + 0.12);
            long R = 0, G = 0, B = 0, n = 0, gray = 0, red = 0;
            for (double rad = r0; rad <= r1; rad += 1.5) {
                for (int ang = 0; ang < 360; ang += 3) {
                    int x = (int) (cx + rad * Math.cos(Math.toRadians(ang)));
                    int y = (int) (cy + rad * Math.sin(Math.toRadians(ang)));
                    if (x < 0 || y < 0 || x >= w || y >= h) continue;
                    int c = argb[y * w + x];
                    int cr = (c >> 16) & 0xFF, cg = (c >> 8) & 0xFF, cb = c & 0xFF;
                    int mx = Math.max(cr, Math.max(cg, cb)), mn = Math.min(cr, Math.min(cg, cb));
                    R += cr; G += cg; B += cb; n++;
                    if (mn >= 100 && mx - mn <= 50) gray++;
                    if (cr - cb >= 60 && cr >= 120) red++;
                }
            }
            if (n == 0) continue;
            System.out.printf("r=%.2f  RGB=(%3d,%3d,%3d)  gray=%3d%%  red=%3d%%%n",
                    k, R / n, G / n, B / n, gray * 100 / n, red * 100 / n);
        }
    }
}
