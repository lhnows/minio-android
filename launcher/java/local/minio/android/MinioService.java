package local.minio.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class MinioService extends Service {
    static final String START = "local.minio.android.START";
    static final String STOP = "local.minio.android.STOP";
    private static final String CHANNEL = "minio-service";
    private static final String CHILD_PID = "minio-child-pid=";
    private static final int MAX_ENGINE_RESTARTS = 3;
    private static final long STABLE_ENGINE_MS = 60_000;

    enum State { STOPPED, STARTING, READY, STOPPING, ERROR }
    static volatile State state = State.STOPPED;
    static volatile String detail = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object processLock = new Object();
    private boolean stopRequested;
    private boolean engineWasReady;
    private long readySince;
    private String storageFailure = "";
    private volatile StorageLocation activeStorage;
    private StorageManager.StorageVolumeCallback volumeCallback;
    private Process process;
    private int childPid;
    private Thread worker;
    private PowerManager.WakeLock wakeLock;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action)) {
            Settings.setServerRequested(this, false);
            requestStop();
            return START_NOT_STICKY;
        }
        if (worker != null) {
            return state == State.STOPPING ? START_NOT_STICKY : START_STICKY;
        }
        if (!START.equals(action) && !Settings.wantsServer(this)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "MinIO 服务", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, buildNotification());
        Settings.setServerRequested(this, true);
        detail = "";
        state = State.STARTING;
        holdWakeLock();
        watchStorage();
        worker = new Thread(this::serve, "minio-server");
        worker.start();
        return START_STICKY;
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, MinioService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("MinIO").setContentText("S3 服务")
                .setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
    }

    private void serve() {
        int restarts = 0;
        String problem;
        while (true) {
            problem = runEngine();
            synchronized (processLock) {
                if (stopRequested || !engineWasReady) {
                    break;
                }
                if (readySince != 0 && SystemClock.elapsedRealtime() - readySince >= STABLE_ENGINE_MS) {
                    restarts = 0;
                }
                readySince = 0;
                if (restarts == MAX_ENGINE_RESTARTS) {
                    break;
                }
                detail = "MinIO 意外退出，正在恢复";
                state = State.STARTING;
                try {
                    processLock.wait(2_000L << restarts);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (stopRequested) {
                    break;
                }
                restarts++;
            }
        }

        String outcome = problem;
        main.post(() -> {
            synchronized (processLock) {
                if (!stopRequested) {
                    Settings.setServerRequested(this, false);
                }
                detail = storageFailure.isEmpty() ? (stopRequested ? "" : outcome) : storageFailure;
                state = stopRequested && storageFailure.isEmpty() ? State.STOPPED : State.ERROR;
            }
            releaseWakeLock();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        });
    }

    private String runEngine() {
        String problem = "";
        Process child = null;
        try {
            activeStorage = StorageLocation.selected(this);
            File data = activeStorage.prepareDirectory();

            File executable = new File(getApplicationInfo().nativeLibraryDir, "libminio.so");
            ProcessBuilder command = new ProcessBuilder("/system/bin/sh", "-c",
                    "printf 'minio-child-pid=%s\\n' \"$$\"; exec \"$@\"", "minio",
                    executable.getAbsolutePath(), "server",
                    "--address", ":" + Settings.API_PORT,
                    "--console-address", ":" + Settings.CONSOLE_PORT, data.getAbsolutePath())
                    .directory(getFilesDir()).redirectErrorStream(true);
            command.environment().put("HOME", getFilesDir().getAbsolutePath());
            command.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
            command.environment().put("MINIO_ROOT_USER", Settings.USER);
            command.environment().put("MINIO_ROOT_PASSWORD", Settings.password(this));
            command.environment().put("MINIO_UPDATE", "off");
            command.environment().put("MINIO_ANDROID_LOCAL_IPS", String.join(",", Settings.lanAddresses(this)));

            synchronized (processLock) {
                if (stopRequested) {
                    return "";
                }
                child = command.start();
                process = child;
            }
            Process running = child;
            new Thread(() -> waitUntilReady(running), "minio-health").start();

            try (BufferedReader output = new BufferedReader(
                    new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = output.readLine()) != null; ) {
                    if (line.startsWith(CHILD_PID)) {
                        synchronized (processLock) {
                            childPid = Integer.parseInt(line.substring(CHILD_PID.length()));
                            if (stopRequested) {
                                signalStop(child);
                            }
                        }
                    } else if (line.startsWith("FATAL") || line.startsWith("ERROR")) {
                        problem = line;
                        Log.w("MinioService", line);
                    }
                }
            }
            int exitCode = child.waitFor();
            synchronized (processLock) {
                if (stopRequested) {
                    Log.i("MinioService", "MinIO stopped, exit code " + exitCode);
                }
            }
            if (problem.isEmpty()) {
                problem = "MinIO 已退出，退出码 " + exitCode;
            }
        } catch (IOException | IllegalStateException | SecurityException error) {
            problem = error.getMessage();
            Log.w("MinioService", "MinIO startup failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            problem = "MinIO 进程等待被中断";
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
            }
            synchronized (processLock) {
                process = null;
                childPid = 0;
            }
        }
        return problem;
    }

    private void waitUntilReady(Process child) {
        try {
            while (child.isAlive() && state == State.STARTING) {
                if (endpointResponds(Settings.API_PORT, "/minio/health/ready")
                        && endpointResponds(Settings.CONSOLE_PORT, "/")) {
                    synchronized (processLock) {
                        if (!stopRequested && process == child) {
                            engineWasReady = true;
                            readySince = SystemClock.elapsedRealtime();
                            detail = "";
                            state = State.READY;
                        }
                    }
                    return;
                }
                Thread.sleep(350);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean endpointResponds(int port, String path) {
        HttpURLConnection request = null;
        try {
            request = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
            request.setConnectTimeout(750);
            request.setReadTimeout(750);
            return request.getResponseCode() == 200;
        } catch (IOException ignored) {
            return false;
        } finally {
            if (request != null) {
                request.disconnect();
            }
        }
    }

    private void requestStop() {
        requestStop("");
    }

    private void requestStop(String storageFailure) {
        synchronized (processLock) {
            if (stopRequested) {
                return;
            }
            stopRequested = true;
            this.storageFailure = storageFailure;
            processLock.notifyAll();
            if (state == State.STARTING || state == State.READY) {
                state = State.STOPPING;
            }
            Process running = process;
            if (running != null) {
                if (childPid > 0) {
                    signalStop(running);
                }
                main.postDelayed(() -> {
                    synchronized (processLock) {
                        if (process == running && running.isAlive()) {
                            running.destroyForcibly();
                        }
                    }
                }, 15_000);
            }
        }
        if (worker == null) {
            stopSelf();
        }
    }

    private void watchStorage() {
        if (!StorageLocation.supportsSharedStorage()) {
            return;
        }
        volumeCallback = new StorageManager.StorageVolumeCallback() {
            @Override
            public void onStateChanged(StorageVolume volume) {
                StorageLocation location = activeStorage;
                if (location != null && location.isShared() && location.matches(volume)
                        && !Environment.MEDIA_MOUNTED.equals(volume.getState())) {
                    Settings.setServerRequested(MinioService.this, false);
                    requestStop("所选存储已断开或变为只读，MinIO 已停止");
                }
            }
        };
        getSystemService(StorageManager.class).registerStorageVolumeCallback(getMainExecutor(), volumeCallback);
    }

    private void holdWakeLock() {
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MinIO:server");
        wakeLock.acquire();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }

    // Use a signal without closing stdout while MinIO flushes and shuts down.
    private void signalStop(Process child) {
        if (!child.isAlive()) {
            return;
        }
        try {
            Os.kill(childPid, OsConstants.SIGTERM);
        } catch (ErrnoException error) {
            Log.w("MinioService", "Could not send SIGTERM", error);
            child.destroy();
        }
    }

    @Override
    public void onDestroy() {
        if (volumeCallback != null) {
            getSystemService(StorageManager.class).unregisterStorageVolumeCallback(volumeCallback);
        }
        requestStop();
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
