package sh.mailflow.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

public class FastOwlMailBackgroundWorker extends Worker {
    private static final String PREFS_NAME = "fastowlmail-background-sync";
    private static final String PREF_LAST_UNREAD_TOTAL = "lastUnreadTotal";

    public FastOwlMailBackgroundWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    static void updateUnreadBaseline(Context context, int unreadTotal) {
        if (context == null) return;
        context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(PREF_LAST_UNREAD_TOTAL, Math.max(0, unreadTotal))
            .apply();
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        String host = FastOwlMailNativePlugin.getSavedHost(context);
        if (host == null || host.isEmpty()) return Result.success();

        String cookie = CookieManager.getInstance().getCookie(host);
        if (cookie == null || cookie.trim().isEmpty()) return Result.success();

        try {
            JSONObject counts = getJson(host + "/api/mail/unread-counts", cookie);
            int unreadTotal = counts.optInt("total", 0);

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int lastUnreadTotal = prefs.getInt(PREF_LAST_UNREAD_TOTAL, -1);

            if (lastUnreadTotal >= 0 && unreadTotal > lastUnreadTotal) {
                JSONObject folderCounts = counts.optJSONObject("folders");
                int newCount = unreadTotal - lastUnreadTotal;

                if (folderCounts != null && folderCounts.length() > 0) {
                    StringBuilder details = new StringBuilder();
                    for (int i = 0; i < folderCounts.names().length(); i++) {
                        String folder = folderCounts.names().getString(i);
                        int count = folderCounts.optInt(folder, 0);
                        if (count > 0) {
                            if (details.length() > 0) details.append(", ");
                            details.append(count).append(" in ").append(folder);
                        }
                    }
                    if (details.length() > 0) {
                        postNotification(context, "New mail", newCount + " new message" + (newCount == 1 ? "" : "s") + " (" + details + ")");
                    } else {
                        postNotification(context, "New mail", newCount + " new message" + (newCount == 1 ? "" : "s"));
                    }
                } else {
                    postNotification(context, "New mail", newCount + " new message" + (newCount == 1 ? "" : "s"));
                }
            }

            updateUnreadBaseline(context, unreadTotal);
        } catch (Exception ignored) {}

        return Result.success();
    }

    private JSONObject getJson(String urlString, String cookie) throws Exception {
        URL url = new URL(urlString);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestProperty("Cookie", cookie);
        connection.setRequestProperty("Accept", "application/json");
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);

        try (InputStream in = connection.getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return new JSONObject(sb.toString());
        }
    }

    private void postNotification(Context context, String title, String body) {
        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setAction(FastOwlMailNativePlugin.ACTION_OPEN_MESSAGE);
        FastOwlMailNativePlugin.authenticateIntent(context, openIntent);

        PendingIntent openPendingIntent = PendingIntent.getActivity(
            context,
            1000,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, FastOwlMailNativePlugin.CHANNEL_NEW_MAIL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPendingIntent)
            .addAction(R.mipmap.ic_launcher, "Open", openPendingIntent)
            .setAutoCancel(true);

        NotificationManagerCompat.from(context).notify(1000, builder.build());
    }
}