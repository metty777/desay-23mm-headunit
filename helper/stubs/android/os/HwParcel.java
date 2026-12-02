package android.os;
public class HwParcel {
    public HwParcel() {}
    public void writeInterfaceToken(String s) {}
    public void writeString(String s) {}
    public void writeInt32(int v) {}
    public void writeInt8(byte v) {}
    public void writeBuffer(HwBlob b) {}
    public void writeStrongBinder(IHwBinder b) {}
    public void writeStringVector(java.util.ArrayList<String> v) {}
    public void writeStatus(int s) {}
    public void writeBool(boolean v) {}
    public void writeInt8Vector(java.util.ArrayList<java.lang.Byte> v) {}
    public void enforceInterface(String s) {}
    public int readStatus() { return 0; }
    public int readInt32() { return 0; }
    public void setDataPosition(int pos) {}
    public int dataPosition() { return 0; }
    public int dataSize() { return 0; }
    public byte readInt8() { return 0; }
    public String readString() { return null; }
    public HwBlob readBuffer(long size) { return null; }
    public HwBlob readEmbeddedBuffer(long size, long parentHandle, long offset) { return null; }
    public java.util.ArrayList<java.lang.Byte> readInt8Vector() { return null; }
    public void release() {}
}
