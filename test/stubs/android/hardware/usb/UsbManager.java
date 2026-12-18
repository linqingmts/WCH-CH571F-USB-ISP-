package android.hardware.usb;
public class UsbManager {
public boolean permit=true; public UsbDeviceConnection conn=new UsbDeviceConnection(); public boolean hasPermission(UsbDevice d){return permit;} public UsbDeviceConnection openDevice(UsbDevice d){return conn;}
}
