import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

public class Glow {
    static double[] ring(int[] argb,int w,int h,int cx,int cy,double r0,double r1){
        long halo=0,total=0; long rbSum=0,rbN=0;
        for(double rad=r0;rad<=r1;rad+=2.0){
            for(int a=0;a<360;a+=4){
                int near=a%90; if(near<=8||near>=82) continue;
                int x=(int)(cx+rad*Math.cos(Math.toRadians(a)));
                int y=(int)(cy+rad*Math.sin(Math.toRadians(a)));
                if(x<1||y<1||x>=w-1||y>=h-1) continue;
                int c=argb[y*w+x];
                int cr=(c>>16)&0xFF, cg=(c>>8)&0xFF, cb=c&0xFF;
                int mx=Math.max(cr,Math.max(cg,cb)), mn=Math.min(cr,Math.min(cg,cb));
                total++;
                if(mn>=95 && mx-mn<=60){ halo++; rbSum+=cr-cb; rbN++; }
            }
        }
        if(total==0) return new double[]{0,0,0};
        return new double[]{halo*1.0/total, rbN==0?0:rbSum*1.0/rbN, total};
    }
    static void show(String f,int cx,int cy,double r){
        try{
            BufferedImage bi=ImageIO.read(new File(f));
            int w=bi.getWidth(),h=bi.getHeight();
            int[] argb=bi.getRGB(0,0,w,h,null,0,w);
            double[] in=ring(argb,w,h,cx,cy,r*1.24,r*1.46);
            double[] out=ring(argb,w,h,cx,cy,r*1.70,r*1.92);
            double glow = (in[1]>10)?0.0:Math.max(0,in[0]-out[0]);
            System.out.printf("%-12s (%4d,%4d) inner halo=%.3f R-B=%6.1f | outer halo=%.3f | glow=%.3f%n",
                new File(f).getName(),cx,cy,in[0],in[1],out[0],glow);
        }catch(Exception e){System.out.println("ERR "+e);}
    }
    public static void main(String[] a){
        if(a.length==4) show(a[0],Integer.parseInt(a[1]),Integer.parseInt(a[2]),Double.parseDouble(a[3]));
    }
}
