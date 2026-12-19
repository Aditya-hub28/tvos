package com.gathin.tvhome;

import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Environment;
import android.os.Message;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 5B in-launcher macOS-styled browser window backed by Android System WebView.
 * Runs directly inside CleanYourTV's {@link MacWindowManager} with:
 * - strict URL validation (http/https only), SSL fail-closed policy, no JavascriptInterface
 * - shared CookieManager (flush on pause/close)
 * - single-active-WebView LRU eviction (controlled by {@link MacBrowserPolicy#maxLiveWebViews})
 * - safe popup routing (same window), DownloadManager integration, fullscreen video host
 * - honest compatibility notices for Google Sign-In, Netflix, and DRM video
 * - explicit user-controlled "Open in Chrome" fallback
 */
final class MacBrowserWindow extends LinearLayout implements MacWindow.Lifecycle {
    interface FullscreenHost {
        void onEnterFullscreen(View customView, WebChromeClient.CustomViewCallback callback);
        void onExitFullscreen();
        void onOpenInChrome(String url);
    }

    /** Tracks live WebViews in LRU order (oldest first) to respect 1.38 GB RAM budget. */
    private static final List<MacBrowserWindow> LIVE_LRU = new ArrayList<>();

    private final Context ctx;
    private final float dp;
    private final String winId;
    private final FullscreenHost host;

    private final TextView btnBack;
    private final TextView btnFwd;
    private final TextView btnReload;
    private final EditText urlBar;
    private final ProgressBar progress;
    private final LinearLayout compatBar;
    private final TextView compatText;
    private final FrameLayout webSlot;
    private final LinearLayout suspendedView;

    private MacWindow ownerWindow;
    private WebView webView;
    private WebView tempPopupView;
    private final Runnable popupWatchdog = this::destroyTempPopup;
    private String currentUrl;
    private String pageTitle;
    private int savedScrollY;
    private boolean loading;
    private boolean suspended;
    private boolean destroyed;
    private String dismissedCompatKey = "";
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCb;

    MacBrowserWindow(Context ctx, String winId, String initialUrl, String initialTitle, FullscreenHost host) {
        super(ctx);
        this.ctx = ctx;
        this.dp = ctx.getResources().getDisplayMetrics().density;
        this.winId = winId;
        this.host = host;
        String norm = MacBrowserPolicy.normalizeInputUrl(initialUrl);
        this.currentUrl = norm != null ? norm : "";
        this.pageTitle = initialTitle != null ? initialTitle : "";

        setOrientation(VERTICAL);
        setBackgroundColor(0xFF101428);

        // 1. Compact browser navigation toolbar (34dp)
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(6), px(4), px(6), px(4));
        bar.setBackgroundColor(0xFF1C2344);

        btnBack = navButton(ctx.getString(R.string.mac_br_back), ctx.getString(R.string.mac_br_back_desc), () -> {
            if (webView != null && webView.canGoBack()) webView.goBack();
        });
        btnFwd = navButton(ctx.getString(R.string.mac_br_fwd), ctx.getString(R.string.mac_br_fwd_desc), () -> {
            if (webView != null && webView.canGoForward()) webView.goForward();
        });
        btnReload = navButton(ctx.getString(R.string.mac_br_reload), ctx.getString(R.string.mac_br_reload_desc), () -> {
            if (suspended || webView == null) {
                resumeOrLoad(currentUrl);
            } else if (loading) {
                webView.stopLoading();
            } else {
                webView.reload();
            }
        });
        bar.addView(btnBack, navLp(28));
        bar.addView(btnFwd, navLp(28));
        bar.addView(btnReload, navLp(28));

        urlBar = new EditText(ctx);
        urlBar.setHint(R.string.mac_br_url_hint);
        urlBar.setHintTextColor(0x88BAC6FF);
        urlBar.setTextColor(0xFFFFFFFF);
        urlBar.setTextSize(10.5f);
        urlBar.setSingleLine(true);
        urlBar.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlBar.setPadding(px(10), px(3), px(10), px(3));
        urlBar.setBackground(roundBg(0xFF0E132B, 0x557B8CE0, 10));
        urlBar.setText(currentUrl);
        urlBar.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                navigateUserInput(urlBar.getText().toString());
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, px(26), 1f);
        uLp.leftMargin = px(6);
        uLp.rightMargin = px(6);
        bar.addView(urlBar, uLp);

        TextView chromeBtn = navButton(ctx.getString(R.string.mac_br_chrome), ctx.getString(R.string.mac_br_chrome), () -> {
            String target = !currentUrl.isEmpty() ? currentUrl : urlBar.getText().toString();
            String safe = MacBrowserPolicy.normalizeInputUrl(target);
            if (safe != null && host != null) host.onOpenInChrome(safe);
            else Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
        });
        chromeBtn.setTextSize(9.5f);
        chromeBtn.setPadding(px(8), 0, px(8), 0);
        bar.addView(chromeBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(26)));

        addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(34)));

        // 2. Thin loading progress bar (2dp)
        progress = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(2)));

        // 3. Honest compatibility warning strip (Google Sign-In / Netflix / DRM)
        compatBar = new LinearLayout(ctx);
        compatBar.setOrientation(HORIZONTAL);
        compatBar.setGravity(Gravity.CENTER_VERTICAL);
        compatBar.setBackgroundColor(0xFF423115);
        compatBar.setPadding(px(8), px(3), px(8), px(3));
        compatBar.setVisibility(View.GONE);
        compatText = new TextView(ctx);
        compatText.setTextColor(0xFFFFE29A);
        compatText.setTextSize(9.5f);
        compatText.setSingleLine(true);
        compatText.setEllipsize(TextUtils.TruncateAt.END);
        compatBar.addView(compatText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView dismissCompat = navButton(ctx.getString(R.string.mac_remove), ctx.getString(R.string.mac_remove), () -> {
            dismissedCompatKey = MacBrowserPolicy.compatibilityNotice(currentUrl);
            compatBar.setVisibility(View.GONE);
        });
        compatBar.addView(dismissCompat, navLp(22));
        addView(compatBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. WebView slot + lightweight suspended placeholder
        webSlot = new FrameLayout(ctx);
        suspendedView = buildSuspendedPlaceholder();
        webSlot.addView(suspendedView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        suspendedView.setVisibility(View.GONE);
        addView(webSlot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        updateNavButtons();
        updateCompatBanner(currentUrl);
        if (!currentUrl.isEmpty()) {
            resumeOrLoad(currentUrl);
        } else {
            showSuspendedState(true);
        }
    }

    void attachOwner(MacWindow win) {
        this.ownerWindow = win;
    }

    void navigateUserInput(String raw) {
        String safe = MacBrowserPolicy.normalizeInputUrl(raw);
        if (safe == null) {
            Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
            return;
        }
        dismissedCompatKey = "";
        resumeOrLoad(safe);
        if (webView != null) webView.requestFocus();
    }

    String getCurrentUrl() {
        return currentUrl;
    }

    boolean isSuspended() {
        return suspended;
    }

    private void resumeOrLoad(String url) {
        if (destroyed) return;
        String safe = MacBrowserPolicy.normalizeInputUrl(url);
        if (safe == null) {
            Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
            return;
        }
        currentUrl = safe;
        urlBar.setText(safe);
        updateCompatBanner(safe);
        ensureLiveSlot(this);
        if (webView == null) createAndAttachWebView();
        showSuspendedState(false);
        if (webView != null) {
            webView.onResume();
            webView.loadUrl(safe);
        }
        updateNavButtons();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createAndAttachWebView() {
        try {
            WebView wv = new WebView(ctx);
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(false);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setAllowFileAccessFromFileURLs(false);
            s.setAllowUniversalAccessFromFileURLs(false);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            s.setSafeBrowsingEnabled(true);
            s.setLoadWithOverviewMode(true);
            s.setUseWideViewPort(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);
            s.setSupportMultipleWindows(true);
            s.setJavaScriptCanOpenWindowsAutomatically(false);

            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, false);

            wv.setFocusable(true);
            wv.setFocusableInTouchMode(true);
            wv.setWebViewClient(buildClient());
            wv.setWebChromeClient(buildChromeClient());
            wv.setDownloadListener(buildDownloadListener());

            webSlot.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            this.webView = wv;
            this.suspended = false;
            touchLru(this);
        } catch (RuntimeException e) {
            // Release the reserved live slot so a failed WebView never blocks future windows.
            LIVE_LRU.remove(this);
            Toast.makeText(ctx, ctx.getString(R.string.mac_br_load_err, "WebView unavailable"), Toast.LENGTH_LONG).show();
            showSuspendedState(true);
        }
    }

    private WebViewClient buildClient() {
        return new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                if (MacBrowserPolicy.isAllowedNavigationUrl(url)) return false;
                Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                loading = true;
                if (url != null && MacBrowserPolicy.isAllowedNavigationUrl(url)) {
                    currentUrl = url;
                    urlBar.setText(url);
                    updateCompatBanner(url);
                }
                progress.setProgress(8);
                progress.setVisibility(View.VISIBLE);
                updateNavButtons();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                loading = false;
                progress.setVisibility(View.GONE);
                if (savedScrollY > 0) {
                    view.scrollTo(0, savedScrollY);
                    savedScrollY = 0;
                }
                updateNavButtons();
                flushCookies();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    loading = false;
                    progress.setVisibility(View.GONE);
                    String msg = err != null && err.getDescription() != null ? err.getDescription().toString() : "Error";
                    Toast.makeText(ctx, ctx.getString(R.string.mac_br_load_err, msg), Toast.LENGTH_SHORT).show();
                    updateNavButtons();
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel(); // Fail closed: never bypass invalid TLS certificates.
                loading = false;
                progress.setVisibility(View.GONE);
                Toast.makeText(ctx, R.string.mac_br_ssl_blocked, Toast.LENGTH_LONG).show();
                updateNavButtons();
            }
        };
    }

    private WebChromeClient buildChromeClient() {
        return new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                if (newProgress >= 100) progress.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) {
                    pageTitle = title.trim();
                    if (ownerWindow != null) ownerWindow.setTitleText(pageTitle);
                }
            }

            @SuppressLint("SetJavaScriptEnabled")
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (!isUserGesture || destroyed || resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                    return false;
                }
                destroyTempPopup();
                WebView tmp = new WebView(ctx);
                WebSettings ts = tmp.getSettings();
                ts.setJavaScriptEnabled(false);
                ts.setDomStorageEnabled(false);
                ts.setDatabaseEnabled(false);
                ts.setAllowFileAccess(false);
                ts.setAllowContentAccess(false);
                ts.setAllowFileAccessFromFileURLs(false);
                ts.setAllowUniversalAccessFromFileURLs(false);
                ts.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                ts.setSafeBrowsingEnabled(true);
                tmp.setWebChromeClient(new WebChromeClient() {
                    @Override
                    public void onCloseWindow(WebView window) {
                        destroyTempPopup();
                    }
                });
                tmp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        String u = req != null && req.getUrl() != null ? req.getUrl().toString() : "";
                        if (!destroyed && MacBrowserPolicy.POPUP_SAME_WINDOW.equals(MacBrowserPolicy.popupAction(u))) {
                            resumeOrLoad(u);
                        } else if (!destroyed) {
                            Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
                        }
                        post(MacBrowserWindow.this::destroyTempPopup);
                        return true;
                    }
                });
                // Temp popup never enters LIVE_LRU and auto-destructs if abandoned.
                tempPopupView = tmp;
                postDelayed(popupWatchdog, MacBrowserPolicy.POPUP_WATCHDOG_MS);
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(tmp);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (fullscreenView != null) {
                    if (callback != null) callback.onCustomViewHidden();
                    return;
                }
                fullscreenView = view;
                fullscreenCb = callback;
                if (host != null) host.onEnterFullscreen(view, callback);
            }

            @Override
            public void onHideCustomView() {
                exitFullscreenInternal();
            }
        };
    }

    private DownloadListener buildDownloadListener() {
        return (url, userAgent, contentDisposition, mimetype, contentLength) -> {
            String action = MacBrowserPolicy.downloadAction(url);
            if (MacBrowserPolicy.DL_BLOB_UNSUPPORTED.equals(action)) {
                Toast.makeText(ctx, R.string.mac_br_dl_unsupported, Toast.LENGTH_LONG).show();
                return;
            }
            if (!MacBrowserPolicy.DL_MANAGER.equals(action)) {
                Toast.makeText(ctx, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) {
                    Toast.makeText(ctx, R.string.mac_br_dl_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                String guessed = URLUtil.guessFileName(url, contentDisposition, mimetype);
                String fileName = MacBrowserPolicy.sanitizeDownloadFileName(
                        guessed != null && !guessed.trim().isEmpty()
                                ? guessed : MacBrowserPolicy.safeFileName(url, contentDisposition));
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setMimeType(mimetype);
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                if (userAgent != null && !userAgent.isEmpty() && userAgent.indexOf('\r') < 0 && userAgent.indexOf('\n') < 0) {
                    req.addRequestHeader("User-Agent", userAgent);
                }
                // Only attach cookies for exact same-host downloads to avoid leaking auth cross-host.
                if (MacBrowserPolicy.isSameHost(currentUrl, url)) {
                    String cookies = CookieManager.getInstance().getCookie(url);
                    if (cookies != null) req.addRequestHeader("Cookie", cookies);
                }
                dm.enqueue(req);
                Toast.makeText(ctx, ctx.getString(R.string.mac_br_dl_started, fileName), Toast.LENGTH_SHORT).show();
            } catch (RuntimeException e) {
                Toast.makeText(ctx, R.string.mac_br_dl_failed, Toast.LENGTH_SHORT).show();
            }
        };
    }

    private void exitFullscreenInternal() {
        if (fullscreenView == null && fullscreenCb == null) return;
        WebChromeClient.CustomViewCallback cb = fullscreenCb;
        fullscreenView = null;
        fullscreenCb = null;
        if (host != null) host.onExitFullscreen();
        if (cb != null) cb.onCustomViewHidden();
    }

    private void suspendWebView() {
        if (webView == null) return;
        savedScrollY = webView.getScrollY();
        destroyWebView();
        showSuspendedState(true);
        updateNavButtons();
    }

    private void destroyTempPopup() {
        removeCallbacks(popupWatchdog);
        if (tempPopupView == null) return;
        WebView tmp = tempPopupView;
        tempPopupView = null;
        tmp.stopLoading();
        tmp.setWebChromeClient(null);
        tmp.setWebViewClient(null);
        tmp.loadUrl("about:blank");
        tmp.clearHistory();
        tmp.removeAllViews();
        tmp.destroy();
    }

    private void destroyWebView() {
        destroyTempPopup();
        exitFullscreenInternal();
        LIVE_LRU.remove(this);
        flushCookies();
        if (webView == null) return;
        WebView wv = webView;
        webView = null;
        webSlot.removeView(wv);
        wv.stopLoading();
        wv.onPause();
        wv.setWebChromeClient(null);
        wv.setWebViewClient(null);
        wv.setDownloadListener(null);
        wv.loadUrl("about:blank");
        wv.clearHistory();
        wv.removeAllViews();
        wv.destroy();
    }

    private static void touchLru(MacBrowserWindow win) {
        LIVE_LRU.remove(win);
        LIVE_LRU.add(win);
    }

    private static void ensureLiveSlot(MacBrowserWindow activating) {
        List<String> ids = new ArrayList<>();
        for (MacBrowserWindow bw : LIVE_LRU) ids.add(bw.winId);
        List<String> evict = MacBrowserPolicy.selectEvictions(ids, activating.winId, MacBrowserPolicy.maxLiveWebViews);
        if (!evict.isEmpty()) {
            List<MacBrowserWindow> copy = new ArrayList<>(LIVE_LRU);
            for (MacBrowserWindow bw : copy) {
                if (evict.contains(bw.winId)) bw.suspendWebView();
            }
        }
        touchLru(activating);
    }

    private void showSuspendedState(boolean show) {
        suspended = show;
        suspendedView.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void updateNavButtons() {
        boolean canBack = webView != null && webView.canGoBack();
        boolean canFwd = webView != null && webView.canGoForward();
        btnBack.setAlpha(canBack ? 1f : 0.38f);
        btnFwd.setAlpha(canFwd ? 1f : 0.38f);
        btnReload.setText(loading ? R.string.mac_br_stop : R.string.mac_br_reload);
    }

    private void updateCompatBanner(String url) {
        String key = MacBrowserPolicy.compatibilityNotice(url);
        if (key.isEmpty() || key.equals(dismissedCompatKey)) {
            compatBar.setVisibility(View.GONE);
            return;
        }
        if (MacBrowserPolicy.COMPAT_GOOGLE_AUTH.equals(key)) {
            compatText.setText(R.string.mac_br_compat_google);
        } else if (MacBrowserPolicy.COMPAT_NETFLIX.equals(key)) {
            compatText.setText(R.string.mac_br_compat_netflix);
        } else {
            compatText.setText(R.string.mac_br_compat_drm);
        }
        compatBar.setVisibility(View.VISIBLE);
    }

    private void flushCookies() {
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {}
    }

    // ---- MacWindow.Lifecycle ----

    @Override
    public void onHostPause() {
        destroyTempPopup();
        exitFullscreenInternal();
        flushCookies();
        if (webView != null) webView.onPause();
    }

    @Override
    public void onForceExitFullscreen() {
        exitFullscreenInternal();
    }

    @Override
    public void onHostResume() {
        if (suspended && !currentUrl.isEmpty() && ownerWindow != null && ownerWindow.focused) {
            resumeOrLoad(currentUrl);
            return;
        }
        if (webView != null) {
            webView.onResume();
            touchLru(this);
        }
    }

    @Override
    public void onDestroyContent() {
        destroyed = true;
        destroyWebView();
        ownerWindow = null;
    }

    @Override
    public boolean usesHardwareSurface() {
        return true;
    }

    @Override
    public String getPreviewSubtitle() {
        String h = MacBrowserPolicy.extractHost(currentUrl);
        if (h.isEmpty()) h = pageTitle;
        return h + (suspended ? " · Suspended" : " · Live");
    }

    @Override
    public boolean onBackPressed() {
        if (fullscreenView != null) {
            exitFullscreenInternal();
            return true;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    @Override
    public void onMemoryTrim(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                && (ownerWindow == null || !ownerWindow.focused || ownerWindow.state == MacWindowState.MINIMIZED)) {
            suspendWebView();
        }
    }

    // ---- Lightweight UI builders ----

    private LinearLayout buildSuspendedPlaceholder() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xFF101428);
        box.setPadding(px(24), px(24), px(24), px(24));

        TextView msg = new TextView(ctx);
        msg.setText(R.string.mac_br_suspended);
        msg.setTextColor(0xCCBAC6FF);
        msg.setTextSize(11.5f);
        msg.setGravity(Gravity.CENTER);
        box.addView(msg);

        TextView btn = navButton(ctx.getString(R.string.mac_br_resume), ctx.getString(R.string.mac_br_resume),
                () -> resumeOrLoad(currentUrl));
        btn.setPadding(px(16), px(6), px(16), px(6));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = px(12);
        box.addView(btn, bLp);
        return box;
    }

    private TextView navButton(String text, String desc, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setContentDescription(desc);
        tv.setTextColor(0xF0FFFFFF);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(true);
        tv.setClickable(true);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, roundBg(0x557088FF, 0xFFFFFFFF, 8));
        bg.addState(new int[]{android.R.attr.state_pressed}, roundBg(0x557088FF, 0xFFFFFFFF, 8));
        bg.addState(new int[]{}, roundBg(0x28FFFFFF, 0x33FFFFFF, 8));
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private LinearLayout.LayoutParams navLp(int wDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(wDp), px(26));
        lp.rightMargin = px(4);
        return lp;
    }

    private GradientDrawable roundBg(int fill, int stroke, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(px(radiusDp));
        gd.setStroke(px(1), stroke);
        return gd;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }
}
