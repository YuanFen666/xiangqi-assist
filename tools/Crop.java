import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

public class Crop {
    public static void main(String[] a) throws Exception {
        BufferedImage src = ImageIO.read(new File(a[0]));
        int x = Integer.parseInt(a[1]), y = Integer.parseInt(a[2]);
        int w = Integer.parseInt(a[3]), h = Integer.parseInt(a[4]);
        w = Math.min(w, src.getWidth() - x);
        h = Math.min(h, src.getHeight() - y);
        BufferedImage out = src.getSubimage(x, y, w, h);
        ImageIO.write(out, "png", new File(a[5]));
        System.out.println("crop " + w + "x" + h + " -> " + a[5]);
    }
}
