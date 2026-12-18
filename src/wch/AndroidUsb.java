package wch;

import android.hardware.usb.*;
import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;

/** Caller selects the device and obtains UsbManager permission before opening. */
public final class AndroidUsb implements Isp571.Link, Closeable {
    private final UsbDeviceConnection connection;
    private UsbInterface intf;
    private UsbEndpoint in,out;
    private boolean closed;
    public AndroidUsb(UsbManager manager, UsbDevice device) throws IOException {
        if (device.getVendorId()!=0x4348 || device.getProductId()!=0x55e0)
            throw new IOException("Expected WCH ISP 4348:55E0");
        if (!manager.hasPermission(device)) throw new IOException("USB permission required");
        for (int i=0;i<device.getInterfaceCount();i++) {
            UsbInterface candidate=device.getInterface(i);
            UsbEndpoint rx=null, tx=null;
            int count=0;
            for (int j=0;j<candidate.getEndpointCount();j++) {
                UsbEndpoint ep=candidate.getEndpoint(j);
                if (ep.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK || ep.getMaxPacketSize()<64) continue;
                count++;
                if (ep.getDirection()==UsbConstants.USB_DIR_IN) rx=ep;
                else tx=ep;
            }
            if (tx!=null && rx!=null) {
                if (count!=2 || intf!=null) throw new IOException("Ambiguous USB endpoints");
                intf=candidate; in=rx; out=tx;
            }
        }
        if (intf==null) throw new IOException("No bulk endpoint pair");
        connection=manager.openDevice(device);
        if (connection==null) throw new IOException("Cannot open USB device");
        if (!connection.claimInterface(intf,true)) {
            connection.close();
            throw new IOException("Cannot claim USB interface");
        }
    }
    public synchronized byte[] exchange(byte[] tx,int timeoutMs) throws IOException {
        if (closed) throw new IOException("Closed");
        if (connection.bulkTransfer(out,tx,tx.length,timeoutMs)!=tx.length)
            throw new IOException("USB write failed or short");
        byte[] rx=new byte[64];
        int n=connection.bulkTransfer(in,rx,rx.length,timeoutMs);
        if (n<=0) throw new IOException("No USB reply for "+Integer.toHexString(tx[0]&255));
        return Arrays.copyOf(rx,n);
    }
    public synchronized void close() {
        if (!closed) {
            closed=true;
            try { connection.releaseInterface(intf); } finally { connection.close(); }
        }
    }
}
