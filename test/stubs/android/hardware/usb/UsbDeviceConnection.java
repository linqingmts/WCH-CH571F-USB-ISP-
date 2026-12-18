package android.hardware.usb;
public class UsbDeviceConnection {
public boolean claim=true; public int closed,released,mode,reads;
public boolean claimInterface(UsbInterface u,boolean force){return claim;}
public boolean releaseInterface(UsbInterface u){released++;return true;}
public void close(){closed++;}
public int bulkTransfer(UsbEndpoint e,byte[] b,int n,int ms){
 if(e.d==0)return mode==1?n-1:n;
 reads++; b[0]=42;return mode==2?-1:1;
}
}
