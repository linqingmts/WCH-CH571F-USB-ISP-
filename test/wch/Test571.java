package wch;
import java.io.IOException;
import java.util.*;

public class Test571 implements Isp571.Link {
    static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    static final byte[] UID={1,2,3,4,5,6,7,8};
    final byte[] image;
    int fault, phase, pos, packets;
    byte[] key;
    Test571(int size,int fault) {
        image=new byte[size]; new Random(571).nextBytes(image); this.fault=fault;
    }
    public byte[] exchange(byte[] t,int ms) throws IOException {
        int op=t[0]&255;
        check(t.length<=64 && t[1]==t.length-3 && t[2]==0);
        byte[] a={t[0],0,2,0,0,0};
        int padded=(image.length+7)&~7;
        switch(op) {
        case 0xa1:
            check(phase==0 && t[3]==113 && t[4]==19 && new String(t,5,16,"US-ASCII").equals("MCU ISP & WCH.CN"));
            a[4]=(byte)(fault==1?115:113); a[5]=19; phase=1; break;
        case 0xa7:
            check(phase==1 && t.length==5 && t[3]==31 && t[4]==0);
            a=Arrays.copyOf(a,30); a[2]=26; a[4]=31;
            System.arraycopy(UID,0,a,22,8);
            if(fault==2) a[23]++;
            if(fault==3) a[2]=25;
            phase=2; break;
        case 0xa3:
            check(phase==2 || phase==5);
            int n=t.length-3, q=n/7,r=n/5;
            check(n>=30 && n<=60);
            key=new byte[]{t[3+q*4],t[3+r],t[3+q],t[3+q*6],t[3+q*3],t[3+r*3],t[3+q*5],0};
            for(int i=0;i<7;i++) key[i]^=36;
            key[7]=(byte)(key[0]+113);
            for(byte b:key) a[4]+=b;
            if(fault==4) a[4]++;
            phase++;pos=0;break;
        case 0xa4:
            check(phase==3 && t.length==7 && (t[3]&255)==Math.max(8,(padded+1023)/1024) && (t[4]|t[5]|t[6])==0);
            if(fault==5) a[4]=1;
            phase++;break;
        case 0xa5: case 0xa6:
            check(phase==(op==165?4:6) && t.length==8+Math.min(56,padded-pos));
            for(int i=0;i<4;i++) check(t[i+3]==(byte)(pos>>>(8*i)));
            for(int i=8;i<t.length;i++,pos++)
                check((byte)(t[i]^key[i%8])==(pos<image.length?image[pos]:(byte)-1));
            if(pos==padded) phase++;
            packets++;
            if(fault==6) throw new IOException("disconnect");
            if(fault==7 && op==166) a[5]=1;
            if(fault==8) a[0]=0;
            if(fault==9) return new byte[0];
            break;
        case 0xa2: check(phase==7 && t.length==4 && t[3]==1);phase++;break;
        default: throw new AssertionError();
        }
        return a;
    }
    public static void main(String[] args) throws Exception {
        byte[] seed=new byte[30]; for(int i=0;i<30;i++) seed[i]=(byte)i;
        check(Arrays.equals(Isp571.derive(UID,seed),new byte[]{52,34,32,60,40,54,48,(byte)165}));
        for(int size:new int[]{1,8,55,56,57,112,8192,8193,65537,196608}) {
            Test571 sim=new Test571(size,0); Isp571 isp=new Isp571(sim);
            isp.flash(sim.image,UID,null); isp.reset();
            check(sim.phase==8 && sim.packets==2*((size+55)/56));
        }
        int[] stop={0,1,2,2,3,4,4,6,4,4};
        for(int i=1;i<=9;i++) {
            Test571 sim=new Test571(200,i);
            try {new Isp571(sim).flash(sim.image,UID,null);throw new AssertionError();}
            catch(IOException expected){check(sim.phase==stop[i]);}
        }
        for(int size:new int[]{0,196609}) {
            Test571 sim=new Test571(size,0);
            try {new Isp571(sim).flash(sim.image,UID,null);throw new AssertionError();}
            catch(IllegalArgumentException expected){check(sim.phase==0);}
        }
        System.out.println("PASS: 1 key vector, 10 image sizes, 9 device faults, 2 invalid sizes");
    }
}
