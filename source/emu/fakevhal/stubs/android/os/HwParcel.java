package android.os;
public class HwParcel {
    public HwParcel() {}
    public final native void enforceInterface(String interfaceChain);
    public final native int readInt32();
    public final native int[] readInt32VectorAsArray();
    public final native IHwBinder readStrongBinder();
    public final native void writeStatus(int status);
    public final native void writeInt32(int v);
    public final native void writeString(String s);
    public final void writeStringVector(java.util.ArrayList<String> v) {}
    public final native void writeStrongBinder(IHwBinder b);
    public final native float readFloat();
    public final native void send();
    public final native void release();
}
