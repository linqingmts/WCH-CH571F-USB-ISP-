package wch;
import android.hardware.usb.*;
import java.io.IOException;
public class UsbTest {
 static void ok(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  for(int i=0;i<9;i++){
   UsbManager m=new UsbManager(); UsbDevice d=new UsbDevice(); UsbDeviceConnection c=m.conn;
   switch(i){
    case 0:d.vid=0;break;
    case 1:m.permit=false;break;
    case 2:d.usb.count=1;break;
    case 3:d.usb.count=3;break;
    case 4:m.conn=null;break;
    case 5:c.claim=false;break;
    case 6:c.mode=1;break;
    case 7:c.mode=2;break;
   }
   try(AndroidUsb u=new AndroidUsb(m,d)){
    ok(i>=6);
    byte[] r=u.exchange(new byte[]{1,2},100);
    ok(i==8 && r.length==1 && r[0]==42);
    u.close();
    try{u.exchange(new byte[]{1},100);throw new AssertionError();}catch(IOException expected){}
   }catch(IOException e){ok(i<8);}
   ok(c.closed==(i>=5?1:0) && c.released==(i>=6?1:0) && c.reads==(i>=7?1:0));
  }
  System.out.println("PASS: 9 Android USB stub scenarios");
 }
}
