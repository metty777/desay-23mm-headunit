package android.hardware.automotive.vehicle.V2_0;
import android.os.IHwBinder;
import java.util.ArrayList;
public interface IVehicleCallback {
    class Proxy implements IVehicleCallback {
        public Proxy(IHwBinder remote) {}
        public void onPropertyEvent(ArrayList<VehiclePropValue> values) {}
        public void onPropertySet(VehiclePropValue value) {}
        public void onPropertySetError(int errorCode, int propId, int areaId) {}
    }
}
