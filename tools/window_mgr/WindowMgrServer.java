import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WindowMgrServer {
    // displayId -> {left, top, right, bottom, titleBarHeightPx}
    private static final java.util.Map<Integer, int[]> WORK_AREAS = new java.util.HashMap<>();
    private static final int DEFAULT_TITLE_BAR_HEIGHT_PX = 48;

    private static final Pattern DISPLAY_SCRCPY_RE = Pattern.compile(
            "Display\\s+(\\d+)\\s+name=\"scrcpy\".*bounds=\\[0,0\\]\\[(\\d+),(\\d+)\\]");
    private static final Pattern DISPLAY_ANY_RE = Pattern.compile(
            "Display\\s+(\\d+)\\s+name=\"[^\"]*\".*bounds=\\[0,0\\]\\[(\\d+),(\\d+)\\]");
    private static final Pattern ANY_DISPLAY_RE = Pattern.compile(
            "[├└]─\\s+Display\\s+(\\d+)\\s+");
    private static final Pattern TASK_RE = Pattern.compile(
            "Task=(\\d+)\\s+type=standard\\s+mode=(\\S+).*bounds=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");
    private static final Pattern ACT_RE = Pattern.compile(
            "ActivityRecord\\{[^\\}]*\\s+u\\d+\\s+(\\S+)\\s+t(\\d+)\\}");

    private static final class TaskInfo {
        final int taskId;
        String packageName = "";
        String activity = "";
        final int left, top, right, bottom;
        final int windowingMode;
        boolean focused;
        final boolean visible;

        TaskInfo(int taskId, int l, int t, int r, int b, int mode) {
            this.taskId = taskId;
            this.left = l;
            this.top = t;
            this.right = r;
            this.bottom = b;
            this.windowingMode = mode;
            this.visible = (r > l && b > t);
        }
    }

    private static final class DisplayState {
        int displayId = -1;
        int width = 3840;
        int height = 2400;
        int focusedTaskId = -1;
        final List<TaskInfo> tasks = new ArrayList<>();
    }

    public static void main(String[] args) throws Exception {
        int port = 27190;
        for (int i = 0; i < args.length - 1; i++) {
            if ("--port".equals(args[i])) {
                port = Integer.parseInt(args[i + 1]);
            }
        }
        BiometricFocusGuard.start();
        SecureWindowGuard.start();
        ExecutorService pool = Executors.newCachedThreadPool();
        try (ServerSocket server = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))) {
            System.out.println("[window_mgr] listening on 127.0.0.1:" + port);
            System.out.flush();
            while (true) {
                Socket client = server.accept();
                pool.execute(() -> handleClient(client));
            }
        }
    }

    private static void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(5000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String fullPath = parts[1];
            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx > 0 && "content-length".equalsIgnoreCase(line.substring(0, idx).trim())) {
                    contentLength = Integer.parseInt(line.substring(idx + 1).trim());
                }
            }
            String body = "";
            if (contentLength > 0 && contentLength < 65536) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
            String path = fullPath;
            String query = "";
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                query = fullPath.substring(qIdx + 1);
            }

            String resp = route(method, path, query, body);
            writeResponse(s.getOutputStream(), 200, resp);
        } catch (Throwable t) {
            try {
                writeResponse(socket.getOutputStream(), 500,
                        "{\"ok\":false,\"error\":\"" + esc(String.valueOf(t.getMessage())) + "\"}");
            } catch (IOException ignored) {
            }
        }
    }

    private static String route(String method, String path, String query, String body) throws Exception {
        if ("GET".equals(method) && "/health".equals(path)) {
            return "{\"ok\":true,\"version\":\"1\"}";
        }
        if ("GET".equals(method) && "/biometric-guard/status".equals(path)) {
            return BiometricFocusGuard.statusJson();
        }
        if ("GET".equals(method) && "/secure-guard/status".equals(path)) {
            return SecureWindowGuard.statusJson();
        }
        if ("POST".equals(method) && "/display/focus".equals(path)) {
            int did = jsonInt(body, "displayId", -1);
            if (did < 0) return "{\"ok\":false,\"error\":\"invalid displayId\"}";
            String mode = focusDisplay(did);
            boolean ok = !mode.startsWith("error:");
            return "{\"ok\":" + ok + ",\"displayId\":" + did + ",\"mode\":\"" + esc(mode) + "\"}";
        }
        if ("GET".equals(method) && "/state".equals(path)) {
            int reqDisplayId = queryInt(query, "displayId", -1);
            DisplayState st = inspectDisplay(reqDisplayId);
            int wl, wt, wr, wb, tbh;
            synchronized (WORK_AREAS) {
                int[] wa = WORK_AREAS.get(st.displayId);
                if (wa == null || wa[2] <= wa[0] || wa[3] <= wa[1]) {
                    wl = 0; wt = 0; wr = st.width; wb = st.height;
                    tbh = DEFAULT_TITLE_BAR_HEIGHT_PX;
                } else {
                    wl = wa[0]; wt = wa[1]; wr = wa[2]; wb = wa[3];
                    tbh = wa[4];
                }
            }
            StringBuilder sb = new StringBuilder(1024);
            sb.append("{\"ok\":true,\"displayId\":").append(st.displayId)
              .append(",\"displayWidth\":").append(st.width)
              .append(",\"displayHeight\":").append(st.height)
              .append(",\"workArea\":{\"left\":").append(wl)
              .append(",\"top\":").append(wt)
              .append(",\"right\":").append(wr)
              .append(",\"bottom\":").append(wb).append("}")
              .append(",\"titleBarHeightPx\":").append(tbh)
              .append(",\"focusedTaskId\":").append(st.focusedTaskId)
              .append(",\"tasks\":[");
            for (int i = 0; i < st.tasks.size(); i++) {
                TaskInfo t = st.tasks.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"taskId\":").append(t.taskId)
                  .append(",\"packageName\":\"").append(esc(t.packageName)).append("\"")
                  .append(",\"activity\":\"").append(esc(t.activity)).append("\"")
                  .append(",\"bounds\":{\"left\":").append(t.left)
                  .append(",\"top\":").append(t.top)
                  .append(",\"right\":").append(t.right)
                  .append(",\"bottom\":").append(t.bottom).append("}")
                  .append(",\"windowingMode\":").append(t.windowingMode)
                  .append(",\"focused\":").append(t.focused)
                  .append(",\"visible\":").append(t.visible).append("}");
            }
            sb.append("]}");
            return sb.toString();
        }
        if ("POST".equals(method) && "/workarea".equals(path)) {
            int did = jsonInt(body, "displayId", -1);
            int l = jsonInt(body, "left", 0);
            int t = jsonInt(body, "top", 0);
            int r = jsonInt(body, "right", 0);
            int b = jsonInt(body, "bottom", 0);
            int tbh = Math.max(0, jsonInt(body, "titleBarHeightPx", DEFAULT_TITLE_BAR_HEIGHT_PX));
            synchronized (WORK_AREAS) {
                WORK_AREAS.put(did, new int[]{l, t, r, b, tbh});
            }
            return "{\"ok\":true,\"displayId\":" + did
                    + ",\"workArea\":{\"left\":" + l + ",\"top\":" + t + ",\"right\":" + r + ",\"bottom\":" + b + "}"
                    + ",\"titleBarHeightPx\":" + tbh + "}";
        }
        if ("POST".equals(method) && "/settings/overlay-on-settings".equals(path)) {
            boolean enabled = !body.contains("\"enabled\":false") && !body.contains("\"enabled\": false");
            String val = enabled ? "1" : "0";
            String out = runCmd("settings", "put", "secure", "secure_overlay_settings", val);
            return "{\"ok\":true,\"enabled\":" + enabled + ",\"output\":\"" + esc(out.trim()) + "\"}";
        }
        if ("POST".equals(method) && "/display/freeform".equals(path)) {
            int did = jsonInt(body, "displayId", -1);
            if (did < 0) did = inspectDisplay(-1).displayId;
            if (did < 0) return "{\"ok\":false,\"error\":\"no scrcpy display\"}";
            String out = runCmd("cmd", "window", "set-display-windowing-mode", "-d", String.valueOf(did), "5");
            return "{\"ok\":true,\"displayId\":" + did + ",\"output\":\"" + esc(out.trim()) + "\"}";
        }
        if ("POST".equals(method) && "/task/resize".equals(path)) {
            int taskId = jsonInt(body, "taskId", -1);
            int l = jsonInt(body, "left", 0);
            int t = jsonInt(body, "top", 0);
            int r = jsonInt(body, "right", 0);
            int b = jsonInt(body, "bottom", 0);
            if (taskId < 0 || r <= l || b <= t) {
                return "{\"ok\":false,\"error\":\"invalid taskId or bounds\"}";
            }
            String atmErr = invokeAtmResizeTask(taskId, l, t, r, b);
            if (atmErr == null) {
                return "{\"ok\":true,\"mode\":\"atm\",\"taskId\":" + taskId
                        + ",\"bounds\":{\"left\":" + l + ",\"top\":" + t + ",\"right\":" + r + ",\"bottom\":" + b + "}}";
            }
            String out = runCmd("am", "task", "resize",
                    String.valueOf(taskId), String.valueOf(l), String.valueOf(t),
                    String.valueOf(r), String.valueOf(b));
            return "{\"ok\":true,\"mode\":\"am\",\"taskId\":" + taskId
                    + ",\"bounds\":{\"left\":" + l + ",\"top\":" + t + ",\"right\":" + r + ",\"bottom\":" + b + "}"
                    + ",\"atmError\":\"" + esc(atmErr) + "\""
                    + ",\"output\":\"" + esc(out.trim()) + "\"}";
        }
        if ("POST".equals(method) && "/task/focus".equals(path)) {
            int taskId = jsonInt(body, "taskId", -1);
            if (taskId < 0) return "{\"ok\":false,\"error\":\"invalid taskId\"}";
            String err = invokeAtmInt("setFocusedTask", taskId);
            return err == null ? "{\"ok\":true,\"taskId\":" + taskId + "}"
                    : "{\"ok\":false,\"taskId\":" + taskId + ",\"error\":\"" + esc(err) + "\"}";
        }
        if ("POST".equals(method) && "/task/minimize".equals(path)) {
            int taskId = jsonInt(body, "taskId", -1);
            if (taskId < 0) return "{\"ok\":false,\"error\":\"invalid taskId\"}";
            String homePkg = jsonString(body, "homePackage", "");
            int displayId = jsonInt(body, "displayId", -1);
            DisplayState st = inspectDisplay(displayId >= 0 ? displayId : -1);
            if (!homePkg.isEmpty()) {
                int homeIdx = -1;
                int targetIdx = -1;
                for (int i = 0; i < st.tasks.size(); i++) {
                    TaskInfo t = st.tasks.get(i);
                    if (homeIdx < 0 && homePkg.equals(t.packageName)) {
                        homeIdx = i;
                    }
                    if (targetIdx < 0 && t.taskId == taskId) {
                        targetIdx = i;
                    }
                }
                if (homeIdx >= 0 && targetIdx >= 0) {
                    if (targetIdx > homeIdx) {
                        return "{\"ok\":true,\"taskId\":" + taskId + ",\"mode\":\"already_minimized\"}";
                    }
                    TaskInfo homeTask = st.tasks.get(homeIdx);
                    List<Integer> aboveHome = new ArrayList<>();
                    for (int i = 0; i < homeIdx; i++) {
                        TaskInfo t = st.tasks.get(i);
                        if (t.taskId != taskId && t.visible) {
                            aboveHome.add(t.taskId);
                        }
                    }
                    String homeErr = invokeAtmInt("setFocusedTask", homeTask.taskId);
                    if (homeErr == null) {
                        for (int i = aboveHome.size() - 1; i >= 0; i--) {
                            invokeAtmInt("setFocusedTask", aboveHome.get(i));
                        }
                        return "{\"ok\":true,\"taskId\":" + taskId
                                + ",\"mode\":\"behind_home\",\"homeTaskId\":" + homeTask.taskId + "}";
                    }
                }
            }
            String err = invokeAtmInt("moveTaskToBack", taskId);
            if (err == null) {
                return "{\"ok\":true,\"taskId\":" + taskId + ",\"mode\":\"atm\"}";
            }
            int otherId = -1;
            for (TaskInfo t : st.tasks) {
                if (t.taskId != taskId && t.visible) {
                    otherId = t.taskId;
                    break;
                }
            }
            if (otherId > 0) {
                String focusErr = invokeAtmInt("setFocusedTask", otherId);
                if (focusErr == null) {
                    return "{\"ok\":true,\"taskId\":" + taskId + ",\"mode\":\"focus_other\",\"focusedTaskId\":" + otherId + "}";
                }
            }
            if (st.displayId >= 0) {
                runCmd("input", "-d", String.valueOf(st.displayId), "keyevent", "KEYCODE_HOME");
                return "{\"ok\":true,\"taskId\":" + taskId + ",\"mode\":\"display_home\",\"displayId\":" + st.displayId + "}";
            }
            return "{\"ok\":false,\"taskId\":" + taskId + ",\"error\":\"" + esc(err) + "\"}";
        }
        if ("POST".equals(method) && "/task/close".equals(path)) {
            int taskId = jsonInt(body, "taskId", -1);
            if (taskId < 0) return "{\"ok\":false,\"error\":\"invalid taskId\"}";
            String err = invokeAtmInt("removeTask", taskId);
            return err == null ? "{\"ok\":true,\"taskId\":" + taskId + "}"
                    : "{\"ok\":false,\"taskId\":" + taskId + ",\"error\":\"" + esc(err) + "\"}";
        }
        if ("POST".equals(method) && "/task/launch".equals(path)) {
            String pkg = jsonString(body, "packageName", "");
            int did = jsonInt(body, "displayId", -1);
            int mode = jsonInt(body, "windowingMode", 5);
            if (mode != 1 && mode != 5) mode = 5;
            if (did < 0) did = inspectDisplay(-1).displayId;
            if (pkg.isEmpty() || did < 0) {
                return "{\"ok\":false,\"error\":\"invalid packageName or displayId\"}";
            }
            String resolved = runCmd("cmd", "package", "resolve-activity", "--brief",
                    "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER", pkg);
            String component = "";
            for (String ln : resolved.split("\\r?\\n")) {
                String tr = ln.trim();
                if (tr.contains("/") && !tr.startsWith("priority=")) {
                    component = tr;
                }
            }
            String modeStr = String.valueOf(mode);
            String out;
            if (!component.isEmpty()) {
                out = runCmd("am", "start", "--display", String.valueOf(did),
                        "--windowingMode", modeStr,
                        "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER",
                        "-n", component);
            } else if (mode == 1) {
                out = runCmd("am", "start", "--display", String.valueOf(did),
                        "--windowingMode", modeStr, "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.HOME", pkg);
            } else {
                out = runCmd("am", "start", "--display", String.valueOf(did),
                        "--windowingMode", modeStr, "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER", pkg);
            }
            int resizedTaskId = -1;
            if (mode == 1) {
                resizedTaskId = resizePackageToWorkArea(did, pkg);
            }
            return "{\"ok\":true,\"packageName\":\"" + esc(pkg) + "\",\"component\":\"" + esc(component)
                    + "\",\"displayId\":" + did + ",\"windowingMode\":" + mode
                    + ",\"resizedTaskId\":" + resizedTaskId
                    + ",\"output\":\"" + esc(out.trim()) + "\"}";
        }
        return "{\"ok\":false,\"error\":\"not found\"}";
    }

    private static int resizePackageToWorkArea(int did, String pkg) {
        int[] delaysMs = new int[]{150, 200, 250};
        for (int delayMs : delaysMs) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return -1;
            }
            try {
                DisplayState st = inspectDisplay(did);
                if (st.displayId < 0) continue;
                int wl, wt, wr, wb;
                synchronized (WORK_AREAS) {
                    int[] wa = WORK_AREAS.get(did);
                    if (wa == null || wa[2] <= wa[0] || wa[3] <= wa[1]) {
                        wl = 0; wt = 0; wr = st.width; wb = st.height;
                    } else {
                        wl = wa[0]; wt = wa[1]; wr = wa[2]; wb = wa[3];
                    }
                }
                for (TaskInfo t : st.tasks) {
                    if (pkg.equals(t.packageName)) {
                        if (t.left != wl || t.top != wt || t.right != wr || t.bottom != wb) {
                            runCmd("am", "task", "resize",
                                    String.valueOf(t.taskId), String.valueOf(wl), String.valueOf(wt),
                                    String.valueOf(wr), String.valueOf(wb));
                        }
                        return t.taskId;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    private static DisplayState inspectDisplay(int reqDisplayId) throws Exception {
        String dump = runCmd("dumpsys", "activity", "containers");
        String[] lines = dump.split("\\r?\\n");
        int bestId = -1;
        int bestStart = -1;
        int bestW = 3840;
        int bestH = 2400;
        for (int i = 0; i < lines.length; i++) {
            Matcher m = reqDisplayId >= 0 ? DISPLAY_ANY_RE.matcher(lines[i]) : DISPLAY_SCRCPY_RE.matcher(lines[i]);
            if (m.find()) {
                int id = Integer.parseInt(m.group(1));
                if (reqDisplayId >= 0 ? (id == reqDisplayId) : (id > bestId)) {
                    bestId = id;
                    bestStart = i;
                    bestW = Integer.parseInt(m.group(2));
                    bestH = Integer.parseInt(m.group(3));
                }
            }
        }
        DisplayState st = new DisplayState();
        if (bestStart < 0) return st;
        st.displayId = bestId;
        st.width = bestW;
        st.height = bestH;

        Map<Integer, TaskInfo> byId = new LinkedHashMap<>();
        for (int i = bestStart + 1; i < lines.length; i++) {
            String ln = lines[i];
            Matcher dm = ANY_DISPLAY_RE.matcher(ln);
            if (dm.find() && Integer.parseInt(dm.group(1)) != bestId) {
                break;
            }
            Matcher tm = TASK_RE.matcher(ln);
            if (tm.find()) {
                int tid = Integer.parseInt(tm.group(1));
                String modeStr = tm.group(2);
                int mode = "FREEFORM".equalsIgnoreCase(modeStr) ? 5
                        : ("fullscreen".equalsIgnoreCase(modeStr) ? 1 : 0);
                TaskInfo ti = new TaskInfo(tid,
                        Integer.parseInt(tm.group(3)), Integer.parseInt(tm.group(4)),
                        Integer.parseInt(tm.group(5)), Integer.parseInt(tm.group(6)), mode);
                byId.putIfAbsent(tid, ti);
                continue;
            }
            Matcher am = ACT_RE.matcher(ln);
            if (am.find()) {
                String comp = am.group(1);
                int tid = Integer.parseInt(am.group(2));
                TaskInfo ti = byId.get(tid);
                if (ti != null && ti.activity.isEmpty()) {
                    ti.activity = comp;
                    int slash = comp.indexOf('/');
                    ti.packageName = slash > 0 ? comp.substring(0, slash) : comp;
                }
            }
        }
        String activitiesDump = runCmd("dumpsys", "activity", "activities");
        int focusedId = parseFocusedTaskIdForDisplay(activitiesDump, bestId);
        if (focusedId > 0) {
            st.focusedTaskId = focusedId;
            for (TaskInfo ti : byId.values()) {
                ti.focused = (ti.taskId == focusedId);
                st.tasks.add(ti);
            }
        } else {
            boolean first = true;
            for (TaskInfo ti : byId.values()) {
                if (first) {
                    ti.focused = true;
                    st.focusedTaskId = ti.taskId;
                    first = false;
                }
                st.tasks.add(ti);
            }
        }
        return st;
    }

    private static final Pattern TOP_RESUMED_TASK_RE = Pattern.compile(
            "topResumedActivity=ActivityRecord\\{[^}]*\\st(\\d+)\\}");

    // dumpsys activity activities の Display #<displayId> セクションから topResumedActivity のタスク ID を求める
    private static int parseFocusedTaskIdForDisplay(String activitiesDump, int displayId) {
        String[] lines = activitiesDump.split("\\r?\\n");
        boolean inSection = false;
        for (String ln : lines) {
            String trimmed = ln.trim();
            if (!inSection) {
                if (trimmed.startsWith("Display #" + displayId + " (")) {
                    inSection = true;
                }
                continue;
            }
            if (trimmed.startsWith("Display #")) {
                break;
            }
            Matcher m = TOP_RESUMED_TASK_RE.matcher(ln);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        }
        return -1;
    }

    private static final Pattern FOCUSED_DISPLAY_RE = Pattern.compile("FocusedDisplayId:\\s*(\\d+)");
    private static final Pattern ANY_TASK_RE = Pattern.compile("Task=(\\d+)\\s+type=(?:standard|home)\\b");

    static int getFocusedDisplayId() {
        try {
            String dump = runCmd("dumpsys", "input");
            Matcher m = FOCUSED_DISPLAY_RE.matcher(dump);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    static String focusDisplay(int displayId) {
        String err = invokeAtmInt("focusTopTask", displayId);
        if (err == null) {
            return "focusTopTask";
        }
        int topTaskId = findTopTaskIdOnDisplay(displayId);
        if (topTaskId > 0) {
            String setErr = invokeAtmInt("setFocusedTask", topTaskId);
            if (setErr == null) {
                return "setFocusedTask:" + topTaskId;
            }
            return "error:focusTopTask=" + err + ";setFocusedTask=" + setErr;
        }
        return "error:focusTopTask=" + err + ";noTopTaskOnDisplay=" + displayId;
    }

    private static int findTopTaskIdOnDisplay(int targetDisplayId) {
        try {
            String dump = runCmd("dumpsys", "activity", "containers");
            String[] lines = dump.split("\\r?\\n");
            boolean inTarget = false;
            for (String ln : lines) {
                Matcher dm = ANY_DISPLAY_RE.matcher(ln);
                if (dm.find()) {
                    int id = Integer.parseInt(dm.group(1));
                    if (inTarget && id != targetDisplayId) {
                        break;
                    }
                    if (id == targetDisplayId) {
                        inTarget = true;
                        continue;
                    }
                }
                if (inTarget) {
                    Matcher tm = ANY_TASK_RE.matcher(ln);
                    if (tm.find()) {
                        return Integer.parseInt(tm.group(1));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static volatile Object cachedAtm;

    private static Object getAtm() throws Exception {
        Object atm = cachedAtm;
        if (atm != null) return atm;
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object binder = sm.getMethod("getService", String.class).invoke(null, "activity_task");
        if (binder == null) return null;
        Class<?> ibinder = Class.forName("android.os.IBinder");
        Class<?> stub = Class.forName("android.app.IActivityTaskManager$Stub");
        atm = stub.getMethod("asInterface", ibinder).invoke(null, binder);
        cachedAtm = atm;
        return atm;
    }

    private static String invokeAtmResizeTask(int taskId, int l, int t, int r, int b) {
        try {
            Object atm = getAtm();
            if (atm == null) return "activity_task service null";
            Class<?> rectCls = Class.forName("android.graphics.Rect");
            Object rect = rectCls.getConstructor(int.class, int.class, int.class, int.class)
                    .newInstance(l, t, r, b);
            Method m = atm.getClass().getMethod("resizeTask", int.class, rectCls, int.class);
            m.invoke(atm, taskId, rect, 1);
            return null;
        } catch (Throwable th) {
            cachedAtm = null;
            Throwable c = th.getCause() != null ? th.getCause() : th;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }

    private static String invokeAtmInt(String methodName, int arg) {
        try {
            Object atm = getAtm();
            if (atm == null) return "activity_task service null";
            Method m = atm.getClass().getMethod(methodName, int.class);
            m.invoke(atm, arg);
            return null;
        } catch (Throwable t) {
            cachedAtm = null;
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }

    private static String invokeAmInt(String methodName, int arg) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = sm.getMethod("getService", String.class).invoke(null, "activity");
            if (binder == null) return "activity service null";
            Class<?> ibinder = Class.forName("android.os.IBinder");
            Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
            Object am = stub.getMethod("asInterface", ibinder).invoke(null, binder);
            Method m = am.getClass().getMethod(methodName, int.class);
            m.invoke(am, arg);
            return null;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }

    static String runCmd(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String ln;
            while ((ln = br.readLine()) != null) {
                sb.append(ln).append('\n');
            }
        }
        p.waitFor(5, TimeUnit.SECONDS);
        return sb.toString();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                byte[] b = baos.toByteArray();
                int len = (prev == '\r' && b.length > 0) ? b.length - 1 : b.length;
                return new String(b, 0, len, StandardCharsets.UTF_8);
            }
            baos.write(c);
            prev = c;
        }
        if (baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeResponse(OutputStream out, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static int queryInt(String query, String key, int def) {
        if (query == null || query.isEmpty()) return def;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return Integer.parseInt(pair.substring(eq + 1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return def;
    }

    private static int jsonInt(String body, String key, int def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(body);
        return m.find() ? Integer.parseInt(m.group(1)) : def;
    }

    private static String jsonString(String body, String key, String def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
        return m.find() ? m.group(1) : def;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}