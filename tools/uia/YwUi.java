import com.android.uiautomator.core.UiDevice;
import com.android.uiautomator.core.UiObject;
import com.android.uiautomator.core.UiScrollable;
import com.android.uiautomator.core.UiSelector;
import com.android.uiautomator.testrunner.UiAutomatorTestCase;
import java.io.*;

public class YwUi extends UiAutomatorTestCase {
    private UiDevice dev() { return getUiDevice(); }

    private UiObject find(String kind, String val) {
        if ("text".equals(kind)) return new UiObject(new UiSelector().text(val));
        if ("textc".equals(kind)) return new UiObject(new UiSelector().textContains(val));
        if ("desc".equals(kind)) return new UiObject(new UiSelector().description(val));
        if ("descc".equals(kind)) return new UiObject(new UiSelector().descriptionContains(val));
        if ("et".equals(kind)) return new UiObject(new UiSelector().className("android.widget.EditText").instance(Integer.parseInt(val)));
        return null;
    }

    public void testRun() throws Exception {
        BufferedReader br = new BufferedReader(new FileReader("/data/local/tmp/yw_script.txt"));
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", 3);
            String op = p[0];
            try {
                if ("sleep".equals(op)) {
                    Thread.sleep(Long.parseLong(p[1]));
                    System.out.println("OK sleep");
                } else if ("tapxy".equals(op)) {
                    String[] xy = p[1].split(",");
                    dev().click(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
                    System.out.println("OK tapxy " + p[1]);
                } else if ("back".equals(op)) {
                    dev().pressBack();
                    System.out.println("OK back");
                } else if ("tap".equals(op) || "tapxyof".equals(op)) {
                    UiObject o = find(p[1], p[2]);
                    if (o.waitForExists(7000)) {
                        android.graphics.Rect r = o.getBounds();
                        dev().click(r.centerX(), r.centerY());
                        System.out.println("OK " + op + " " + p[2]);
                    } else {
                        System.out.println("ERR notfound " + p[2]);
                    }
                } else if ("input".equals(op)) {
                    String[] q = line.split("\\|", 4);
                    UiObject o = find(q[1], q[2]);
                    if (o.waitForExists(7000)) {
                        android.graphics.Rect r = o.getBounds();
                        dev().click(r.centerX(), r.centerY());
                        Thread.sleep(200);
                        boolean ok = o.setText(q[3]);
                        Thread.sleep(200);
                        String cur = o.getText();
                        System.out.println((ok ? "OK" : "WARN") + " input text=[" + cur + "]");
                    } else System.out.println("ERR input notfound " + q[2]);
                } else if ("exists".equals(op)) {
                    UiObject o = find(p[1], p[2]);
                    System.out.println((o.exists() ? "YES " : "NO ") + p[2]);
                } else if ("scrolltext".equals(op)) {
                    UiScrollable s = new UiScrollable(new UiSelector().scrollable(true));
                    s.setMaxSearchSwipes(15);
                    try {
                        UiObject o = s.getChildByText(new UiSelector().textContains(p[1]), p[1]);
                        if (o.exists()) {
                            android.graphics.Rect r = o.getBounds();
                            dev().click(r.centerX(), r.centerY());
                            System.out.println("OK scrolltap " + p[1]);
                        } else System.out.println("NO scroll " + p[1]);
                    } catch (Exception e) {
                        System.out.println("ERR scroll " + p[1]);
                    }
                } else if ("swipe".equals(op)) {
                    String[] q = line.split("\\|", 6);
                    dev().swipe(Integer.parseInt(q[1]), Integer.parseInt(q[2]), Integer.parseInt(q[3]), Integer.parseInt(q[4]), Integer.parseInt(q[5]));
                    System.out.println("OK swipe");
                } else if ("home".equals(op)) {
                    dev().pressHome();
                    System.out.println("OK home");
                }
            } catch (Exception e) {
                System.out.println("EXC " + op + " " + e.getMessage());
            }
        }
        br.close();
    }
}
