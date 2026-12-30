package io.github.mmuradc.webapps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Add, open and remove web apps. */
public class MainActivity extends Activity {
    private static final long PREVIEW_DELAY_MS = 650;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newCachedThreadPool();
    private final Runnable previewLater = () -> preview(null);

    private EditText urlField;
    private EditText nameField;
    private Switch hideToolbar;
    private Button install;
    private TextView status;
    private ViewGroup list;

    /** The preview for previewUrl; stale results are recognised by the URL. */
    private Site site;
    private String previewUrl;
    /** Name filled in from a preview, not typed by the user. */
    private String autoName = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        Insets.pad(findViewById(R.id.root));
        urlField = findViewById(R.id.url);
        nameField = findViewById(R.id.name);
        hideToolbar = findViewById(R.id.hide_toolbar);
        install = findViewById(R.id.install);
        status = findViewById(R.id.status);
        list = findViewById(R.id.list);

        urlField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(previewLater);
                handler.postDelayed(previewLater, PREVIEW_DELAY_MS);
            }
        });
        install.setOnClickListener(v -> install());
        if (state == null) acceptShared(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        acceptShared(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    /** "Share" from a browser fills in the address. */
    private void acceptShared(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return;
        Matcher m = Pattern.compile("https?://\\S+").matcher(text);
        if (m.find()) urlField.setText(m.group());
    }

    /** Loads the site in the URL field, then runs the callback (also when loading failed). */
    private void preview(Runnable then) {
        handler.removeCallbacks(previewLater);
        String url = Site.normalize(urlField.getText().toString());
        if (url != null && url.equals(previewUrl) && site != null) {
            if (then != null) then.run();
            return;
        }
        site = null;
        previewUrl = url;
        // Drop a name we filled in for the previous URL, but keep one the user typed.
        if (!autoName.isEmpty() && nameField.getText().toString().equals(autoName)) {
            nameField.setText("");
        }
        autoName = "";
        status.setText("");
        if (url == null) {
            if (then != null) then.run();
            return;
        }
        status.setText(R.string.checking);
        worker.execute(() -> {
            Site loaded = null;
            String error = null;
            try {
                loaded = Site.load(url);
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            Site result = loaded;
            String message = error;
            handler.post(() -> {
                if (!url.equals(previewUrl)) return;  // a newer URL took over
                site = result;
                if (result == null) {
                    status.setText(getString(R.string.preview_failed, message));
                } else {
                    status.setText(getString(result.hasManifest
                            ? R.string.manifest_found : R.string.no_manifest, result.url));
                    if (nameField.getText().toString().trim().isEmpty()) {
                        autoName = result.name;
                        nameField.setText(result.name);
                    }
                }
                if (then != null) then.run();
            });
        });
    }

    private void install() {
        if (Site.normalize(urlField.getText().toString()) == null) {
            status.setText(R.string.bad_url);
            return;
        }
        setBusy(true);
        preview(() -> {
            // An unreachable site can still be added; it may just be offline right now.
            String url = site != null ? site.url : previewUrl;
            String typed = nameField.getText().toString().trim();
            String name = !typed.isEmpty() ? typed : android.net.Uri.parse(url).getHost();
            WebApp app = new WebApp(UUID.randomUUID().toString(), name, url, hideToolbar.isChecked());
            List<String> icons = site != null ? site.icons : Collections.emptyList();
            worker.execute(() -> {
                Bitmap icon = Icons.download(icons);
                handler.post(() -> finishInstall(app, icon));
            });
        });
    }

    private void finishInstall(WebApp app, Bitmap icon) {
        if (icon != null) {
            try {
                app.saveIcon(this, icon);
            } catch (IOException e) {
                toast(e.getMessage());
            }
        }
        WebApp.add(this, app);
        setBusy(false);
        urlField.setText("");
        nameField.setText("");
        autoName = "";
        site = null;
        previewUrl = null;
        status.setText(getString(R.string.added, app.name));
        handler.removeCallbacks(previewLater);
        refresh();
        pin(app);
    }

    private void setBusy(boolean busy) {
        install.setEnabled(!busy);
        urlField.setEnabled(!busy);
        nameField.setEnabled(!busy);
        install.setText(busy ? R.string.adding : R.string.add);
    }

    private void pin(WebApp app) {
        ShortcutManager manager = getSystemService(ShortcutManager.class);
        if (manager == null || !manager.isRequestPinShortcutSupported()) {
            toast(getString(R.string.pin_unsupported));
            return;
        }
        manager.requestPinShortcut(new ShortcutInfo.Builder(this, app.id)
                .setShortLabel(app.name)
                .setIcon(Icon.createWithAdaptiveBitmap(app.icon(this)))
                .setIntent(app.launchIntent(this))
                .build(), null);
    }

    private void refresh() {
        list.removeAllViews();
        List<WebApp> apps = WebApp.all(this);
        findViewById(R.id.empty).setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
        for (WebApp app : apps) {
            View row = getLayoutInflater().inflate(R.layout.row, list, false);
            ((ImageView) row.findViewById(R.id.icon)).setImageBitmap(Icons.cropped(app.icon(this)));
            ((TextView) row.findViewById(R.id.title)).setText(app.name);
            ((TextView) row.findViewById(R.id.sub)).setText(app.url);
            row.setOnClickListener(v -> startActivity(app.launchIntent(this)));
            row.findViewById(R.id.pin).setOnClickListener(v -> pin(app));
            row.findViewById(R.id.remove).setOnClickListener(v -> confirmRemove(app));
            list.addView(row);
        }
    }

    private void confirmRemove(WebApp app) {
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.remove_title, app.name))
                .setMessage(R.string.remove_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.remove, (d, w) -> {
                    WebApp.remove(this, app);
                    // Apps cannot delete a pinned icon; it can only be greyed out.
                    ShortcutManager manager = getSystemService(ShortcutManager.class);
                    if (manager != null) {
                        manager.disableShortcuts(Collections.singletonList(app.id),
                                getString(R.string.app_removed));
                    }
                    refresh();
                })
                .show();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }
}
