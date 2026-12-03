package fakevhal;

import android.os.HwParcel;

/** 假的 android.hardware.automotive.audiocontrol@2.0::IAudioControl（CarAudioService 要它存在；这里不真正处理音频）。 */
public class FakeAudioControl extends HidlBase {
    public static final String DESC = "android.hardware.automotive.audiocontrol@2.0::IAudioControl";
    @Override String descriptor() { return DESC; }
    @Override boolean handle(int code, HwParcel req, HwParcel reply) {
        switch (code) {
            case 1: { // registerFocusListener(IFocusListener) generates (ICloseHandle)
                req.enforceInterface(DESC);
                req.readStrongBinder();
                reply.writeStatus(0); reply.writeStrongBinder(null); reply.send();
                return true;
            }
            case 2: req.enforceInterface(DESC); req.readInt32VectorAsArray(); return true;   // onAudioFocusChange (oneway)
            case 3: case 4: req.enforceInterface(DESC); req.readFloat(); return true;        // setBalanceTowardRight / setFadeTowardFront (oneway)
            default: return false;
        }
    }
}
