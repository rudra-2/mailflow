package sh.mailflow.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import androidx.work.Data;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class FastOwlMailNotificationActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!FastOwlMailNativePlugin.ACTION_DELETE_MESSAGE.equals(action)
            && !FastOwlMailNativePlugin.ACTION_STAR_MESSAGE.equals(action)) {
            return;
        }

        String host = FastOwlMailNativePlugin.getSavedHost(context);
        if (host == null || host.isEmpty()) return;

        String messageId = intent.getStringExtra(FastOwlMailNativePlugin.EXTRA_MESSAGE_ID);
        if (messageId == null || messageId.isEmpty()) return;

        Data inputData = new Data.Builder()
            .putString(FastOwlMailNotificationActionWorker.KEY_ACTION, action)
            .putString(FastOwlMailNotificationActionWorker.KEY_MESSAGE_ID, messageId)
            .build();

        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(FastOwlMailNotificationActionWorker.class)
            .setInputData(inputData)
            .build();

        WorkManager.getInstance(context.getApplicationContext()).enqueue(work);
    }
}