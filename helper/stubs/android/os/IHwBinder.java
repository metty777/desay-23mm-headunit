package android.os;
public interface IHwBinder {
    void transact(int code, HwParcel data, HwParcel reply, int flags) throws HwRemoteException;
    IHwBinder asBinder();
}
