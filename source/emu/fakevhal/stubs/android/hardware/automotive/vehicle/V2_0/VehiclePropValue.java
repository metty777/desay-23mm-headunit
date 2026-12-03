package android.hardware.automotive.vehicle.V2_0;
import android.os.HwParcel;
import java.util.ArrayList;
public class VehiclePropValue {
    public long timestamp; public int areaId; public int prop; public int status; public RawValue value = new RawValue();
    public static class RawValue {
        public ArrayList<Integer> int32Values; public ArrayList<Long> int64Values; public ArrayList<Float> floatValues;
        public ArrayList<Byte> bytes; public String stringValue;
    }
    public void readFromParcel(HwParcel p) {}
    public void writeToParcel(HwParcel p) {}
    public static ArrayList<VehiclePropValue> readVectorFromParcel(HwParcel p) { return null; }
    public static void writeVectorToParcel(HwParcel p, ArrayList<VehiclePropValue> l) {}
}
