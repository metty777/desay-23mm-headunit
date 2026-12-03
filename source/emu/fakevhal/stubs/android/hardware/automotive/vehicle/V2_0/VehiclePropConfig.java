package android.hardware.automotive.vehicle.V2_0;
import android.os.HwParcel;
import java.util.ArrayList;
public class VehiclePropConfig {
    public int prop; public int access; public int changeMode; public ArrayList<VehicleAreaConfig> areaConfigs;
    public ArrayList<Integer> configArray; public String configString; public float minSampleRate; public float maxSampleRate;
    public static ArrayList<VehiclePropConfig> readVectorFromParcel(HwParcel p) { return null; }
    public static void writeVectorToParcel(HwParcel p, ArrayList<VehiclePropConfig> l) {}
}
