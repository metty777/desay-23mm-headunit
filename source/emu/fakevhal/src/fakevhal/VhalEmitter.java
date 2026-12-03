package fakevhal;

import android.os.IHwBinder;
import android.hardware.automotive.vehicle.V2_0.VehiclePropValue;
import java.util.ArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/** 订阅记录：(客户端 binder, 属性) → 采样率 */
class VhalSub {
    final IHwBinder binder; final int prop; float rate;
    VhalSub(IHwBinder b, int p, float r) { binder = b; prop = p; rate = r; }
    boolean same(IHwBinder b, int p) { return prop == p && binder.equals(b); }
}

/** 单线程事件队列：所有 onPropertyEvent 都从这里发出，避免在 binder 线程里重入客户端 */
class VhalEmitter implements Runnable {
    static final LinkedBlockingQueue<Runnable> q = new LinkedBlockingQueue<Runnable>();
    static Thread th;
    static void start() { th = new Thread(new VhalEmitter()); th.setDaemon(true); th.start(); }
    static void post(Runnable r) { q.offer(r); }
    @Override public void run() { while (true) { try { q.take().run(); } catch (Throwable t) { android.util.Log.w("FakeVhal", "emitter: " + t); } } }
}

/** 一次事件：把属性当前值发给订阅者（only != null 时只发给该客户端；skipSender != null 时用于客户端 set 后的回声） */
class VhalEvent implements Runnable {
    final int prop; final String setBy; final IHwBinder only;
    VhalEvent(int prop, String setBy, IHwBinder only) { this.prop = prop; this.setBy = setBy; this.only = only; }
    @Override public void run() {
        VehiclePropValue v = VhalProps.value(prop, 0);
        if (v == null) return;
        ArrayList<VehiclePropValue> vals = new ArrayList<VehiclePropValue>();
        vals.add(v);
        if (only != null) { VhalServer.sendEvent(only, vals); return; }
        for (IHwBinder cb : VhalProps.subscribersOf(prop)) VhalServer.sendEvent(cb, vals);
    }
}
