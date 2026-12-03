package android.os;
public abstract class HwBinder implements IHwBinder {
    public static native IHwBinder getService(String iface, String serviceName, boolean retry);
    public static native void configureRpcThreadpool(long maxThreads, boolean startRequirementsSatisfied);
    public static native void joinRpcThreadpool();
    public final native void registerService(String serviceName) throws RemoteException;
    public abstract void onTransact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
    public final native void transact(int code, HwParcel request, HwParcel reply, int flags);
    public IHwInterface queryLocalInterface(String descriptor) { return null; }
}
