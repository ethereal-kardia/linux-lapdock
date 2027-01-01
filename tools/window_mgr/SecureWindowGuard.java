import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 仮想ディスプレイ上に FLAG_SECURE の可視ウィンドウが現れたら、そのタスクを display 0
 * へ移動し、保護が解除されたら元のディスプレイへ戻す。
 */
final class SecureWindowGuard {
    private static final long POLL_MS = 800L;
    private static final long SETTLE_MS = 2500L;
    private static final int CLEAR_STREAK = 2;
    private static final long REMOVE_COOLDOWN_MS = 4000L;
    private static final long FLAG_SECURE = 0x2000L;

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile boolean running = false;

    private static final Pattern HEADER_RE =
            Pattern.compile("Window #\\d+ Window\\{[0-9a-f]+ u\\d+ ([^\\s}]+)\\}");
    private static final Pattern DISPLAY_TASK_RE =
            Pattern.compile("mDisplayId=(-?\\d+)\\s+taskId=(-?\\d+)");
    private static final Pattern FL_RE =
            Pattern.compile("^\\s*fl=([0-9a-fA-F]+)");

    private static final class Win {
        String component = "";
        int displayId = -1;
        int taskId = -1;
        boolean secure = false;
        boolean visible = false;
    }

    private static final class Moved {
        final int srcDisplayId;
        final long movedAtMs;
        int clearStreak = 0;

        Moved(int srcDisplayId, long movedAtMs) {
            this.srcDisplayId = srcDisplayId;
            this.movedAtMs = movedAtMs;
        }
    }

    private static final Map<Integer, Moved> movedTasks = new LinkedHashMap<>();
    private static final Map<Integer, Long> lastMoveBackAtMs = new HashMap<>();
    private static volatile int moveCount = 0;
    private static volatile int returnCount = 0;
    private static volatile int trackedCount = 0;
    private static volatile int lastTaskId = -1;
    private static volatile String lastPackage = "";
    private static volatile long lastActionAtMs = 0L;
    private static volatile String lastError = "";

    private SecureWindowGuard() {
    }

    static void start() {
        if (!STARTED.compareAndSet(false, true)) return;
        Thread t = new Thread(SecureWindowGuard::loop, "secure-window-guard");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        running = true;
        while (running) {
            try {
                pollOnce();
            } catch (Throwable th) {
                lastError = th.getClass().getSimpleName() + ": " + String.valueOf(th.getMessage());
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        running = false;
    }

    private static List<Win> parseWindows(String dump) {
        List<Win> out = new ArrayList<>();
        Win cur = null;
        for (String line : dump.split("\\r?\\n")) {
            Matcher hm = HEADER_RE.matcher(line);
            if (hm.find()) {
                cur = new Win();
                cur.component = hm.group(1);
                out.add(cur);
                continue;
            }
            if (cur == null) continue;
            Matcher dt = DISPLAY_TASK_RE.matcher(line);
            if (dt.find()) {
                cur.displayId = Integer.parseInt(dt.group(1));
                cur.taskId = Integer.parseInt(dt.group(2));
                continue;
            }
            Matcher fm = FL_RE.matcher(line);
            if (fm.find()) {
                try {
                    long fl = Long.parseLong(fm.group(1), 16);
                    if ((fl & FLAG_SECURE) != 0) cur.secure = true;
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (line.contains("isVisible=true")) cur.visible = true;
        }
        return out;
    }

    private static void pollOnce() throws Exception {
        String dump = WindowMgrServer.runCmd("dumpsys", "window", "windows");
        List<Win> wins = parseWindows(dump);
        long now = System.currentTimeMillis();

        Map<Integer, List<Win>> byTask = new LinkedHashMap<>();
        for (Win w : wins) {
            if (w.taskId <= 0) continue;
            List<Win> l = byTask.get(w.taskId);
            if (l == null) {
                l = new ArrayList<>();
                byTask.put(w.taskId, l);
            }
            l.add(w);
        }

        Set<Integer> secureOnVirtual = new LinkedHashSet<>();
        Map<Integer, String> compByTask = new HashMap<>();
        Map<Integer, Integer> srcDisplayByTask = new HashMap<>();
        for (Win w : wins) {
            if (w.taskId <= 0 || !w.visible || !w.secure || w.displayId <= 0) continue;
            secureOnVirtual.add(w.taskId);
            compByTask.put(w.taskId, w.component);
            srcDisplayByTask.put(w.taskId, w.displayId);
        }

        for (Integer tid : secureOnVirtual) {
            Moved tracked = movedTasks.get(tid);
            if (tracked == null) {
                Long backAt = lastMoveBackAtMs.get(tid);
                if (backAt != null && now - backAt < REMOVE_COOLDOWN_MS) continue;
            } else if (now - tracked.movedAtMs < SETTLE_MS) {
                continue;
            }
            String comp = compByTask.get(tid);
            int src = srcDisplayByTask.get(tid);
            if (comp == null) comp = "";
            String out = WindowMgrServer.runCmd("am", "display", "move-stack",
                    String.valueOf(tid), "0").trim();
            if (out.contains("Error") || out.contains("Exception")) {
                lastError = "move-stack " + tid + ": " + out;
                continue;
            }
            if (tracked == null) {
                movedTasks.put(tid, new Moved(src, now));
                trackedCount = movedTasks.size();
                moveCount++;
                lastTaskId = tid;
                lastPackage = comp;
                lastActionAtMs = now;
                System.out.println("[secure-guard] moved task " + tid + " (" + comp
                        + ") display " + src + " -> 0");
                System.out.flush();
                notifyOverlay("🔒 保護コンテンツをスマートフォン本体へ移動しました");
            }
        }

        Iterator<Map.Entry<Integer, Moved>> it = movedTasks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Moved> e = it.next();
            int tid = e.getKey();
            Moved m = e.getValue();
            if (now - m.movedAtMs < SETTLE_MS) continue;
            boolean stillSecure = false;
            List<Win> l = byTask.get(tid);
            if (l != null) {
                for (Win w : l) {
                    if (w.visible && w.secure) {
                        stillSecure = true;
                        break;
                    }
                }
            }
            if (stillSecure) {
                m.clearStreak = 0;
                continue;
            }
            m.clearStreak++;
            if (m.clearStreak < CLEAR_STREAK) continue;
            it.remove();
            trackedCount = movedTasks.size();
            lastMoveBackAtMs.put(tid, now);
            String out = WindowMgrServer.runCmd("am", "display", "move-stack",
                    String.valueOf(tid), String.valueOf(m.srcDisplayId)).trim();
            if (out.contains("Error") || out.contains("Exception")) {
                lastError = "return-stack " + tid + ": " + out;
                continue;
            }
            returnCount++;
            lastTaskId = tid;
            lastActionAtMs = now;
            System.out.println("[secure-guard] returned task " + tid
                    + " display 0 -> " + m.srcDisplayId);
            System.out.flush();
            notifyOverlay("↩ 保護解除でラップトップ側へ戻しました");
        }
    }

    private static void notifyOverlay(String text) {
        try {
            WindowMgrServer.runCmd("am", "broadcast",
                    "-a", "dev.ethereal.lapdock.ACTION_SHOW_NOTICE",
                    "--es", "text", text);
        } catch (Throwable ignored) {
        }
    }

    static String statusJson() {
        return "{\"ok\":true"
                + ",\"running\":" + running
                + ",\"moveCount\":" + moveCount
                + ",\"returnCount\":" + returnCount
                + ",\"trackedCount\":" + trackedCount
                + ",\"lastTaskId\":" + lastTaskId
                + ",\"lastPackage\":\"" + WindowMgrServer.esc(lastPackage) + "\""
                + ",\"lastActionAtMs\":" + lastActionAtMs
                + ",\"lastError\":\"" + WindowMgrServer.esc(lastError) + "\""
                + "}";
    }
}