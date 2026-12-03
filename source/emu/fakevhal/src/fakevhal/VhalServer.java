package fakevhal;

import android.os.HwParcel;
import android.os.IHwBinder;
import android.hardware.automotive.vehicle.V2_0.IVehicleCallback;
import android.hardware.automotive.vehicle.V2_0.SubscribeOptions;
import android.hardware.automotive.vehicle.V2_0.VehiclePropConfig;
import android.hardware.automotive.vehicle.V2_0.VehiclePropValue;
import java.util.ArrayList;

/**
 * HIDL 服务端：android.hardware.automotive.vehicle@2.0::IVehicle。
 * 报文格式严格镜像 CarService.apk 里 IVehicle.Proxy / Stub（R 版 Java 后端）：
 *   应答 = writeStatus(0) + [int32 方法状态] + 数据 + send()
 */
public class VhalServer extends HidlBase {
    public static final String DESC = "android.hardware.automotive.vehicle@2.0::IVehicle";

    @Override String descriptor() { return DESC; }

    @Override boolean handle(int code, HwParcel req, HwParcel reply) {
        switch (code) {
            case 1: { // getAllPropConfigs() generates (vec<VehiclePropConfig>)
                req.enforceInterface(DESC);
                reply.writeStatus(0);
                VehiclePropConfig.writeVectorToParcel(reply, VhalProps.allConfigs());
                reply.send();
                return true;
            }
            case 2: { // getPropConfigs(vec<int32>) generates (StatusCode, vec<VehiclePropConfig>)
                req.enforceInterface(DESC);
                int[] props = req.readInt32VectorAsArray();
                ArrayList<VehiclePropConfig> out = new ArrayList<VehiclePropConfig>();
                int st = 0;
                for (int p : props) { VehiclePropConfig c = VhalProps.config(p); if (c == null) st = 2; else out.add(c); }
                reply.writeStatus(0); reply.writeInt32(st);
                VehiclePropConfig.writeVectorToParcel(reply, out);
                reply.send();
                return true;
            }
            case 3: { // get(VehiclePropValue requested) generates (StatusCode, VehiclePropValue)
                req.enforceInterface(DESC);
                VehiclePropValue r = new VehiclePropValue();
                r.readFromParcel(req);
                VehiclePropValue v = VhalProps.value(r.prop, r.areaId);
                reply.writeStatus(0); reply.writeInt32(v != null ? 0 : 2);
                if (v != null) v.writeToParcel(reply);
                reply.send();
                return true;
            }
            case 4: { // set(VehiclePropValue) generates (StatusCode)
                req.enforceInterface(DESC);
                VehiclePropValue v = new VehiclePropValue();
                v.readFromParcel(req);
                int st = VhalProps.set(v, "client");
                reply.writeStatus(0); reply.writeInt32(st);
                reply.send();
                return true;
            }
            case 5: { // subscribe(IVehicleCallback, vec<SubscribeOptions>) generates (StatusCode)
                req.enforceInterface(DESC);
                IHwBinder cb = req.readStrongBinder();
                ArrayList<SubscribeOptions> opts = SubscribeOptions.readVectorFromParcel(req);
                int st = VhalProps.subscribe(cb, opts);
                reply.writeStatus(0); reply.writeInt32(st);
                reply.send();
                return true;
            }
            case 6: { // unsubscribe(IVehicleCallback, int32 propId) generates (StatusCode)
                req.enforceInterface(DESC);
                IHwBinder cb = req.readStrongBinder();
                int propId = req.readInt32();
                int st = VhalProps.unsubscribe(cb, propId);
                reply.writeStatus(0); reply.writeInt32(st);
                reply.send();
                return true;
            }
            case 7: { // debugDump() generates (string)
                req.enforceInterface(DESC);
                reply.writeStatus(0); reply.writeString(VhalProps.dump());
                reply.send();
                return true;
            }
            default:
                return false;
        }
    }

    /** 给指定客户端发 onPropertyEvent（oneway, code 1） */
    static void sendEvent(IHwBinder cb, ArrayList<VehiclePropValue> vals) {
        try { new IVehicleCallback.Proxy(cb).onPropertyEvent(vals); }
        catch (Throwable t) { android.util.Log.w("FakeVhal", "onPropertyEvent failed: " + t); }
    }
}
