package io.github.mmuradc.webapps;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** An installed web app, stored as JSON in the app's private preferences. */
final class WebApp {
    static final String SCHEME = "webapps";

    final String id;
    final String name;
    final String url;
    final boolean hideToolbar;

    WebApp(String id, String name, String url, boolean hideToolbar) {
        this.id = id;
        this.name = name;
        this.url = url;
        this.hideToolbar = hideToolbar;
    }

    Intent launchIntent(Context context) {
        return new Intent(Intent.ACTION_VIEW, Uri.fromParts(SCHEME, id, null),
                context, WebAppActivity.class);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("web_apps", Context.MODE_PRIVATE);
    }

    static List<WebApp> all(Context context) {
        List<WebApp> out = new ArrayList<>();
        try {
            JSONArray list = new JSONArray(prefs(context).getString("apps", "[]"));
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                out.add(new WebApp(o.getString("id"), o.getString("name"), o.getString("url"),
                        o.optBoolean("hideToolbar", true)));
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Stored web app list is damaged", e);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    static WebApp find(Context context, String id) {
        for (WebApp app : all(context)) {
            if (app.id.equals(id)) return app;
        }
        return null;
    }

    static void add(Context context, WebApp app) {
        List<WebApp> list = all(context);
        list.add(app);
        save(context, list);
    }

    static void remove(Context context, WebApp app) {
        List<WebApp> list = all(context);
        list.removeIf(a -> a.id.equals(app.id));
        save(context, list);
        app.iconFile(context).delete();
    }

    private static void save(Context context, List<WebApp> list) {
        JSONArray out = new JSONArray();
        try {
            for (WebApp a : list) {
                out.put(new JSONObject().put("id", a.id).put("name", a.name).put("url", a.url)
                        .put("hideToolbar", a.hideToolbar));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs(context).edit().putString("apps", out.toString()).apply();
    }

    private File iconFile(Context context) {
        return new File(context.getFilesDir(), "icon-" + id + ".png");
    }

    void saveIcon(Context context, Bitmap icon) throws IOException {
        try (FileOutputStream out = new FileOutputStream(iconFile(context))) {
            icon.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    Bitmap icon(Context context) {
        Bitmap saved = BitmapFactory.decodeFile(iconFile(context).getPath());
        return saved != null ? saved : Icons.letter(name);
    }
}
