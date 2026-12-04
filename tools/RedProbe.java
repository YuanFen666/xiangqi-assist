import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Locale;

/** 量每个交叉点圆盘内暗像素的 R-B 均值，用来给「红/黑」定阈值。 */
public class RedProbe {
    public static void main(String[] a) throws Exception {
        BufferedImage im = ImageIO.read(new File(a[0]));
        int w = im.getWidth(), h = im.getHeight();
        double x0 = Double.parseDouble(a[1]), dx = Double.parseDouble(a[2]);
        double y0 = Double.parseDouble(a[3]), dy = Double.parseDouble(a[4]);
        double R = 0.40 * Math.min(dx, dy);
        int r = (int) R;
        for (int rank = 0; rank < 10; rank++) {
            StringBuilder sb = new StringBuilder("rank" + rank + ": ");
            for (int file = 0; file < 9; file++) {
                int cx = (int) Math.round(x0 + file * dx);
                int cy = (int) Math.round(y0 + rank * dy);
                double sum = 0; int n = 0, dark = 0;
                for (int yy = -r; yy <= r; yy++) for (int xx = -r; xx <= r; xx++) {
                    if (xx * xx + yy * yy > R * R) continue;
                    int x = cx + xx, y = cy + yy;
                    if (x < 0 || y < 0 || x >= w || y >= h) continue;
                    int c = im.getRGB(x, y);
                    int r0 = (c >> 16) & 0xFF, g0 = (c >> 8) & 0xFF, b0 = c & 0xFF;
                    double lum = 0.299 * r0 + 0.587 * g0 + 0.114 * b0;
                    if (lum > 130) continue;
                    sum += r0 - b0; n++; dark++;
                }
                double v = n == 0 ? -999 : sum / n;
                sb.append(String.format(Locale.US, "%6.1f(%3d) ", v, dark));
            }
            System.out.println(sb);
        }
    }
}
