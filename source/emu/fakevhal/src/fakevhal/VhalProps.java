package fakevhal;

import android.os.IHwBinder;
import android.os.SystemClock;
import android.hardware.automotive.vehicle.V2_0.SubscribeOptions;
import android.hardware.automotive.vehicle.V2_0.VehicleAreaConfig;
import android.hardware.automotive.vehicle.V2_0.VehiclePropConfig;
import android.hardware.automotive.vehicle.V2_0.VehiclePropValue;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 假车辆的数据模型：属性表从 CarService.apk 的 VehicleProperty 常量反射生成（含德赛 SVCAR_* 私有属性），
 * 类型由 ID 的类型位推出，常用属性给合理默认值；订阅者按 (客户端, 属性) 记录。
 */
public class VhalProps {
    // VehiclePropertyType
    static final int STRING = 0x00100000, BOOLEAN = 0x00200000, INT32 = 0x00400000, INT32_VEC = 0x00410000,
            INT64 = 0x00500000, INT64_VEC = 0x00510000, FLOAT = 0x00600000, FLOAT_VEC = 0x00610000,
            BYTES = 0x00700000, MIXED = 0x00e00000, TYPE_MASK = 0x00ff0000;
    static final int ACCESS_RW = 3, CHANGE_ON_CHANGE = 1;
    // 区域
    static final int GLOBAL = 0, ZONE_ROW_1_LEFT = 0x00000001, ZONE_ROW_1_RIGHT = 0x00000004;
    static final String[] HVAC_FLOAT = {"HVAC_TEMPERATURE_CURRENT", "HVAC_TEMPERATURE_SET"};

    static final Map<Integer, VehiclePropConfig> configs = Collections.synchronizedMap(new HashMap<Integer, VehiclePropConfig>());
    static final Map<Integer, VehiclePropValue> values = Collections.synchronizedMap(new HashMap<Integer, VehiclePropValue>());
    static final Map<String, Integer> byName = new HashMap<String, Integer>();
    static final ArrayList<VhalSub> subs = new ArrayList<VhalSub>();   // 由 emitter 线程串行访问

    public static int init() {
        try {
            Class<?> c = Class.forName("android.hardware.automotive.vehicle.V2_0.VehicleProperty");
            for (Field f : c.getFields()) {
                if (f.getType() != int.class || !Modifier.isStatic(f.getModifiers())) continue;
                int id = f.getInt(null);
                String name = f.getName();
                if (skip(name)) continue;
                byName.put(name, id);
                configs.put(id, makeConfig(id, name));
                values.put(id, defaultValue(id, name));
            }
        } catch (Throwable t) {
            android.util.Log.e("FakeVhal", "VehicleProperty reflection failed", t);
        }
        return configs.size();
    }

    /** 用户 HAL 的几项不暴露：CarService 会等它们的应答，没人答会拖慢开机用户切换 */
    static boolean skip(String n) {
        return n.equals("INITIAL_USER_INFO") || n.equals("SWITCH_USER") || n.equals("CREATE_USER")
                || n.equals("REMOVE_USER") || n.startsWith("USER_IDENTIFICATION_ASSOCIATION");
    }

    static VehiclePropConfig makeConfig(int id, String name) {
        VehiclePropConfig cfg = new VehiclePropConfig();
        cfg.prop = id;
        cfg.access = ACCESS_RW;
        cfg.changeMode = CHANGE_ON_CHANGE;
        cfg.configArray = new ArrayList<Integer>();
        cfg.configArray.add(0);
        cfg.configString = "";
        cfg.minSampleRate = 0f;
        cfg.maxSampleRate = 50f;
        cfg.areaConfigs = new ArrayList<VehicleAreaConfig>();
        boolean hvacTemp = name.equals("HVAC_TEMPERATURE_CURRENT") || name.equals("HVAC_TEMPERATURE_SET");
        int[] areas = name.startsWith("HVAC_") ? new int[]{ZONE_ROW_1_LEFT, ZONE_ROW_1_RIGHT} : new int[]{GLOBAL};
        for (int a : areas) {
            VehicleAreaConfig ac = new VehicleAreaConfig();
            ac.areaId = a;
            ac.minInt32Value = Integer.MIN_VALUE; ac.maxInt32Value = Integer.MAX_VALUE;
            ac.minInt64Value = Long.MIN_VALUE; ac.maxInt64Value = Long.MAX_VALUE;
            ac.minFloatValue = hvacTemp ? 16f : -Float.MAX_VALUE; ac.maxFloatValue = hvacTemp ? 32f : Float.MAX_VALUE;
            cfg.areaConfigs.add(ac);
        }
        if (hvacTemp) { cfg.configArray.clear(); cfg.configArray.add(0x49); } // 摄氏度
        // 德赛 CarService 要求它是 (属性ID, 读权限, 写权限) 三元组、长度为 3 的倍数；留空 = 不做定制
        if (name.equals("SUPPORT_CUSTOMIZE_VENDOR_PERMISSION")) cfg.configArray.clear();
        if (name.equals("DISPLAY_BRIGHTNESS")) { cfg.configArray.clear(); cfg.configArray.add(255); }   // CarService 用 configArray[0] 当最大亮度
        return cfg;
    }

    static VehiclePropValue defaultValue(int id, String name) {
        VehiclePropValue v = blank(id, GLOBAL);
        int type = id & TYPE_MASK;
        if (type == STRING) { v.value.stringValue = "FAKEAVALON0000001"; return v; }
        if (type == INT64 || type == INT64_VEC) { v.value.int64Values.add(0L); }
        else if (type == FLOAT || type == FLOAT_VEC) { v.value.floatValues.add(22f); }
        else if (type == BYTES) { v.value.bytes.add((byte) 0); }
        else { v.value.int32Values.add(0); if (type == MIXED) v.value.floatValues.add(0f); }
        // 合理默认值（名称取自 VehicleProperty）
        if (name.equals("IGNITION_STATE")) v.value.int32Values.set(0, 4);              // ON
        else if (name.equals("CURRENT_GEAR") || name.equals("GEAR_SELECTION")) v.value.int32Values.set(0, 4); // PARK
        else if (name.equals("PARKING_BRAKE_ON")) v.value.int32Values.set(0, 1);
        else if (name.equals("AP_POWER_STATE_REQ")) { v.value.int32Values.set(0, 0); v.value.int32Values.add(0); }          // {ON, param}
        else if (name.equals("AP_POWER_STATE_REPORT")) { v.value.int32Values.set(0, 6); v.value.int32Values.add(0); }     // {ON, param}
        else if (name.equals("HW_KEY_INPUT")) { v.value.int32Values.add(0); v.value.int32Values.add(0); }                 // {action, code, display}
        else if (name.equals("AP_POWER_BOOTUP_REASON")) v.value.int32Values.set(0, 1); // POWER_ON
        else if (name.equals("DISPLAY_BRIGHTNESS")) v.value.int32Values.set(0, 120);
        else if (name.equals("HVAC_FAN_SPEED")) v.value.int32Values.set(0, 3);
        else if (name.equals("HVAC_AC_ON") || name.equals("HVAC_POWER_ON") || name.equals("HVAC_AUTO_ON")) v.value.int32Values.set(0, 1);
        else if (name.equals("DOOR_LOCK")) v.value.int32Values.set(0, 1);
        else if (name.equals("PERF_VEHICLE_SPEED") || name.equals("ENGINE_RPM")) v.value.floatValues.set(0, 0f);
        else if (name.equals("ENV_OUTSIDE_TEMPERATURE")) v.value.floatValues.set(0, 22f);
        else if (name.equals("HVAC_TEMPERATURE_CURRENT")) v.value.floatValues.set(0, 22f);
        else if (name.equals("HVAC_TEMPERATURE_SET")) v.value.floatValues.set(0, 24f);
        else if (name.equals("NIGHT_MODE")) v.value.int32Values.set(0, 0);
        else if (name.equals("FUEL_LEVEL")) v.value.floatValues.set(0, 0.75f);
        else if (name.equals("INFO_VIN")) v.value.stringValue = "FAKEAVALON0000001";
        // 关掉车机音频服务：它要求 audiocontrol HAL，模拟器没有（以后要做可换成提供假的 audiocontrol）
        else if (name.equals("DISABLED_OPTIONAL_FEATURES")) v.value.stringValue = "car_audio_service";
        return v;
    }

    static VehiclePropValue blank(int id, int area) {
        VehiclePropValue v = new VehiclePropValue();
        v.prop = id; v.areaId = area; v.status = 0;
        v.timestamp = SystemClock.elapsedRealtimeNanos();
        v.value.int32Values = new ArrayList<Integer>();
        v.value.int64Values = new ArrayList<Long>();
        v.value.floatValues = new ArrayList<Float>();
        v.value.bytes = new ArrayList<Byte>();
        v.value.stringValue = "";
        return v;
    }

    // ---- 查询 ----
    public static ArrayList<VehiclePropConfig> allConfigs() {
        return new ArrayList<VehiclePropConfig>(configs.values());
    }
    public static VehiclePropConfig config(int id) { return configs.get(id); }
    public static VehiclePropValue value(int id, int area) {
        VehiclePropValue v = values.get(id);
        if (v == null) return null;
        VehiclePropValue c = blank(id, area);   // 逐字段拷贝（生成的类不一定可 clone）
        c.timestamp = v.timestamp; c.status = v.status;
        c.value.int32Values = new ArrayList<Integer>(v.value.int32Values);
        c.value.int64Values = new ArrayList<Long>(v.value.int64Values);
        c.value.floatValues = new ArrayList<Float>(v.value.floatValues);
        c.value.bytes = new ArrayList<Byte>(v.value.bytes);
        c.value.stringValue = v.value.stringValue;
        return c;
    }
    public static int idOf(String nameOrId) {
        try { return Integer.decode(nameOrId); } catch (NumberFormatException e) { Integer i = byName.get(nameOrId); return i == null ? -1 : i; }
    }

    // ---- 写入 + 事件 ----
    public static int set(VehiclePropValue v, String who) {
        if (!configs.containsKey(v.prop)) return 2;   // INVALID_ARG
        VehiclePropValue nv = blank(v.prop, v.areaId);
        nv.value = v.value;
        values.put(v.prop, nv);
        VhalEmitter.post(new VhalEvent(v.prop, who, null));
        return 0;
    }

    public static synchronized int subscribe(IHwBinder cb, ArrayList<SubscribeOptions> opts) {
        if (cb == null) return 2;
        for (SubscribeOptions o : opts) {
            if (o == null || !configs.containsKey(o.propId)) continue;
            boolean exists = false;
            for (VhalSub s : subs) if (s.same(cb, o.propId)) { s.rate = o.sampleRate; exists = true; }
            if (!exists) subs.add(new VhalSub(cb, o.propId, o.sampleRate));
            VhalEmitter.post(new VhalEvent(o.propId, null, cb));   // 订阅后先推一次当前值
        }
        return 0;
    }
    public static synchronized int unsubscribe(IHwBinder cb, int propId) {
        for (int i = subs.size() - 1; i >= 0; i--) if (subs.get(i).same(cb, propId)) subs.remove(i);
        return 0;
    }
    static ArrayList<IHwBinder> subscribersOf(int prop) {
        ArrayList<IHwBinder> out = new ArrayList<IHwBinder>();
        for (VhalSub s : subs) if (s.prop == prop && !out.contains(s.binder)) out.add(s.binder);
        return out;
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder("FakeVhal: " + configs.size() + " props, " + subs.size() + " subscriptions\n");
        for (String k : new String[]{"IGNITION_STATE", "CURRENT_GEAR", "AP_POWER_STATE_REQ", "PERF_VEHICLE_SPEED", "DISPLAY_BRIGHTNESS"}) {
            int id = idOf(k);
            sb.append(k).append('=').append(id < 0 ? "?" : values.get(id).value.int32Values).append('/').append(id < 0 ? "" : values.get(id).value.floatValues).append('\n');
        }
        return sb.toString();
    }
}
