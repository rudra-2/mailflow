package sh.mailflow.app;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeWebViewClient;

public class FastOwlMailWebViewClient extends BridgeWebViewClient {
    private static final String FALLBACK_URL = "file:///android_asset/public/host-unavailable.html";
    private final Context context;
    private boolean loadingFallback = false;

    public FastOwlMailWebViewClient(Bridge bridge, Context context) {
        super(bridge);
        this.context = context.getApplicationContext();
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        Uri uri = request == null ? null : request.getUrl();
        if (request == null || uri == null) return super.shouldOverrideUrlLoading(view, request);

        String url = uri.toString();
        if (isConfiguredHost(url) || FALLBACK_URL.equals(url)) return false;
        if (!request.isForMainFrame()) return isWebUrl(uri);
        if (openExternallyIfNeeded(url)) return true;

        return super.shouldOverrideUrlLoading(view, request);
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
        if (isConfiguredHost(url) || FALLBACK_URL.equals(url)) return false;
        if (openExternallyIfNeeded(url)) {
            return true;
        }

        return super.shouldOverrideUrlLoading(view, url);
    }

    @Override
    public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
        super.onReceivedHttpError(view, request, errorResponse);

        if (!request.isForMainFrame() || errorResponse == null) return;
        int status = errorResponse.getStatusCode();
        if (status == 404 || status >= 500) {
            loadFallback();
        }
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        super.onReceivedError(view, request, error);

        if (!request.isForMainFrame()) return;
        int errorCode = error.getErrorCode();
        if (errorCode == android.webkit.WebViewClient.ERROR_HOST_LOOKUP
            || errorCode == android.webkit.WebViewClient.ERROR_CONNECT
            || errorCode == android.webkit.WebViewClient.ERROR_TIMEOUT
            || errorCode == android.webkit.WebViewClient.ERROR_UNKNOWN) {
            loadFallback();
        }
    }

    private void loadFallback() {
        if (loadingFallback) return;
        loadingFallback = true;
        view().post(() -> {
            if (view() != null) view().loadUrl(FALLBACK_URL);
        });
    }

    private WebView view() {
        if (getBridge() != null) return getBridge().getWebView();
        return null;
    }

    private boolean isConfiguredHost(String url) {
        String host = FastOwlMailNativePlugin.getSavedHost(context);
        return host != null && url.startsWith(host);
    }

    private boolean isWebUrl(Uri uri) {
        return "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
    }

    private boolean openExternallyIfNeeded(String url) {
        if (!isWebUrl(Uri.parse(url))) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }
}