package android.hardware.usb;
public class UsbEndpoint {
int d; public UsbEndpoint(int v){d=v;} public int getDirection(){return d;} public int getMaxPacketSize(){return 64;} public int getType(){return 2;}
}
