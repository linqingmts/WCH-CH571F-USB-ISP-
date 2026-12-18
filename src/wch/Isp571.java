package wch;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Arrays;

/** CH571 USB ISP. One session per claimed device. All calls block. */
public final class Isp571 {
    public interface Link {
        byte[] exchange(byte[] request, int timeoutMs) throws IOException;
    }
    public interface Progress {
        void update(boolean verifying, int completed, int total);
    }
    public static final class Info {
        public final byte[] uid, version, config;
        private Info(byte[] data) {
            config = data;
            version = Arrays.copyOfRange(data, 14, 18);
            uid = Arrays.copyOfRange(data, 18, 26);
        }
    }
    private final Link link;
    private boolean busy;
    public Isp571(Link link) { this.link = link; }

    private static int u16(byte[] data, int i) {
        return (data[i] & 255) | ((data[i+1] & 255) << 8);
    }
    private static void put32(byte[] b, int start, int value) {
        for (int i=0; i<4; i++) b[start+i] = (byte)(value >>> (8*i));
    }
    private byte[] send(int op, byte[] body, int expected) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted before " + op);
        byte[] tx = new byte[3+body.length];
        tx[0]=(byte)op;
        tx[1]=(byte)body.length;
        System.arraycopy(body,0,tx,3,body.length);
        byte[] rx=link.exchange(tx, op==0xa4 ? 30000 : 5000);
        if (rx==null || rx.length!=4+expected || rx[0]!=tx[0] || u16(rx,2)!=expected)
            throw new IOException(String.format("%02X malformed reply",op));
        return Arrays.copyOfRange(rx,4,rx.length);
    }
    private void ack(int op, byte[] body) throws IOException {
        int status=u16(send(op,body,2),0);
        if (status!=0) throw new IOException(String.format("%02X status %04X",op,status));
    }
    public synchronized Info probe() throws IOException {
        if (busy) throw new IOException("Session busy");
        byte[] id=send(0xa1,new byte[]{0x71,0x13,'M','C','U',' ','I','S','P',' ','&',' ','W','C','H','.','C','N'},2);
        if (id[0]!=0x71 || id[1]!=0x13) throw new IOException("Expected CH571 (71 13)");
        byte[] data=send(0xa7,new byte[]{31,0},26);
        if (u16(data,0)!=31) throw new IOException("Unexpected configuration mask");
        return new Info(data);
    }
    static byte[] derive(byte[] uid, byte[] seed) {
        int sum=0;
        for (byte v:uid) sum+=v&255;
        int q=seed.length/7, r=seed.length/5;
        int[] indices={4*q,r,q,6*q,3*q,3*r,5*q};
        byte[] key=new byte[8];
        for (int i=0;i<7;i++) key[i]=(byte)(sum ^ seed[indices[i]]);
        key[7]=(byte)(key[0]+0x71);
        return key;
    }
    private byte[] negotiate(byte[] uid, SecureRandom random) throws IOException {
        byte[] seed=new byte[30+random.nextInt(31)];
        random.nextBytes(seed);
        byte[] key=derive(uid,seed);
        int check=0;
        for (byte k:key) check+=k&255;
        byte[] response=send(0xa3,seed,2);
        if (response[0]!=(byte)check) throw new IOException("A3 checksum mismatch");
        return key;
    }
    /** Erases code flash. expectedUid must come from a previous probe of the intended board. */
    public synchronized void flash(byte[] bin, byte[] expectedUid, Progress progress) throws IOException {
        if (bin==null || bin.length==0 || bin.length>196608 || expectedUid==null || expectedUid.length!=8)
            throw new IllegalArgumentException("Need 1..196608 raw bytes and 8-byte UID");
        byte[] image=Arrays.copyOf(bin,(bin.length+7)&~7);
        Arrays.fill(image,bin.length,image.length,(byte)0xff);
        Info info=probe();
        if (!Arrays.equals(info.uid,expectedUid) || Arrays.equals(info.uid,new byte[8])
                || Arrays.equals(info.uid,new byte[]{-1,-1,-1,-1,-1,-1,-1,-1}))
            throw new IOException("UID invalid or changed");
        busy=true;
        try {
            SecureRandom random=new SecureRandom();
            byte[] key=negotiate(info.uid,random);
            byte[] erase=new byte[4];
            put32(erase,0,Math.max(8,(image.length+1023)/1024));
            ack(0xa4,erase);
            transfer(image,key,0xa5,random,progress);
            key=negotiate(info.uid,random);
            transfer(image,key,0xa6,random,progress);
        } finally { busy=false; }
    }
    private void transfer(byte[] image, byte[] key, int op, SecureRandom random, Progress p) throws IOException {
        for (int off=0;off<image.length;off+=56) {
            int n=Math.min(56,image.length-off);
            byte[] body=new byte[5+n];
            put32(body,0,off);
            body[4]=(byte)random.nextInt(256);
            for (int i=0;i<n;i++) body[i+5]=(byte)(image[off+i]^key[i&7]);
            try { ack(op,body); }
            catch (IOException ex) { throw new IOException(String.format("%02X offset 0x%X: %s",op,off,ex.getMessage()),ex); }
            if (p!=null) p.update(op==0xa6,off+n,image.length);
        }
    }
    public synchronized void reset() throws IOException {
        if (busy) throw new IOException("Session busy");
        ack(0xa2,new byte[]{1});
    }
}

