package android.os;
public interface IHwBinder {
    int FLAG_ONEWAY = 1;
    void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
    IHwInterface queryLocalInterface(String descriptor);
}
