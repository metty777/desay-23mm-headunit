package fakevhal;

import android.hardware.automotive.vehicle.V2_0.VehiclePropValue;
import java.io.File;
import java.io.RandomAccessFile;

/**
 * 控制通道：轮询 /data/local/tmp/fakevhal/cmd.txt 的新增行，用来在演示时改车辆状态。
 *   S <属性名或ID> <int32...>   设 int32 值并发事件      F <属性> <float...>  设 float 值并发事件
 *   T <属性> <文本>              设 string 值            E <属性>              只重发一次事件
 */
public class VhalTick implements Runnable {
    static final String CMD = "/data/local/tmp/fakevhal/cmd.txt";
    long offset = 0;
    @Override public void run() {
        int n = 0;
        while (true) {
            try {
                File f = new File(CMD);
                if (f.exists() && f.length() < offset) offset = 0;
                if (f.exists() && f.length() > offset) {
                    RandomAccessFile raf = new RandomAccessFile(f, "r");
                    raf.seek(offset);
                    String line;
                    while ((line = raf.readLine()) != null) { offset = raf.getFilePointer(); exec(line.trim()); }
                    raf.close();
                }
                Thread.sleep(300);
            } catch (Throwable t) {
                android.util.Log.w("FakeVhal", "tick: " + t);
                try { Thread.sleep(1000); } catch (InterruptedException ignore) {}
            }
            if (++n % 600 == 0) VhalEmitter.post(new VhalEvent(VhalProps.idOf("PERF_VEHICLE_SPEED"), null, null));
        }
    }

    void exec(String line) {
        if (line.isEmpty() || line.startsWith("#")) return;
        String[] p = line.split("\\s+");
        int id = VhalProps.idOf(p.length > 1 ? p[1] : "");
        if (id < 0) { android.util.Log.w("FakeVhal", "cmd unknown prop: " + line); return; }
        if (p[0].equals("E")) { VhalEmitter.post(new VhalEvent(id, null, null)); return; }
        VehiclePropValue v = VhalProps.value(id, 0);
        if (v == null) return;
        try {
            if (p[0].equals("S")) { v.value.int32Values.clear(); for (int i = 2; i < p.length; i++) v.value.int32Values.add(Integer.decode(p[i])); }
            else if (p[0].equals("F")) { v.value.floatValues.clear(); for (int i = 2; i < p.length; i++) v.value.floatValues.add(Float.parseFloat(p[i])); }
            else if (p[0].equals("T")) { StringBuilder sb = new StringBuilder(); for (int i = 2; i < p.length; i++) sb.append(p[i]).append(' '); v.value.stringValue = sb.toString().trim(); }
            else return;
        } catch (Throwable t) { android.util.Log.w("FakeVhal", "cmd bad: " + line + " " + t); return; }
        VhalProps.set(v, "cmd");
        android.util.Log.i("FakeVhal", "cmd ok: " + line);
    }
}
