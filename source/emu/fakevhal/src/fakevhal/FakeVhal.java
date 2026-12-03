package fakevhal;

import android.os.HwBinder;

/** 入口：注册 HIDL 服务 android.hardware.automotive.vehicle@2.0::IVehicle/default，然后进 binder 线程池。 */
public class FakeVhal {
    public static void main(String[] args) {
        int n = VhalProps.init();
        VhalEmitter.start();
        VhalServer server = new VhalServer();
        try {
            server.registerService("default");
            try { new FakeAudioControl().registerService("default"); android.util.Log.i("FakeVhal", "IAudioControl/default registered"); }
            catch (Throwable t) { android.util.Log.e("FakeVhal", "audiocontrol register failed", t); }
            android.util.Log.i("FakeVhal", "IVehicle/default registered with " + n + " properties");
            System.out.println("FakeVhal: registered, props=" + n);
        } catch (Throwable t) {
            android.util.Log.e("FakeVhal", "registerService failed", t);
            System.out.println("FakeVhal: register failed: " + t);
            System.exit(1);
        }
        new Thread(new VhalTick()).start();
        // 4 个 binder 工作线程；主线程进入线程池（进程因此常驻）
        HwBinder.configureRpcThreadpool(4, true);
        HwBinder.joinRpcThreadpool();
    }
}
