package io.github.mmuradc.webapps;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.List;

/** Shows one web app in its own task. */
public class WebAppActivity extends Activity {
    private static final int PICK_FILE = 1;
    /** Links with these schemes may open another app; everything else unknown is ignored. */
    private static final List<String> EXTERNAL = Arrays.asList("mailto", "tel", "sms", "geo");

    private WebApp app;
    private WebView web;
    private FrameLayout root;
    private View fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ValueCallback<Uri[]> filePicked;
    private AlertDialog errorDialog;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri data = getIntent().getData();
        app = data == null ? null : WebApp.find(this, data.getSchemeSpecificPart());
        if (app == null) {
            toast(R.string.app_removed);
            finishAndRemoveTask();
            return;
        }
        setTitle(app.name);
        describeTask();
        setContentView(R.layout.web_app);
        root = findViewById(R.id.root);
        Insets.pad(root);
        ((TextView) findViewById(R.id.title)).setText(app.name);
        findViewById(R.id.toolbar).setVisibility(app.hideToolbar ? View.GONE : View.VISIBLE);
        findViewById(R.id.reload).setOnClickListener(v -> web.reload());
        findViewById(R.id.browser).setOnClickListener(v -> openInBrowser(Uri.parse(
                web.getUrl() != null ? web.getUrl() : app.url)));

        web = findViewById(R.id.web);
        setUpWebView();
        if (state == null || web.restoreState(state) == null) web.loadUrl(app.url);
    }

    @SuppressWarnings("deprecation")
    private void describeTask() {
        setTaskDescription(new ActivityManager.TaskDescription(
                app.name, Icons.cropped(app.icon(this))));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setUpWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportMultipleWindows(true);
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        web.setDownloadListener((url, agent, disposition, mime, length) ->
                download(url, agent, disposition, mime));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (errorDialog != null) errorDialog.dismiss();
        if (web != null) {
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (fullscreen != null) {
            leaveFullscreen();
        } else if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE || filePicked == null) return;
        Uri[] files = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                files = new Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < files.length; i++) {
                    files[i] = data.getClipData().getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                files = new Uri[] {data.getData()};
            }
        }
        filePicked.onReceiveValue(files);
        filePicked = null;
    }

    private static boolean isWeb(Uri uri) {
        return "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
    }

    private void openInBrowser(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_handler);
        }
    }

    private void download(String url, String agent, String disposition, String mime) {
        Uri uri = Uri.parse(url);
        if (!isWeb(uri)) {  // blob: and data: URLs exist only inside the page
            toast(R.string.download_unsupported);
            return;
        }
        String file = URLUtil.guessFileName(url, disposition, mime);
        DownloadManager.Request request = new DownloadManager.Request(uri)
                .setMimeType(mime)
                .setTitle(file)
                .addRequestHeader("User-Agent", agent)
                .setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        String cookies = CookieManager.getInstance().getCookie(url);
        if (cookies != null) request.addRequestHeader("Cookie", cookies);
        // Before Android 10 the shared folder needs a storage permission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, file);
        } else {
            request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, file);
        }
        getSystemService(DownloadManager.class).enqueue(request);
        toast(R.string.downloading);
    }

    private void leaveFullscreen() {
        if (fullscreen == null) return;
        root.removeView(fullscreen);
        fullscreen = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        fullscreenCallback.onCustomViewHidden();
        fullscreenCallback = null;
    }

    private void toast(int text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            // Other hosts stay inside too: sign-in pages often live on a different one.
            if (isWeb(uri)) return false;
            if (request.hasGesture() && EXTERNAL.contains(uri.getScheme())) openInBrowser(uri);
            return !"about".equals(uri.getScheme()) && !"blob".equals(uri.getScheme());
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!request.isForMainFrame() || isFinishing()) return;
            if (errorDialog != null) errorDialog.dismiss();
            // The toolbar may be hidden, so offer a way to reload here.
            errorDialog = new AlertDialog.Builder(WebAppActivity.this)
                    .setTitle(R.string.load_failed)
                    .setMessage(error.getDescription())
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.retry, (d, w) -> web.reload())
                    .show();
        }
    }

    private final class Chrome extends WebChromeClient {
        /** target=_blank: same host stays here, other hosts go to the browser. */
        @Override
        public boolean onCreateWindow(WebView view, boolean dialog, boolean gesture, Message result) {
            if (!gesture) return false;
            WebView popup = new WebView(WebAppActivity.this);
            popup.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    String host = Uri.parse(app.url).getHost();
                    if (isWeb(uri) && host != null && host.equalsIgnoreCase(uri.getHost())) {
                        web.loadUrl(uri.toString());
                    } else if (isWeb(uri) || EXTERNAL.contains(uri.getScheme())) {
                        openInBrowser(uri);
                    }
                    v.post(v::destroy);
                    return true;
                }
            });
            ((WebView.WebViewTransport) result.obj).setWebView(popup);
            result.sendToTarget();
            return true;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                FileChooserParams params) {
            if (filePicked != null) filePicked.onReceiveValue(null);
            filePicked = callback;
            Intent intent = params.createIntent();
            if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            try {
                startActivityForResult(intent, PICK_FILE);
            } catch (ActivityNotFoundException e) {
                filePicked = null;
                toast(R.string.no_handler);
                return false;
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (fullscreen != null) {
                callback.onCustomViewHidden();
                return;
            }
            fullscreen = view;
            fullscreenCallback = callback;
            view.setBackgroundColor(0xFF000000);
            root.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        @Override
        public void onHideCustomView() {
            leaveFullscreen();
        }
    }
}
