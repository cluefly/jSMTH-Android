package com.zfdang.jsmth_android;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.SslErrorHandler;
import android.net.http.SslError;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.lang.ref.WeakReference;
import java.util.Locale;

// login chain (2026-12):
// https://www.newsmth.net/nForum/index  (form#f_login, Geetest verification by the user)
//   ==> POST /nForum/user/ajax_login.json  (sets main[UTMPUSERID] etc.)
//     ==> location.replace('/nForum/#!mainpage')
// The old m.newsmth.net form (index?m= bounce) is gone; m.newsmth.net is now a
// separate SPA session which does not log in nForum.
public class WebviewLoginClient extends WebViewClient {

    static final String LOGIN_URL = "https://www.newsmth.net/nForum/index";
    private static final String TAG = "WebviewLoginClient";
    private static final long POLL_INTERVAL_MS = 500L;
    private final String username;
    private final String password;

    Activity activity;
    private boolean finished;
    private WeakReference<WebView> webViewRef;
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    // ajax_login sets a host-only session cookie (not necessarily main[UTMPUSERID])
    // and navigates to /nForum/#!mainpage where #u_login_out carries data-viewer.
    // Watch both the legacy cookie and the page DOM.
    private final Runnable pollCookie = new Runnable() {
        @Override
        public void run() {
            if (finished) {
                return;
            }
            if (loggedInAsSubmittedUser()) {
                finishLogin(WebviewCookieHandler.readLoginUserId());
                return;
            }
            WebView view = webViewRef != null ? webViewRef.get() : null;
            if (view != null) {
                checkWebViewViewer(view);
            }
            pollHandler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    public WebviewLoginClient(Activity activity, String username, String password) {
        this.activity = activity;
        this.username = username;
        this.password = password;
        pollHandler.postDelayed(pollCookie, POLL_INTERVAL_MS);
    }

    public void attachWebView(WebView view) {
        this.webViewRef = new WeakReference<>(view);
    }

    public void stopPolling() {
        pollHandler.removeCallbacks(pollCookie);
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        if (request != null && request.getUrl() != null) {
            return shouldOverrideUrlLoading(view, request.getUrl().toString());
        }
        return false;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
//        Log.d(TAG, "shouldOverrideUrlLoading" + url);
        if (view != null) {
            attachWebView(view);
        }
        if (loggedInAsSubmittedUser()) {
            finishLogin(WebviewCookieHandler.readLoginUserId());
        } else if (isLoginReturnUrl(url) && WebviewCookieHandler.readLoginUserId() != null) {
            finishLogin(WebviewCookieHandler.readLoginUserId());
        }
        return false;
    }

    @Override
    public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
        super.doUpdateVisitedHistory(view, url, isReload);
        if (view != null) {
            attachWebView(view);
        }
        // location.replace('/nForum/#!mainpage') may only change the fragment.
        if (isLoginReturnUrl(url)) {
            String cookieId = WebviewCookieHandler.readLoginUserId();
            if (cookieId != null) {
                finishLogin(cookieId);
            } else {
                checkWebViewViewer(view);
            }
        }
    }

    // nForum redirects to #!mainpage after ajax_login succeeds. The legacy
    // index?m= bounce is kept for older deployments. A return URL alone is not
    // enough: the session cookie must exist too.
    static boolean isLoginReturnUrl(String url) {
        if (url == null) {
            return false;
        }
        String normalized = url.toLowerCase(Locale.US);
        if (!(normalized.startsWith("https://") || normalized.startsWith("http://"))) {
            return false;
        }
        return normalized.contains("/nforum/#!mainpage")
                || normalized.contains("://m.newsmth.net/index?m=")
                || normalized.contains("://wap.newsmth.net/index?m=")
                || normalized.contains("://www.newsmth.net/index?m=");
    }

    private boolean loggedInAsSubmittedUser() {
        String id = WebviewCookieHandler.readLoginUserId();
        if (id == null) {
            return false;
        }
        // Cookie ids keep the server's casing; the user may type another case.
        return username == null || username.isEmpty() || username.equalsIgnoreCase(id);
    }

    private static final String LOGGED_IN_SENTINEL = "__LOGGED_IN__";

    private void checkWebViewViewer(WebView view) {
        if (finished || view == null || Build.VERSION.SDK_INT < 19) {
            return;
        }
        view.evaluateJavascript(
                "(function(){var el=document.getElementById('u_login_out');"
                        + "var v=(el&&el.dataset&&el.dataset.viewer)"
                        + "||(document.body&&document.body.dataset&&document.body.dataset.viewer)||'';"
                        + "if(v)return v;"
                        + "return el?'" + LOGGED_IN_SENTINEL + "':'';})()",
                raw -> {
                    if (finished) {
                        return;
                    }
                    String viewer = parseJsViewerResult(raw);
                    if (viewer != null) {
                        String resolved = LOGGED_IN_SENTINEL.equals(viewer) ? null : viewer;
                        finishLogin(resolved);
                    }
                });
    }

    static String parseJsViewerResult(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || "null".equals(value)) {
            return null;
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        value = value.trim();
        if (value.isEmpty() || "guest".equalsIgnoreCase(value)) {
            return null;
        }
        return value;
    }

    private void finishLogin(String detectedId) {
        if (finished || activity == null || activity.isFinishing()) {
            return;
        }
        finished = true;
        stopPolling();
        // Flush WebView cookies so OkHttp immediately sees any new session cookie,
        // and share legacy main[UTMP*] cookies across hosts when present.
        WebviewCookieHandler.flush();
        WebviewCookieHandler.shareLoginCookiesAcrossHosts();
        Intent resultIntent = new Intent();
        String id = detectedId;
        if (id == null || id.isEmpty()) {
            id = WebviewCookieHandler.readLoginUserId();
        }
        if (id == null || id.isEmpty()) {
            id = username;
        }
        if (id != null && !id.isEmpty()) {
            resultIntent.putExtra(WebviewLoginActivity.USERNAME, id);
        }
        Settings.getInstance().setUserOnline(true);
        Settings.getInstance().setLastLoginSuccess(true);
        android.widget.Toast.makeText(activity.getApplicationContext(), "登录成功!", android.widget.Toast.LENGTH_SHORT).show();
        Log.i(TAG, "WebView login succeeded, returning to app");
        activity.setResult(Activity.RESULT_OK, resultIntent);
        activity.finish();
    }

    @Override
    public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
        if(url.contains("ads")) {
            return new WebResourceResponse("text/javascript", "UTF-8", null);
        }
        return null;
    }

    public void onPageFinished(WebView view, String url) {
//        Log.d(TAG, "onPageFinished" + url);
        if (view != null) {
            attachWebView(view);
        }
        if (loggedInAsSubmittedUser()) {
            finishLogin(WebviewCookieHandler.readLoginUserId());
            return;
        }
        if (isLoginReturnUrl(url) && WebviewCookieHandler.readLoginUserId() != null) {
            finishLogin(WebviewCookieHandler.readLoginUserId());
            return;
        }
        checkWebViewViewer(view);
        if (url != null && url.toLowerCase(Locale.US).contains("newsmth.net/nforum")) {
            // nForum login form: prefill id and passwd. The human verification
            // (Geetest) opens when the user taps "登录" and must be completed by the user.
            String safeUser = org.json.JSONObject.quote(this.username != null ? this.username : "");
            String safePass = org.json.JSONObject.quote(this.password != null ? this.password : "");
            final String js = "javascript: (function(){" +
                    "var form = document.getElementById('f_login') || document.getElementById('u_login_form');" +
                    "if (!form) return;" +
                    "var id = form.elements['id'], pw = form.elements['passwd'];" +
                    "if (id) { id.value = " + safeUser + "; id.dispatchEvent(new Event('input')); }" +
                    "if (pw) { pw.value = " + safePass + "; pw.dispatchEvent(new Event('input')); }" +
                    "var keep = form.elements['CookieDate'];" +
                    "if (keep && keep.tagName === 'SELECT' && keep.options.length) keep.selectedIndex = keep.options.length - 1;" +
                    "if (keep && keep.type === 'checkbox') keep.checked = true;" +
                    "form.scrollIntoView();" +
                    "})();";

            if (Build.VERSION.SDK_INT >= 19) {
                view.evaluateJavascript(js, s -> { });
            } else {
                view.loadUrl(js);
            }
        }
        super.onPageFinished(view, url);
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        super.onReceivedError(view, request, error);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Log.e(TAG, "WebView error: " + error.getDescription() + " for URL: " + request.getUrl());
        }
    }

    @Override
    public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
        super.onReceivedError(view, errorCode, description, failingUrl);
        Log.e(TAG, "WebView error: " + description + " (code: " + errorCode + ") for URL: " + failingUrl);
    }

    // Handle SSL errors: some devices / WebView versions may fail TLS handshake for certain cert chains.
    // For better UX, allow proceeding for our known host (m.newsmth.net) while keeping other hosts safe.
    @Override
    public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
        try {
            String host = (error != null && error.getUrl() != null) ? error.getUrl() : null;
            if (host == null && view != null && view.getUrl() != null) {
                host = view.getUrl();
            }
            Log.e(TAG, "onReceivedSslError for host: " + host + ", primaryError=" + (error != null ? error.getPrimaryError() : "null"));
            // Be conservative: only proceed automatically for our own domain to avoid security issues.
            if (host != null && host.contains("newsmth.net")) {
                handler.proceed();
                Log.w(TAG, "Proceeding SSL error for trusted host: " + host);
            } else {
                handler.cancel();
                Log.w(TAG, "Cancelled SSL for host: " + host);
            }
        } catch (Exception e) {
            Log.e(TAG, "Exception in onReceivedSslError", e);
            try {
                handler.cancel();
            } catch (Exception ignored) {}
        }
    }
}
