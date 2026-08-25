package sh.mailflow.app;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private String lastHandledIntentKey = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(FastOwlMailNativePlugin.class);
        super.onCreate(savedInstanceState);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleAndroidBack();
            }
        });

        if (bridge != null) {
            configureCookies();
            bridge.setWebViewClient(new FastOwlMailWebViewClient(bridge, this));
            String savedHost = FastOwlMailNativePlugin.getSavedHost(this);
            configureNativeMessageBridge(savedHost);
            if (savedHost != null) {
                FastOwlMailBackgroundSync.schedule(this);
                bridge.getWebView().post(() -> bridge.getWebView().loadUrl(savedHost));
            }
        }

        handleNativeIntent(getIntent());
    }

    @Override
    public void onPause() {
        flushCookies();
        super.onPause();
    }

    @Override
    public void onResume() {
        super.onResume();
        FastOwlMailNativePlugin.resumePendingUpdateInstall();
    }

    @Override
    public void onStop() {
        flushCookies();
        FastOwlMailBackgroundSync.schedule(this);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        flushCookies();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleNativeIntent(intent);
    }

    private void handleAndroidBack() {
        if (bridge == null || bridge.getWebView() == null) {
            moveTaskToBack(true);
            return;
        }

        WebView webView = bridge.getWebView();
        webView.evaluateJavascript(
            "(function(){try{"
                + "if(typeof window.__mailflowHandleAndroidBack==='function'){return !!window.__mailflowHandleAndroidBack();}"
                + "}catch(e){}"
                + "return false;"
                + "})()",
            (handled) -> {
                if ("true".equals(handled)) return;

                runOnUiThread(() -> moveTaskToBack(true));
            }
        );
    }

    private void handleNativeIntent(Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        Uri data = intent.getData();
        if (FastOwlMailNativePlugin.isPrivilegedNativeAction(action)
            && !FastOwlMailNativePlugin.isTrustedNativeIntent(this, intent)) return;
        if (!markIntentHandled(intent)) return;

        if (FastOwlMailNativePlugin.ACTION_OPEN_MESSAGE.equals(action)) {
            FastOwlMailNativePlugin.sendOpenMessageAction(intent);
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_REPLY_MESSAGE.equals(action)) {
            FastOwlMailNativePlugin.sendReplyMessageAction(intent);
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_DELETE_MESSAGE.equals(action)) {
            FastOwlMailNativePlugin.sendDeleteMessageAction(intent);
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_STAR_MESSAGE.equals(action)) {
            FastOwlMailNativePlugin.sendStarMessageAction(intent);
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_COMPOSE.equals(action)) {
            FastOwlMailNativePlugin.sendComposeAction();
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_SYNC.equals(action)) {
            FastOwlMailNativePlugin.sendSyncAction();
            return;
        }

        if (FastOwlMailNativePlugin.ACTION_INSTALL_UPDATE.equals(action)) {
            FastOwlMailNativePlugin.installDownloadedUpdateFromIntent();
            return;
        }

        if (Intent.ACTION_VIEW.equals(action) && data != null && "mailflow".equalsIgnoreCase(data.getScheme())) {
            String route = data.getHost();
            if (route == null || route.isEmpty()) {
                route = data.getPath() == null ? "" : data.getPath().replaceFirst("^/", "");
            }

            if ("compose".equalsIgnoreCase(route)) {
                FastOwlMailNativePlugin.sendComposeAction();
                return;
            }

            if ("sync".equalsIgnoreCase(route)) {
                FastOwlMailNativePlugin.sendSyncAction();
                return;
            }
        }

        if ((Intent.ACTION_SENDTO.equals(action) || Intent.ACTION_VIEW.equals(action)) && data != null && "mailto".equalsIgnoreCase(data.getScheme())) {
            FastOwlMailNativePlugin.sendMailtoAction(data);
        }
    }

    private boolean markIntentHandled(Intent intent) {
        String action = intent.getAction();
        Uri data = intent.getData();
        String messageId = intent.getStringExtra("messageId");
        String key = String.valueOf(action) + "|" + String.valueOf(data) + "|" + String.valueOf(messageId);

        if (key.equals(lastHandledIntentKey)) return false;
        lastHandledIntentKey = key;
        return true;
    }

    private void configureCookies() {
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && bridge != null && bridge.getWebView() != null) {
            cookieManager.setAcceptThirdPartyCookies(bridge.getWebView(), false);
        }
    }

    void configureNativeMessageBridge(String configuredHost) {
        if (bridge == null || bridge.getWebView() == null) return;
        FastOwlMailNativeMessageBridge.configure(bridge.getWebView(), this, configuredHost);
    }

    private void flushCookies() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().flush();
        }
    }
}
