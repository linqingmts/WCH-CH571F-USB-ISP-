package android.hardware.usb;
public class UsbInterface {
public int count=2; public int getEndpointCount(){return count;} public UsbEndpoint getEndpoint(int i){return new UsbEndpoint(i==0?128:0);}
}
