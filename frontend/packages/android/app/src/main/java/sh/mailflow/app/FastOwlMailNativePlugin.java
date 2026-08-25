package sh.mailflow.app;

import android.Manifest;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;
import android.webkit.WebView;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLDecoder;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

@CapacitorPlugin(
    name = "FastOwlMailNative",
    permissions = {
        @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
    }
)
public class FastOwlMailNativePlugin extends Plugin {
    private static final String TAG = "FastOwlMailNativePlugin";

    // SharedPreferences keys
    private static final String PREFS_NAME = "fastowlmail-prefs";
    private static final String PREF_HOST = "host";
    private static final String PREF_INTENT_SECRET = "intentSecret";

    // Native action names
    static final String ACTION_OPEN_MESSAGE = "fastowlmail.OPEN_MESSAGE";
    static final String ACTION_REPLY_MESSAGE = "fastowlmail.REPLY_MESSAGE";
    static final String ACTION_DELETE_MESSAGE = "fastowlmail.DELETE_MESSAGE";
    static final String ACTION_STAR_MESSAGE = "fastowlmail.STAR_MESSAGE";
    static final String ACTION_COMPOSE = "fastowlmail.COMPOSE";
    static final String ACTION_SYNC = "fastowlmail.SYNC";
    static final String ACTION_INSTALL_UPDATE = "fastowlmail.INSTALL_UPDATE";

    // Intent extras
    private static final String EXTRA_INTENT_SECRET = "fastowlmail.intentSecret";
    private static final String EXTRA_MESSAGE_ID = "fastowlmail.messageId";

    // Notification channels
    private static final String CHANNEL_NEW_MAIL = "fastowlmail-new-mail";
    private static final String CHANNEL_UPDATES = "fastowlmail-updates";

    // GitHub releases
    private static final String UPDATE_RELEASE_URL = "https://api.github.com/repos/maathimself/mailflow/releases/latest";
    private static final String UPDATE_ERROR_MESSAGE = "Could not check for Fast Owl Mail updates. Please visit the website instead.";

    // Update state
    private static ReleaseInfo updateInfo = null;
    private static File downloadedUpdate = null;
    private static boolean updateDownloadsInitialized = false;

    // Pending native actions to inject into WebView
    private static final java.util.List<JSObject> pendingActions = new ArrayList<>();

    // Singleton instance for static callbacks
    private static FastOwlMailNativePlugin instance;

    @Override
    public void load() {
        super.load();
        instance = this;
        createNotificationChannel(getContext());
    }

    @PluginMethod
    public void setHost(PluginCall call) {
        String host = call.getString("host");
        if (host == null || host.trim().isEmpty()) {
            call.reject("Host is required");
            return;
        }
        String normalized = normalizeHost(host);
        if (normalized == null) {
            call.reject("Invalid host: only HTTPS or local/RFC1918 HTTP allowed");
            return;
        }
        getPrefs().edit().putString(PREF_HOST, normalized).apply();
        call.resolve();
    }

    @PluginMethod
    public void getHost(PluginCall call) {
        String host = getPrefs().getString(PREF_HOST, null);
        JSObject result = new JSObject();
        result.put("host", host);
        call.resolve(result);
    }

    @PluginMethod
    public void clearHost(PluginCall call) {
        getPrefs().edit().remove(PREF_HOST).apply();
        call.resolve();
    }

    @PluginMethod
    public void checkForUpdates(PluginCall call) {
        if (!updateDownloadsInitialized) {
            initializeUpdateDownloads();
        }

        new Thread(() -> {
            try {
                HttpURLConnection connection = openConnection(UPDATE_RELEASE_URL);
                int status = connection.getResponseCode();
                if (status != 200) {
                    sendUpdateError(UPDATE_ERROR_MESSAGE);
                    if (call != null) {
                        JSObject result = new JSObject();
                        result.put("updateAvailable", false);
                        result.put("error", "HTTP " + status);
                        call.resolve(result);
                    }
                    return;
                }

                String json = readStream(connection.getInputStream());
                connection.disconnect();

                ReleaseInfo release = ReleaseInfo.parse(json, getInstalledVersion());
                if (release == null) {
                    sendUpdateStatus(updateStatus("none"));
                    if (call != null) {
                        JSObject result = new JSObject();
                        result.put("updateAvailable", false);
                        call.resolve(result);
                    }
                    return;
                }

                if (!release.isNewer()) {
                    sendUpdateStatus(updateStatus("none"));
                    if (call != null) {
                        JSObject result = new JSObject();
                        result.put("updateAvailable", false);
                        call.resolve(result);
                    }
                    return;
                }

                // Check if we already have this update downloaded
                if (downloadedUpdate != null && release.version.equals(updateInfo.version)) {
                    sendUpdateStatus(updateStatus("downloaded", release.toStatusData(downloadedUpdate.getAbsolutePath())));
                    if (call != null) {
                        JSObject result = new JSObject();
                        result.put("updateAvailable", true);
                        result.put("downloadAvailable", true);
                        call.resolve(result);
                    }
                    return;
                }

                if (release.downloadUrl == null) {
                    sendUpdateError("A Fast Owl Mail update is available, but no Android APK was found.");
                    if (call != null) {
                        JSObject result = new JSObject();
                        result.put("updateAvailable", true);
                        result.put("downloadAvailable", false);
                        call.resolve(result);
                    }
                    return;
                }

                updateInfo = release;
                downloadedUpdate = null;
                sendUpdateStatus(updateStatus("available", release.toStatusData()));

                if (call != null) {
                    JSObject result = new JSObject();
                    result.put("updateAvailable", true);
                    result.put("downloadAvailable", true);
                    call.resolve(result);
                }

                downloadUpdate(release);
            } catch (Exception error) {
                Log.e(TAG, "Update check failed", error);
                sendUpdateError(UPDATE_ERROR_MESSAGE);
                if (call != null) {
                    JSObject result = new JSObject();
                    result.put("updateAvailable", false);
                    result.put("error", error.getMessage());
                    call.resolve(result);
                }
            }
        }).start();
    }

    @PluginMethod
    public void installDownloadedUpdate(PluginCall call) {
        JSObject result = showUpdateReadyDialog();
        if (result != null) {
            call.resolve(result);
        } else {
            call.reject("No downloaded update available");
        }
    }

    @PluginMethod
    public void getUpdateStatus(PluginCall call) {
        JSObject status = getCurrentUpdateStatus();
        call.resolve(status);
    }

    @PluginMethod
    public void showNotification(PluginCall call) {
        if (!hasNotificationPermission()) {
            call.reject("Notification permission not granted");
            return;
        }

        String title = call.getString("title");
        String body = call.getString("body");
        String messageId = call.getString("messageId");

        if (title == null || body == null) {
            call.reject("Title and body are required");
            return;
        }

        Intent openIntent = new Intent(getContext(), MainActivity.class);
        openIntent.setAction(ACTION_OPEN_MESSAGE);
        if (messageId != null) {
            openIntent.putExtra(EXTRA_MESSAGE_ID, messageId);
        }
        authenticateIntent(getContext(), openIntent);

        PendingIntent openPendingIntent = PendingIntent.getActivity(
            getContext(),
            1000,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent replyIntent = new Intent(getContext(), MainActivity.class);
        replyIntent.setAction(ACTION_REPLY_MESSAGE);
        if (messageId != null) {
            replyIntent.putExtra(EXTRA_MESSAGE_ID, messageId);
        }
        authenticateIntent(getContext(), replyIntent);

        PendingIntent replyPendingIntent = PendingIntent.getActivity(
            getContext(),
            1001,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(getContext(), CHANNEL_NEW_MAIL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPendingIntent)
            .addAction(R.mipmap.ic_launcher, "Open", openPendingIntent)
            .addAction(R.mipmap.ic_launcher, "Reply", replyPendingIntent)
            .setAutoCancel(true);

        if (messageId != null) {
            builder.setGroup("fastowlmail.message." + messageId);
        }

        NotificationManagerCompat.from(getContext()).notify(
            (messageId != null ? messageId.hashCode() : 0) + 1,
            builder.build()
        );

        call.resolve();
    }

    @PluginMethod
    public void requestNotificationPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            call.resolve(notificationPermissionResult(getNotificationPermissionState()));
            return;
        }

        requestPermission("notifications", call);
    }

    @PluginMethod
    public void getNotificationPermissionState(PluginCall call) {
        call.resolve(notificationPermissionResult(getNotificationPermissionState()));
    }

    @PluginMethod
    public void openExternalUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null) {
            call.reject("URL is required");
            return;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            call.resolve();
        } catch (ActivityNotFoundException e) {
            call.reject("No app can handle this URL");
        }
    }

    @PluginMethod
    public void getInstalledVersion(PluginCall call) {
        JSObject result = new JSObject();
        result.put("version", getInstalledVersion());
        call.resolve(result);
    }

    @PluginMethod
    public void getDeviceId(PluginCall call) {
        String deviceId = Settings.Secure.getString(getContext().getContentResolver(), Settings.Secure.ANDROID_ID);
        JSObject result = new JSObject();
        result.put("deviceId", deviceId);
        call.resolve(result);
    }

    // Static methods for cross-component access

    static String getSavedHost(Context context) {
        return normalizeHost(getPrefs(context).getString(PREF_HOST, null));
    }

    static boolean isPrivilegedNativeAction(String action) {
        return ACTION_OPEN_MESSAGE.equals(action)
            || ACTION_REPLY_MESSAGE.equals(action)
            || ACTION_DELETE_MESSAGE.equals(action)
            || ACTION_STAR_MESSAGE.equals(action)
            || ACTION_COMPOSE.equals(action)
            || ACTION_SYNC.equals(action)
            || ACTION_INSTALL_UPDATE.equals(action);
    }

    static boolean isTrustedNativeIntent(Context context, Intent intent) {
        if (context == null || intent == null || !isPrivilegedNativeAction(intent.getAction())) {
            return false;
        }
        return NativeSecurity.secretsMatch(
            getIntentSecret(context),
            intent.getStringExtra(EXTRA_INTENT_SECRET)
        );
    }

    private static void authenticateIntent(Context context, Intent intent) {
        intent.putExtra(EXTRA_INTENT_SECRET, getIntentSecret(context));
    }

    private static String getIntentSecret(Context context) {
        SharedPreferences prefs = getPrefs(context);
        String existing = prefs.getString(PREF_INTENT_SECRET, null);
        if (existing != null && !existing.isEmpty()) return existing;

        String generated = UUID.randomUUID().toString();
        prefs.edit().putString(PREF_INTENT_SECRET, generated).apply();
        return generated;
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private SharedPreferences getPrefs() {
        return getPrefs(getContext());
    }

    private static String normalizeHost(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;

        // Add scheme if missing (default to https)
        if (!s.matches("^https?://.*")) {
            s = "https://" + s;
        }

        try {
            java.net.URI uri = new java.net.URI(s);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            int port = uri.getPort();

            if (host == null) return null;

            // Normalize host to lowercase
            host = host.toLowerCase();

            // Allow HTTPS always
            if ("https".equals(scheme)) {
                return rebuildUri(scheme, host, port);
            }

            // For HTTP, only allow localhost and RFC1918 private addresses
            if ("http".equals(scheme)) {
                if (isLocalhostOrRfc1918(host)) {
                    return rebuildUri(scheme, host, port);
                }
                return null;
            }

            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isLocalhostOrRfc1918(String host) {
        // localhost variants
        if ("localhost".equals(host) || "localhost.localdomain".equals(host)) return true;
        // IPv4 loopback
        if (host.matches("^127\\.")) return true;
        // IPv6 loopback
        if ("[::1]".equals(host) || "::1".equals(host)) return true;
        // RFC1918: 10.0.0.0/8
        if (host.matches("^10\\.")) return true;
        // RFC1918: 172.16.0.0/12
        if (host.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.")) return true;
        // RFC1918: 192.168.0.0/16
        if (host.matches("^192\\.168\\.")) return true;
        // Link-local addresses
        if (host.matches("^169\\.254\\.")) return false;
        return false;
    }

    private static String rebuildUri(String scheme, String host, int port) {
        if (port != -1) {
            return scheme + "://" + host + ":" + port;
        }
        return scheme + "://" + host;
    }

    private void createNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        NotificationChannel channel = new NotificationChannel(
            CHANNEL_NEW_MAIL,
            "New mail",
            NotificationManager.IMPORTANCE_DEFAULT
        );
        channel.setDescription("New mail notifications from Fast Owl Mail.");
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);

            NotificationChannel updatesChannel = new NotificationChannel(
                CHANNEL_UPDATES,
                "Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            );
            updatesChannel.setDescription("Fast Owl Mail app update notifications.");
            manager.createNotificationChannel(updatesChannel);
        }
    }

    @PermissionCallback
    private void notificationPermissionCallback(PluginCall call) {
        call.resolve(notificationPermissionResult(getNotificationPermissionState()));
    }

    private boolean hasNotificationPermission() {
        return hasNotificationPermission(getContext());
    }

    private static boolean hasNotificationPermission(Context context) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false;
        }

        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED;
    }

    private String getNotificationPermissionState() {
        if (hasNotificationPermission()) {
            return "granted";
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_DENIED) {
            return "denied";
        }
        return "prompt";
    }

    private JSObject notificationPermissionResult(String state) {
        JSObject result = new JSObject();
        result.put("state", state);
        return result;
    }

    // Update handling

    private void initializeUpdateDownloads() {
        File downloadDir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (downloadDir != null) {
            File stateFile = new File(downloadDir, "fastowlmail-update.json");
            if (stateFile.exists()) {
                try {
                    String json = readFile(stateFile);
                    ReleaseInfo release = ReleaseInfo.parse(json, getInstalledVersion());
                    if (release != null) {
                        File apk = new File(downloadDir, "fastowlmail-update-" + release.version + ".apk");
                        if (apk.exists()) {
                            updateInfo = release;
                            downloadedUpdate = apk;
                            sendUpdateStatus(updateStatus("downloaded", release.toStatusData(apk.getAbsolutePath())));
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
        updateDownloadsInitialized = true;
    }

    private void persistDownloadedUpdateState(ReleaseInfo release, File apk) {
        File downloadDir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (downloadDir != null) {
            File stateFile = new File(downloadDir, "fastowlmail-update.json");
            try (FileOutputStream fos = new FileOutputStream(stateFile)) {
                fos.write(release.toJson().toString().getBytes("UTF-8"));
            } catch (Exception ignored) {}
        }
    }

    private void downloadUpdate(ReleaseInfo release) {
        new Thread(() -> {
            try {
                String downloadUrl = release.downloadUrl;
                HttpURLConnection connection = openFollowingHttpsRedirects(downloadUrl);
                int status = connection.getResponseCode();
                if (status != 200) {
                    throw new Exception("Download failed with HTTP " + status);
                }

                File downloadDir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (downloadDir == null) throw new Exception("No download directory");

                File output = new File(downloadDir, "fastowlmail-update-" + release.version + ".apk");
                try (InputStream in = new BufferedInputStream(connection.getInputStream());
                     FileOutputStream out = new FileOutputStream(output)) {
                    byte[] buffer = new byte[8192];
                    int len;
                    while ((len = in.read(buffer)) > 0) {
                        out.write(buffer, 0, len);
                    }
                }

                verifyReleaseDigest(release, output);
                downloadedUpdate = output;
                persistDownloadedUpdateState(release, output);
                Log.i(TAG, "Downloaded update APK to " + output.getAbsolutePath());
                sendUpdateStatus(updateStatus("downloaded", release.toStatusData(output.getAbsolutePath())));
                postUpdateReadyNotification(release);
            } catch (Exception error) {
                Log.e(TAG, "Update download failed", error);
                sendUpdateError("The Fast Owl Mail update could not be downloaded.");
            }
        }).start();
    }

    private HttpURLConnection openConnection(String url) throws Exception {
        if (!NativeSecurity.isHttpsUrl(url)) {
            throw new Exception("Update URLs must use HTTPS.");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "FastOwlMail/" + getInstalledVersion());
        return connection;
    }

    private HttpURLConnection openFollowingHttpsRedirects(String initialUrl) throws Exception {
        String url = initialUrl;
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpURLConnection connection = openConnection(url);
            int status = connection.getResponseCode();
            if (status < 300 || status >= 400) return connection;

            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null || redirects == 5) {
                throw new Exception("Update redirect limit exceeded");
            }
            url = location;
        }
        throw new Exception("Update redirect limit exceeded");
    }

    private void verifyReleaseDigest(ReleaseInfo release, File file) throws Exception {
        if (release.sha256 == null) return;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = in.read(buffer)) > 0) {
                digest.update(buffer, 0, len);
            }
        }
        String actual = bytesToHex(digest.digest());
        if (!actual.equalsIgnoreCase(release.sha256)) {
            file.delete();
            throw new Exception("Update file checksum mismatch");
        }
    }

    private String getInstalledVersion() {
        try {
            return getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String readStream(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedInputStream bis = new BufferedInputStream(in)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = bis.read(buffer)) > 0) {
                sb.append(new String(buffer, 0, len, "UTF-8"));
            }
        }
        return sb.toString();
    }

    private String readFile(File file) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = in.read(buffer)) > 0) {
                sb.append(new String(buffer, 0, len, "UTF-8"));
            }
        }
        return sb.toString();
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private JSObject updateStatus(String state) {
        JSObject status = new JSObject();
        status.put("state", state);
        return status;
    }

    private static JSObject updateStatus(String state, JSObject data) {
        JSObject status = new JSObject();
        status.put("state", state);
        status.put("data", data);
        return status;
    }

    private void sendUpdateStatus(JSObject status) {
        notifyListeners("fastowlmail:updateStatus", status, true);
    }

    private JSObject getCurrentUpdateStatus() {
        if (updateInfo == null) return updateStatus("none");
        if (downloadedUpdate != null) {
            return updateStatus("downloaded", updateInfo.toStatusData(downloadedUpdate.getAbsolutePath()));
        }
        return updateStatus("available", updateInfo.toStatusData());
    }

    private JSObject showUpdateReadyDialog() {
        if (downloadedUpdate == null || updateInfo == null) return null;

        JSObject result = new JSObject();
        result.put("version", updateInfo.version);
        result.put("downloadPath", downloadedUpdate.getAbsolutePath());
        return result;
    }

    private void postUpdateReadyNotification(ReleaseInfo release) {
        Intent openIntent = new Intent(getContext(), MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        PendingIntent openPendingIntent = PendingIntent.getActivity(
            getContext(),
            1002,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent installIntent = new Intent(getContext(), MainActivity.class);
        installIntent.setAction(ACTION_INSTALL_UPDATE);
        authenticateIntent(getContext(), installIntent);
        installIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        PendingIntent installPendingIntent = PendingIntent.getActivity(
            getContext(),
            1003,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(getContext(), CHANNEL_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Fast Owl Mail update ready")
            .setContentText("Fast Owl Mail " + release.version + " has been downloaded.")
            .setStyle(new NotificationCompat.BigTextStyle().bigText("Fast Owl Mail " + release.version + " has been downloaded and is ready to install."))
            .setContentIntent(openPendingIntent)
            .addAction(R.mipmap.ic_launcher, "Install", installPendingIntent)
            .setAutoCancel(false)
            .setOngoing(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT);

        NotificationManagerCompat.from(getContext()).notify(1004, builder.build());
    }

    private void sendUpdateError(String message) {
        JSObject status = updateStatus("error");
        status.put("message", message);
        sendUpdateStatus(status);
    }

    static void resumePendingUpdateInstall() {
        if (instance != null) {
            instance.showUpdateReadyDialog();
        }
    }

    static void continuePendingUpdateInstall() {
        if (instance != null) {
            instance.continuePendingUpdateInstall();
        }
    }

    private void continuePendingUpdateInstall() {
        if (downloadedUpdate == null) return;

        Intent installIntent = new Intent(Intent.ACTION_VIEW);
        installIntent.setDataAndType(
            FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", downloadedUpdate),
            "application/vnd.android.package-archive"
        );
        installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        installIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        try {
            getContext().startActivity(installIntent);
        } catch (ActivityNotFoundException e) {
            Log.e(TAG, "No activity to handle APK installation", e);
        }
    }

    private static void dispatchAction(JSObject action) {
        synchronized (pendingActions) {
            pendingActions.add(action);
        }

        if (instance != null) {
            instance.injectPendingActionsToWebView();
        }
    }

    private void injectPendingActionsToWebView() {
        if (getBridge() == null) return;
        injectPendingActions(getBridge().getWebView(), getContext());
    }

    private static JSObject newAction(String actionName) {
        JSObject action = new JSObject();
        action.put("id", UUID.randomUUID().toString());
        action.put("action", actionName);
        return action;
    }

    private static JSObject parseMailto(Uri uri) {
        if (uri == null || !"mailto".equalsIgnoreCase(uri.getScheme())) return null;

        String schemeSpecificPart = uri.getEncodedSchemeSpecificPart();
        String[] parts = (schemeSpecificPart == null ? "" : schemeSpecificPart).split("\\?", 2);
        String addressPart = parts.length > 0 ? parts[0] : "";
        String queryPart = parts.length > 1 ? parts[1] : "";

        JSObject composeData = new JSObject();
        composeData.put("to", new JSArray(unique(splitAddresses(decodePath(addressPart)))));
        composeData.put("cc", new JSArray());
        composeData.put("bcc", new JSArray());
        composeData.put("subject", "");
        composeData.put("body", "");

        for (String pair : queryPart.split("&")) {
            if (pair.isEmpty()) continue;

            String[] queryParts = pair.split("=", 2);
            String key = queryParts.length > 0 ? queryParts[0] : "";
            String value = queryParts.length > 1 ? URLDecoder.decode(queryParts[1], "UTF-8") : "";

            if ("subject".equalsIgnoreCase(key)) {
                composeData.put("subject", value);
            } else if ("body".equalsIgnoreCase(key)) {
                composeData.put("body", value);
            } else if ("cc".equalsIgnoreCase(key)) {
                composeData.put("cc", new JSArray(unique(splitAddresses(value))));
            } else if ("bcc".equalsIgnoreCase(key)) {
                composeData.put("bcc", new JSArray(unique(splitAddresses(value))));
            }
        }

        return composeData;
    }

    private static String decodePath(String path) {
        try {
            return URLDecoder.decode(path, "UTF-8");
        } catch (Exception e) {
            return path;
        }
    }

    private static String[] splitAddresses(String addresses) {
        if (addresses == null || addresses.trim().isEmpty()) return new String[0];
        return addresses.split(",");
    }

    private static String[] unique(String[] input) {
        Set<String> set = new LinkedHashSet<>();
        for (String s : input) {
            String trimmed = s.trim();
            if (!trimmed.isEmpty()) set.add(trimmed);
        }
        return set.toArray(new String[0]);
    }

    static void handleIntent(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;

        if (ACTION_OPEN_MESSAGE.equals(action)) {
            String messageId = intent.getStringExtra(EXTRA_MESSAGE_ID);
            JSObject actionObj = newAction("openMessage");
            actionObj.put("messageId", messageId);
            dispatchAction(actionObj);
        } else if (ACTION_REPLY_MESSAGE.equals(action)) {
            String messageId = intent.getStringExtra(EXTRA_MESSAGE_ID);
            JSObject actionObj = newAction("replyMessage");
            actionObj.put("messageId", messageId);
            dispatchAction(actionObj);
        } else if (ACTION_COMPOSE.equals(action)) {
            JSObject actionObj = newAction("compose");
            dispatchAction(actionObj);
        } else if (ACTION_SYNC.equals(action)) {
            JSObject actionObj = newAction("sync");
            dispatchAction(actionObj);
        }
    }

    private void injectPendingActions(WebView webView, Context context) {
        if (webView == null) return;

        List<JSObject> actionsToInject;
        synchronized (pendingActions) {
            if (pendingActions.isEmpty()) return;
            actionsToInject = new ArrayList<>(pendingActions);
            pendingActions.clear();
        }

        for (JSObject action : actionsToInject) {
            try {
                String script = "window.dispatchEvent(new CustomEvent('fastowlmail:nativeAction', { detail: " + action.toString() + " }));";
                webView.evaluateJavascript(script, null);
            } catch (Exception e) {
                Log.e(TAG, "Failed to inject native action", e);
            }
        }
    }

    static Object handleNativeBridgeRequest(Context context, String method, JSONObject args) {
        try {
            if ("getUnreadCounts".equals(method)) {
                // Return cached unread counts from background sync
                SharedPreferences prefs = context.getSharedPreferences("fastowlmail-background-sync", Context.MODE_PRIVATE);
                int unreadTotal = prefs.getInt("lastUnreadTotal", 0);
                JSObject result = new JSObject();
                result.put("total", unreadTotal);
                return result;
            }
        } catch (Exception ignored) {}
        return null;
    }

    // Release info parsing

    private static class ReleaseInfo {
        String version;
        String downloadUrl;
        String sha256;
        String htmlUrl;

        static ReleaseInfo parse(String json, String currentVersion) {
            try {
                JSONObject root = new JSONObject(json);
                String tagName = root.optString("tag_name", "");
                String version = tagName.startsWith("v") ? tagName.substring(1) : tagName;

                if (!isNewerVersion(version, currentVersion)) return null;

                ReleaseInfo info = new ReleaseInfo();
                info.version = version;
                info.htmlUrl = root.optString("html_url", "");

                JSONArray assets = root.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset == null) continue;
                        String name = asset.optString("name", "");
                        if (name.toLowerCase().endsWith(".apk")) {
                            info.downloadUrl = asset.optString("browser_download_url", "");
                            info.sha256 = asset.optString("sha256", null);
                            break;
                        }
                    }
                }
                return info;
            } catch (Exception e) {
                return null;
            }
        }

        boolean isNewer() {
            return isNewerVersion(this.version, getInstalledVersionStatic());
        }

        private static boolean isNewerVersion(String remote, String local) {
            try {
                String[] r = remote.split("\\.");
                String[] l = local.split("\\.");
                int maxLen = Math.max(r.length, l.length);
                for (int i = 0; i < maxLen; i++) {
                    int rv = i < r.length ? Integer.parseInt(r[i]) : 0;
                    int lv = i < l.length ? Integer.parseInt(l[i]) : 0;
                    if (rv != lv) return rv > lv;
                }
                return false;
            } catch (Exception e) {
                return false;
            }
        }

        private static String getInstalledVersionStatic() {
            // This is a static context, so we can't call instance method
            // The version check happens in the instance method above
            return "0.0.0";
        }

        JSObject toStatusData() {
            return toStatusData(null);
        }

        JSObject toStatusData(String downloadPath) {
            JSObject data = new JSObject();
            data.put("version", version);
            if (htmlUrl != null && !htmlUrl.isEmpty()) data.put("url", htmlUrl);
            if (downloadPath != null) data.put("downloadPath", downloadPath);
            return data;
        }

        JSObject toJson() {
            JSObject json = new JSObject();
            json.put("version", version);
            json.put("downloadUrl", downloadUrl);
            json.put("sha256", sha256);
            json.put("htmlUrl", htmlUrl);
            return json;
        }
    }
}