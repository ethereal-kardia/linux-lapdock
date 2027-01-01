import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class BiometricFocusGuard {
    private static final long SESSION_TTL_MS = 60_000L;
    private static final long RESTORE_DELAY_MS = 150L;

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final ScheduledExecutorService RESTORE_EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "biometric-focus-restore");
                t.setDaemon(true);
                return t;
            });

    private static volatile boolean running = false;
    private static volatile boolean guardedActive = false;
    private static volatile int savedVirtualDisplayId = -1;
    private static volatile long savedAtMs = 0L;

    private static volatile int shiftToDisplay0Count = 0;
    private static volatile int restoreCount = 0;
    private static volatile String lastShiftMode = "";
    private static volatile String lastRestoreMode = "";
    private static volatile long lastShiftAtMs = 0L;
    private static volatile long lastRestoreAtMs = 0L;
    private static volatile String lastError = "";

    private BiometricFocusGuard() {
    }

    static void start() {
        if (!STARTED.compareAndSet(false, true)) return;
        Thread watcher = new Thread(BiometricFocusGuard::watchLoop, "biometric-focus-guard");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static void watchLoop() {
        running = true;
        while (running) {
            Process proc = null;
            try {
                proc = new ProcessBuilder(
                        "logcat", "-v", "brief", "-T", "1",
                        "-s",
                        "BiometricSysUiManager:D",
                        "BiometricService:D",
                        "BiometricService/AuthSession:D",
                        "BSS_BiometricPromptClient:I"
                ).redirectErrorStream(true).start();

                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        handleLogLine(line);
                    }
                }
                proc.waitFor(2, TimeUnit.SECONDS);
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            } finally {
                if (proc != null) {
                    proc.destroyForcibly();
                }
            }
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        running = false;
    }

    static void handleLogLine(String line) {
        if (line == null || line.isEmpty()) return;

        boolean isStart = (line.contains("BiometricSysUiManager") && line.contains("bind: started"))
                || (line.contains("BiometricService") && line.contains("handleOnDialogAnimatedIn"));
        if (isStart) {
            onBiometricStart();
            return;
        }

        boolean isEnd = line.contains("addAuthToken:")
                || (line.contains("BiometricSysUiManager") && line.contains("unBind: started"))
                || (line.contains("BSS_BiometricPromptClient") && line.contains("onUserCancel:"));
        if (isEnd) {
            onBiometricEnd();
        }
    }

    private static synchronized void onBiometricStart() {
        int curDisplay = WindowMgrServer.getFocusedDisplayId();
        if (curDisplay <= 0) {
            return;
        }
        savedVirtualDisplayId = curDisplay;
        savedAtMs = System.currentTimeMillis();
        guardedActive = true;
        String mode = WindowMgrServer.focusDisplay(0);
        shiftToDisplay0Count++;
        lastShiftMode = mode;
        lastShiftAtMs = System.currentTimeMillis();
        System.out.println("[biometric-guard] shifted focus display " + curDisplay + " -> 0 (" + mode + ")");
        System.out.flush();
    }

    private static synchronized void onBiometricEnd() {
        if (!guardedActive) return;
        int restoreDid = savedVirtualDisplayId;
        long ageMs = System.currentTimeMillis() - savedAtMs;
        guardedActive = false;
        savedVirtualDisplayId = -1;
        if (restoreDid <= 0 || ageMs > SESSION_TTL_MS) {
            return;
        }
        RESTORE_EXEC.schedule(() -> {
            String mode = WindowMgrServer.focusDisplay(restoreDid);
            restoreCount++;
            lastRestoreMode = mode;
            lastRestoreAtMs = System.currentTimeMillis();
            System.out.println("[biometric-guard] restored focus display 0 -> " + restoreDid + " (" + mode + ")");
            System.out.flush();
        }, RESTORE_DELAY_MS, TimeUnit.MILLISECONDS);
    }

    static String statusJson() {
        return "{\"ok\":true"
                + ",\"running\":" + running
                + ",\"guardedActive\":" + guardedActive
                + ",\"savedVirtualDisplayId\":" + savedVirtualDisplayId
                + ",\"shiftToDisplay0Count\":" + shiftToDisplay0Count
                + ",\"restoreCount\":" + restoreCount
                + ",\"lastShiftMode\":\"" + WindowMgrServer.esc(lastShiftMode) + "\""
                + ",\"lastRestoreMode\":\"" + WindowMgrServer.esc(lastRestoreMode) + "\""
                + ",\"lastShiftAtMs\":" + lastShiftAtMs
                + ",\"lastRestoreAtMs\":" + lastRestoreAtMs
                + ",\"lastError\":\"" + WindowMgrServer.esc(lastError) + "\""
                + "}";
    }
}