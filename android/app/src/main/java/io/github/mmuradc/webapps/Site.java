package io.github.mmuradc.webapps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What we learn about a site from its page and web app manifest. */
final class Site {
    private static final String UA =
            "Mozilla/5.0 (Android 14; Mobile; rv:130.0) Gecko/130.0 Firefox/130.0";
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 10;

    private static final Pattern LINK = Pattern.compile("<link\\s[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE =
            Pattern.compile("<title[^>]*>([^<]*)</title>", Pattern.CASE_INSENSITIVE);

    String url;
    String name;
    boolean hasManifest;
    /** Icon candidates, best first. */
    final List<String> icons = new ArrayList<>();

    static final class Response {
        final byte[] body;
        final URL url;

        Response(byte[] body, URL url) {
            this.body = body;
            this.url = url;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /** Adds a missing scheme; returns null unless the result is an http(s) URL. */
    static String normalize(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return null;
        if (!s.contains("://")) s = "http://" + s;
        try {
            URL u = new URL(s);
            String scheme = u.getProtocol();
            if (!scheme.equals("http") && !scheme.equals("https")) return null;
            if (u.getHost().isEmpty() || s.matches(".*\\s.*")) return null;
            return s;
        } catch (MalformedURLException e) {
            return null;
        }
    }

    static Response get(String address) throws IOException {
        URL url = new URL(address);
        // HttpURLConnection does not follow http -> https by itself.
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (!url.getProtocol().equals("http") && !url.getProtocol().equals("https")) {
                throw new IOException("Unsupported URL: " + url);
            }
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            try {
                c.setConnectTimeout(12000);
                c.setReadTimeout(12000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", UA);
                int code = c.getResponseCode();
                String location = c.getHeaderField("Location");
                if (code >= 300 && code < 400 && location != null) {
                    url = new URL(url, location);
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code + ": " + url);
                return new Response(read(c.getInputStream()), url);
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("Too many redirects: " + address);
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("Response is too large");
        }
        return out.toByteArray();
    }

    static Site load(String address) throws IOException {
        Response page = get(address);
        String html = page.text();
        Site site = new Site();
        site.url = address;

        URL manifestUrl = null;
        JSONObject manifest = new JSONObject();
        List<String> pageIcons = new ArrayList<>();
        Matcher links = LINK.matcher(html);
        while (links.find()) {
            String rel = attribute(links.group(), "rel");
            String href = attribute(links.group(), "href");
            if (rel == null || href == null) continue;
            rel = " " + rel.toLowerCase(java.util.Locale.ROOT) + " ";
            if (rel.contains(" manifest ") && manifestUrl == null) {
                try {
                    URL candidate = new URL(page.url, href);
                    manifest = new JSONObject(get(candidate.toString()).text());
                    manifestUrl = candidate;
                } catch (IOException | JSONException e) {
                    manifest = new JSONObject();
                }
            } else if (rel.contains(" apple-touch-icon ")) {
                addUrl(pageIcons, 0, page.url, href);
            } else if (rel.contains(" icon ")) {
                addUrl(pageIcons, pageIcons.size(), page.url, href);
            }
        }
        site.hasManifest = manifestUrl != null;

        // Follow http -> https and similar. A redirect to another host without a manifest
        // may just be an external login page, so the address is left alone then.
        URL requested = new URL(address);
        if (!sameOrigin(requested, page.url)) {
            if (requested.getHost().equalsIgnoreCase(page.url.getHost())) {
                site.url = new URL(page.url, requested.getFile().isEmpty() ? "/" : requested.getFile())
                        .toString();
            } else if (site.hasManifest) {
                site.url = page.url.toString();
            }
        }
        if (site.hasManifest) {
            String start = manifest.optString("start_url");
            if (!start.isEmpty()) {
                try {
                    URL u = new URL(manifestUrl, start);
                    if (sameOrigin(u, new URL(site.url))) site.url = u.toString();
                } catch (MalformedURLException ignored) {
                    // Keep the page address.
                }
            }
            addManifestIcons(site.icons, manifest.optJSONArray("icons"), manifestUrl);
        }
        site.icons.addAll(pageIcons);
        addUrl(site.icons, site.icons.size(), page.url, "/favicon.ico");

        site.name = manifest.optString("name").trim();
        if (site.name.isEmpty()) site.name = manifest.optString("short_name").trim();
        if (site.name.isEmpty()) {
            Matcher title = TITLE.matcher(html);
            if (title.find()) site.name = unescape(title.group(1)).trim();
        }
        if (site.name.isEmpty()) site.name = requested.getHost();
        return site;
    }

    /** Largest icon first. SVG is skipped because Android cannot decode it. */
    private static void addManifestIcons(List<String> out, JSONArray icons, URL base) {
        if (icons == null) return;
        List<Integer> sizes = new ArrayList<>();
        for (int i = 0; i < icons.length(); i++) {
            JSONObject icon = icons.optJSONObject(i);
            if (icon == null) continue;
            String src = icon.optString("src");
            if (src.isEmpty() || src.contains(".svg") || icon.optString("type").contains("svg")) continue;
            if (icon.optString("purpose").trim().equals("monochrome")) continue;
            int size = 0;
            Matcher m = Pattern.compile("(\\d{1,5})[xX]\\d").matcher(icon.optString("sizes"));
            while (m.find()) size = Math.max(size, Integer.parseInt(m.group(1)));
            int at = 0;
            while (at < sizes.size() && sizes.get(at) >= size) at++;
            if (addUrl(out, at, base, src)) sizes.add(at, size);
        }
    }

    private static boolean addUrl(List<String> out, int at, URL base, String href) {
        try {
            out.add(at, new URL(base, href).toString());
            return true;
        } catch (MalformedURLException e) {
            return false;
        }
    }

    static String attribute(String tag, String name) {
        Matcher m = Pattern.compile(
                "\\s" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))",
                Pattern.CASE_INSENSITIVE).matcher(tag);
        if (!m.find()) return null;
        for (int i = 1; i <= 3; i++) {
            if (m.group(i) != null) return unescape(m.group(i)).trim();
        }
        return null;
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&");
    }

    private static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equals(b.getProtocol())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URL u) {
        return u.getPort() == -1 ? u.getDefaultPort() : u.getPort();
    }
}
