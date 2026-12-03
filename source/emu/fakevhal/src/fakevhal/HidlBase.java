package fakevhal;

import android.os.HwBinder;
import android.os.HwParcel;

/** HIDL 服务端公共部分：接口链元数据 + android.hidl.base@1.0::IBase 的几个方法；业务码交给 handle()。 */
public abstract class HidlBase extends HwBinder {
    static final String BASE = "android.hidl.base@1.0::IBase";
    abstract String descriptor();
    abstract boolean handle(int code, HwParcel req, HwParcel reply);

    public java.util.ArrayList<String> getInterfaceChain() { java.util.ArrayList<String> l = new java.util.ArrayList<String>(); l.add(descriptor()); l.add(BASE); return l; }
    public String getInterfaceHash() { return ""; }
    public java.util.ArrayList<String> interfaceChain() { return getInterfaceChain(); }
    public String interfaceDescriptor() { return descriptor(); }

    @Override public void onTransact(int code, HwParcel req, HwParcel reply, int flags) {
        try { if (handle(code, req, reply)) return; } catch (Throwable t) { android.util.Log.e("FakeVhal", descriptor() + " code " + code + " failed", t); }
        try { if (base(code, req, reply)) return; } catch (Throwable t) { android.util.Log.e("FakeVhal", "base code " + code + " failed", t); }
        android.util.Log.e("FakeVhal", "no reply for " + descriptor() + " code " + code);
    }

    private boolean base(int code, HwParcel req, HwParcel reply) {
        switch (code) {
            case 256067662: req.enforceInterface(BASE); reply.writeStatus(0); reply.writeStringVector(getInterfaceChain()); reply.send(); return true;
            case 256136003: req.enforceInterface(BASE); reply.writeStatus(0); reply.writeString(descriptor()); reply.send(); return true;
            case 256921159: case 256131655: req.enforceInterface(BASE); reply.writeStatus(0); reply.send(); return true;
            case 257049926: { // getDebugInfo
                req.enforceInterface(BASE);
                android.hidl.base.V1_0.DebugInfo di = new android.hidl.base.V1_0.DebugInfo();
                di.pid = android.os.Process.myPid(); di.ptr = 0; di.arch = 1;
                reply.writeStatus(0); di.writeToParcel(reply); reply.send(); return true;
            }
            case 256398152: req.enforceInterface(BASE); reply.writeStatus(0); reply.writeInt32(0); reply.send(); return true; // 空的 getHashChain
            case 257120595: case 256462420: return true;   // oneway: notifySyspropsChanged / setHALInstrumentation
            default: return false;
        }
    }
}
