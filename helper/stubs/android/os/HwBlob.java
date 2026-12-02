package android.os;
public class HwBlob {
    public HwBlob(long size) {}
    public void putInt8Array(long offset, byte[] array) {}
    public byte[] getInt8Array(long offset, int size) { return null; }
    public int getInt32(long offset) { return 0; }
    public long getInt64(long offset) { return 0; }
    public void putInt32(long offset, int v) {}
    public long handle() { return 0; }
    public String getString(long offset, long parentHandle) { return null; }
}
