package android.hardware.usb;
public class UsbDevice {
public int vid=0x4348; public UsbInterface usb=new UsbInterface(); public int getVendorId(){return vid;} public int getProductId(){return 0x55e0;} public int getInterfaceCount(){return 1;} public UsbInterface getInterface(int i){return usb;}
}
