import android.content.ClipData;
import android.os.IBinder;
import java.lang.reflect.Method;

public class ClipSet {
    public static void main(String[] args) throws Exception {
        String text = args[0];
        if (text.startsWith("b64:")) {
            byte[] raw = android.util.Base64.decode(text.substring(4), 0);
            text = new String(raw, "UTF-8");
        }
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "clipboard");
        Object iclip = Class.forName("android.content.IClipboard$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        ClipData cd = ClipData.newPlainText("label", text);
        Method target = null;
        for (Method m : iclip.getClass().getMethods()) {
            if (m.getName().equals("setPrimaryClip")) target = m;
        }
        Class<?>[] ps = target.getParameterTypes();
        Object[] a = new Object[ps.length];
        for (int i = 0; i < ps.length; i++) {
            if (ps[i] == ClipData.class) a[i] = cd;
            else if (ps[i] == String.class) a[i] = "com.android.shell";
            else if (ps[i] == int.class) a[i] = 0;
            else if (ps[i] == boolean.class) a[i] = false;
        }
        target.invoke(iclip, a);
        System.out.println("CLIP_OK len=" + text.length());
    }
}
