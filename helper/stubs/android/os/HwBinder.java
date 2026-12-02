package android.os;
public abstract class HwBinder implements IHwBinder {
    public HwBinder() {}
    public abstract void onTransact(int code, HwParcel data, HwParcel reply, int flags) throws HwRemoteException;
    public final void transact(int code, HwParcel data, HwParcel reply, int flags) {}
    public IHwBinder asBinder() { return this; }
    public static IHwBinder getService(String iface, String name, boolean retry) { return null; }
    public static void configureRpcThreadpool(int maxThreads, boolean callerWillJoin) {}
    public static void joinRpcThreadpool() {}
}
