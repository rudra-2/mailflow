package sh.mailflow.app;

import android.content.Context;
import android.webkit.CookieManager;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class FastOwlMailNotificationActionWorker extends Worker {
    static final String KEY_ACTION = "action";
    static final String KEY_MESSAGE_ID = "messageId";

    public FastOwlMailNotificationActionWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        String host = FastOwlMailNativePlugin.getSavedHost(context);
        String action = getInputData().getString(KEY_ACTION);
        String messageId = getInputData().getString(KEY_MESSAGE_ID);
        if (host == null || host.isEmpty() || action == null || messageId == null || messageId.isEmpty()) {
            return Result.failure();
        }

        String cookie = CookieManager.getInstance().getCookie(host);
        if (cookie == null || cookie.trim().isEmpty()) return Result.failure();

        try {
            if (FastOwlMailNativePlugin.ACTION_DELETE_MESSAGE.equals(action)) {
                request(host + "/api/mail/messages/" + messageId, "DELETE", cookie, null);
            } else if (FastOwlMailNativePlugin.ACTION_STAR_MESSAGE.equals(action)) {
                request(host + "/api/mail/messages/" + messageId + "/star", "PATCH", cookie, "{\"starred\":true}");
            } else {
                return Result.failure();
            }

            return Result.success();
        } catch (Exception ignored) {
            return Result.retry();
        }
    }

    private static void request(String url, String method, String cookie, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setRequestProperty("Cookie", cookie);
        connection.setRequestProperty("Accept", "application/json");
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = connection.getOutputStream()) {
                os.write(body.getBytes("UTF-8"));
            }
        }
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);

        int status = connection.getResponseCode();
        if (status >= 400) {
            throw new Exception("HTTP " + status);
        }
    }
}