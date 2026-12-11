package local.minio.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class StorageLocation {
    private static final String PRIVATE = "private";
    private static final String SHARED = "shared";
    private static final String FOLDER = "MinIO-Android";
    private static final String MARKER = ".minio-android-storage";

    final String id;
    final String label;
    final File directory;
    final String displayPath;
    private final File volumeRoot;

    private StorageLocation(String id, String label, File directory, String displayPath, File volumeRoot) {
        this.id = id;
        this.label = label;
        this.directory = directory;
        this.displayPath = displayPath;
        this.volumeRoot = volumeRoot;
    }

    static boolean supportsSharedStorage() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    static boolean hasSharedAccess() {
        return supportsSharedStorage() && Environment.isExternalStorageManager();
    }

    boolean isShared() {
        return !PRIVATE.equals(id);
    }

    boolean canStart() {
        return directory != null && (!isShared() || hasSharedAccess());
    }

    String problem() {
        if (isShared() && !hasSharedAccess()) {
            return "请在「存储位置」中授予文件访问权限";
        }
        return label + " 未连接或不可写，请重新连接磁盘或切换存储位置";
    }

    static List<StorageLocation> available(Context context) {
        List<StorageLocation> locations = new ArrayList<>();
        File privateDirectory = new File(context.getFilesDir(), "minio-data");
        locations.add(new StorageLocation(PRIVATE, "应用私有存储", privateDirectory, privateDirectory.getPath(), null));
        if (!supportsSharedStorage()) {
            return locations;
        }

        StorageManager manager = context.getSystemService(StorageManager.class);
        for (StorageVolume volume : manager.getStorageVolumes()) {
            String id = volumeId(volume);
            File root = volume.getDirectory();
            if (id == null || root == null || !Environment.MEDIA_MOUNTED.equals(volume.getState())) {
                continue;
            }
            String label = volume.isPrimary() ? "手机共享存储" : volume.getDescription(context);
            File parent = volume.isPrimary() ? new File(root, "Documents") : root;
            File directory = new File(parent, FOLDER);
            locations.add(new StorageLocation(id, label, directory, directory.getPath(), root));
        }
        return locations;
    }

    boolean matches(StorageVolume volume) {
        return id.equals(volumeId(volume));
    }

    private static String volumeId(StorageVolume volume) {
        return volume.isPrimary() ? SHARED : volume.getUuid();
    }

    static StorageLocation find(Context context, String id) {
        for (StorageLocation location : available(context)) {
            if (location.id.equals(id)) {
                return location;
            }
        }
        return null;
    }

    static StorageLocation selected(Context context) {
        SharedPreferences prefs = preferences(context);
        String id = prefs.getString("storage_id", PRIVATE);
        StorageLocation location = find(context, id);
        if (location != null) {
            return location;
        }
        return new StorageLocation(id, prefs.getString("storage_label", "所选磁盘"), null,
                prefs.getString("storage_path", ""), null);
    }

    boolean save(Context context) {
        return preferences(context).edit()
                .putString("storage_id", id)
                .putString("storage_label", label)
                .putString("storage_path", displayPath)
                .commit();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("minio", Context.MODE_PRIVATE);
    }

    File prepareDirectory() throws IOException {
        if (!canStart()) {
            throw new IOException(problem());
        }
        if (isShared()) {
            String root = volumeRoot.getCanonicalPath() + File.separator;
            if (!directory.getCanonicalPath().startsWith(root)) {
                throw new IOException("存储目录必须位于所选磁盘上");
            }
            if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(volumeRoot))) {
                throw new IOException(problem());
            }
        }
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("无法创建存储目录：" + displayPath);
        }
        if (isShared()) {
            claimSharedDirectory();
        }
        return directory;
    }

    private void claimSharedDirectory() throws IOException {
        File marker = new File(directory, MARKER);
        if (!marker.isFile()) {
            String[] entries = directory.list();
            if (entries == null) {
                throw new IOException("无法读取存储目录：" + displayPath);
            }
            if (entries.length != 0) {
                throw new IOException("存储目录已有其他文件，请先将它们移到别处：" + displayPath);
            }
            if (!marker.createNewFile()) {
                throw new IOException("无法初始化存储目录：" + displayPath);
            }
        }
        if (!directory.canWrite()) {
            throw new IOException("存储目录不可写：" + displayPath);
        }
    }
}
