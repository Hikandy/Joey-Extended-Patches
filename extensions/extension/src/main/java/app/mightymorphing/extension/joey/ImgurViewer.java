package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Restores native Imgur album and gallery viewing inside Joey's IAActivity (which already inherits
 * our horizontal album viewer, thumbnail strip, grid overview, captions, and Super Zoom).
 *
 * Joey's original z8.e.b always bounced Imgur albums to the browser, z8.d.e failed on modern SEO
 * slug URLs (/gallery/slug-ID), and z8.d$a.c pointed at a defunct endpoint.
 */
public final class ImgurViewer {
    private static final String CLIENT_ID = "546c25a59c58ad7";
    private static final String AUTH_HEADER = "Client-ID " + CLIENT_ID;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final int CONNECT_TIMEOUT_S = 10;
    private static final int READ_TIMEOUT_S = 15;
    private static final int MAX_MULTI_IDS = 50;
    private static final int MAX_MULTI_FETCH = 10;
    private static final Pattern IMGUR_ID = Pattern.compile("^[A-Za-z0-9]{4,16}$");

    private static volatile Object sHttpClient;
    private static volatile boolean sHttpClientTried;

    private ImgurViewer() {
    }

    /** Hooked at the start of z8.e.b(String url, Context context). */
    public static boolean openAlbum(String url, Context context) {
        if (url == null || context == null || !ModernUi.imgurViewer(context)) return false;
        try {
            String key = extractAlbumKey(url);
            if (key == null || key.isEmpty()) return false;
            Class<?> activityClass = Class.forName("o.o.joey.Activities.IAActivity", true, context.getClassLoader());
            Intent intent = new Intent(context, activityClass);
            intent.putExtra("url", url);
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Hooked at the start of z8.d.e(String url).
     * Pure string parsing so it handles /a/ID, /gallery/slug-ID, /t/tag/ID, /r/sub/ID, and
     * comma-separated IDs without failing on SEO slugs or query/fragment suffixes.
     */
    public static String extractAlbumKey(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return "";
        int q = trimmed.indexOf('?');
        if (q >= 0) trimmed = trimmed.substring(0, q);
        int hash = trimmed.indexOf('#');
        if (hash >= 0) trimmed = trimmed.substring(0, hash);

        int schemeEnd = trimmed.indexOf("://");
        String afterScheme = schemeEnd >= 0 ? trimmed.substring(schemeEnd + 3) : trimmed;
        int slash = afterScheme.indexOf('/');
        if (slash < 0) return "";
        String host = afterScheme.substring(0, slash).toLowerCase(Locale.ROOT);
        int colon = host.indexOf(':');
        if (colon >= 0) host = host.substring(0, colon);
        if (!host.equals("imgur.com") && !host.endsWith(".imgur.com")) return "";

        String path = afterScheme.substring(slash);
        String[] rawParts = path.split("/");
        List<String> segments = new ArrayList<>();
        for (String p : rawParts) {
            if (!p.isEmpty()) segments.add(p);
        }
        if (segments.isEmpty()) return "";

        String first = segments.get(0).toLowerCase(Locale.ROOT);
        if (("a".equals(first) || "gallery".equals(first)) && segments.size() >= 2) {
            return extractIdFromSegment(segments.get(1));
        }
        if (("t".equals(first) || "r".equals(first)) && segments.size() >= 3) {
            return extractIdFromSegment(segments.get(2));
        }
        if (segments.size() == 1 && segments.get(0).contains(",")) {
            String[] items = segments.get(0).split(",");
            StringBuilder joined = new StringBuilder();
            int count = 0;
            for (String item : items) {
                if (count >= MAX_MULTI_IDS) break;
                String id = extractIdFromSegment(item);
                if (id.isEmpty()) continue;
                if (joined.length() > 0) joined.append(',');
                joined.append(id);
                count++;
            }
            if (count > 0) return "multi:" + joined;
        }
        return "";
    }

    private static String extractIdFromSegment(String seg) {
        if (seg == null || seg.isEmpty()) return "";
        int dot = seg.indexOf('.');
        String s = dot > 0 ? seg.substring(0, dot) : seg;
        int dash = s.lastIndexOf('-');
        if (dash >= 0 && dash + 1 < s.length()) {
            s = s.substring(dash + 1);
        }
        return IMGUR_ID.matcher(s).matches() ? s : "";
    }

    /**
     * Hooked at the start of z8.d$a.c(String albumKey).
     * Returns JSON matching Joey's o.o.joey.jacksonModels.a schema, or null to let Joey fall back.
     */
    public static String fetchAlbumJson(String albumKey) {
        if (albumKey == null || albumKey.isEmpty()) return null;
        try {
            if (albumKey.startsWith("multi:")) {
                return fetchMultiJson(albumKey.substring("multi:".length()));
            }
            String id = extractIdFromSegment(albumKey);
            if (id.isEmpty()) return null;

            String json = tryV1("https://api.imgur.com/post/v1/albums/" + id + "?client_id=" + CLIENT_ID + "&include=media");
            if (json != null) return json;

            json = tryV3("https://api.imgur.com/3/album/" + id);
            if (json != null) return json;

            json = tryV1("https://api.imgur.com/post/v1/media/" + id + "?client_id=" + CLIENT_ID + "&include=media");
            if (json != null) return json;

            json = tryV3("https://api.imgur.com/3/gallery/" + id);
            if (json != null) return json;

            return tryV3("https://api.imgur.com/3/image/" + id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String fetchMultiJson(String csv) {
        String[] parts = csv.split(",");
        JSONArray images = new JSONArray();
        int fetched = 0;
        for (String raw : parts) {
            String id = raw.trim();
            if (!IMGUR_ID.matcher(id).matches()) continue;
            JSONObject item = null;
            if (fetched < MAX_MULTI_FETCH) {
                fetched++;
                String body = httpGet("https://api.imgur.com/post/v1/media/" + id + "?client_id=" + CLIENT_ID + "&include=media", null);
                if (body != null) {
                    try {
                        String parsed = parseV1Post(body);
                        if (parsed != null) {
                            JSONArray arr = new JSONObject(parsed).getJSONObject("data").getJSONArray("images");
                            if (arr.length() > 0) item = arr.getJSONObject(0);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (item == null) {
                item = buildItem(id, ".jpg", "", "", 0, 0, 0L, false, false);
            }
            images.put(item);
            if (images.length() >= MAX_MULTI_IDS) break;
        }
        if (images.length() == 0) return null;
        return wrapJoeyResponse(images);
    }

    private static String tryV1(String url) {
        String body = httpGet(url, null);
        return body == null ? null : parseV1Post(body);
    }

    private static String tryV3(String url) {
        String body = httpGet(url, AUTH_HEADER);
        return body == null ? null : parseV3Data(body);
    }

    static String parseV1Post(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray media = root.optJSONArray("media");
            if (media == null || media.length() == 0) return null;
            String albumTitle = cleanText(root.optString("title", ""));
            String albumDesc = cleanText(root.optString("description", ""));
            int total = media.length();
            JSONArray out = new JSONArray();
            for (int i = 0; i < total; i++) {
                JSONObject m = media.optJSONObject(i);
                if (m == null) continue;
                String id = cleanText(m.optString("id", ""));
                if (id.isEmpty()) continue;
                JSONObject meta = m.optJSONObject("metadata");
                String title = meta != null ? cleanText(meta.optString("title", "")) : "";
                String desc = meta != null ? cleanText(meta.optString("description", "")) : "";
                if (title.isEmpty() && i == 0) title = albumTitle;
                if (desc.isEmpty() && total == 1) desc = albumDesc;
                boolean animated = meta != null && meta.optBoolean("is_animated", false);
                boolean looping = meta != null && meta.optBoolean("is_looping", false);
                String type = m.optString("type", "");
                String mime = m.optString("mime_type", "");
                String ext = normalizeExt(m.optString("ext", ""), type, mime, m.optString("url", ""), "", animated);
                boolean isVideo = ".mp4".equals(ext);
                out.put(buildItem(
                        id,
                        ext,
                        title,
                        desc,
                        m.optInt("width", 0),
                        m.optInt("height", 0),
                        m.optLong("size", 0L),
                        animated || isVideo,
                        isVideo || looping
                ));
            }
            return out.length() == 0 ? null : wrapJoeyResponse(out);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String parseV3Data(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            String albumTitle = cleanText(data.optString("title", ""));
            String albumDesc = cleanText(data.optString("description", ""));
            JSONArray src = data.optJSONArray("images");
            JSONArray list = new JSONArray();
            if (src != null && src.length() > 0) {
                for (int i = 0; i < src.length(); i++) {
                    JSONObject obj = src.optJSONObject(i);
                    if (obj != null) list.put(obj);
                }
            } else if (!cleanText(data.optString("id", "")).isEmpty()) {
                list.put(data);
            } else {
                return null;
            }
            int total = list.length();
            JSONArray out = new JSONArray();
            for (int i = 0; i < total; i++) {
                JSONObject m = list.getJSONObject(i);
                String id = cleanText(m.optString("id", ""));
                if (id.isEmpty()) continue;
                String title = cleanText(m.optString("title", ""));
                String desc = cleanText(m.optString("description", ""));
                if (title.isEmpty() && i == 0) title = albumTitle;
                if (desc.isEmpty() && total == 1) desc = albumDesc;
                boolean animated = m.optBoolean("animated", false);
                String type = m.optString("type", "");
                String link = m.optString("link", "");
                String mp4 = m.optString("mp4", "");
                String ext = normalizeExt("", type, type, link, mp4, animated);
                boolean isVideo = ".mp4".equals(ext);
                out.put(buildItem(
                        id,
                        ext,
                        title,
                        desc,
                        m.optInt("width", 0),
                        m.optInt("height", 0),
                        m.optLong("size", 0L),
                        animated || isVideo,
                        isVideo
                ));
            }
            return out.length() == 0 ? null : wrapJoeyResponse(out);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String normalizeExt(String ext, String type, String mime, String url, String mp4, boolean animated) {
        String e = ext == null ? "" : ext.trim().toLowerCase(Locale.ROOT);
        if (!e.isEmpty() && !e.startsWith(".")) e = "." + e;
        String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        String m = mime == null ? "" : mime.trim().toLowerCase(Locale.ROOT);
        if ((mp4 != null && !mp4.trim().isEmpty())
                || "video".equals(t)
                || m.startsWith("video/")
                || ".mp4".equals(e)
                || ".gifv".equals(e)
                || ".webm".equals(e)) {
            return ".mp4";
        }
        if (e.matches("^\\.[a-z0-9]{2,5}$")) {
            return e;
        }
        if (url != null && !url.isEmpty()) {
            String u = url;
            int q = u.indexOf('?');
            if (q >= 0) u = u.substring(0, q);
            int slash = u.lastIndexOf('/');
            int dot = u.lastIndexOf('.');
            if (dot > slash && dot + 1 < u.length()) {
                String uext = u.substring(dot).toLowerCase(Locale.ROOT);
                if (".mp4".equals(uext) || ".gifv".equals(uext) || ".webm".equals(uext)) return ".mp4";
                if (uext.matches("^\\.[a-z0-9]{2,5}$")) return uext;
            }
        }
        if (m.contains("png")) return ".png";
        if (m.contains("gif") || animated) return ".gif";
        if (m.contains("webp")) return ".webp";
        return ".jpg";
    }

    private static JSONObject buildItem(String id, String ext, String title, String description,
                                        int width, int height, long size,
                                        boolean animated, boolean video) {
        JSONObject item = new JSONObject();
        try {
            item.put("hash", id);
            item.put("ext", ext);
            item.put("title", title == null ? "" : title);
            item.put("description", description == null ? "" : description);
            item.put("width", width);
            item.put("height", height);
            item.put("size", size);
            item.put("animated", animated);
            item.put("prefer_video", video);
            item.put("looping", video);
        } catch (Throwable ignored) {
        }
        return item;
    }

    private static String wrapJoeyResponse(JSONArray images) {
        try {
            JSONObject data = new JSONObject();
            data.put("count", images.length());
            data.put("images", images);
            JSONObject root = new JSONObject();
            root.put("success", true);
            root.put("status", 200);
            root.put("data", data);
            return root.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String cleanText(String s) {
        if (s == null || "null".equals(s)) return "";
        return s.trim();
    }

    private static String httpGet(String url, String authHeader) {
        String ok = httpGetOkHttp(url, authHeader);
        if (ok != null) return ok;
        return httpGetUrlConnection(url, authHeader);
    }

    private static Object getOkHttpClient() {
        if (sHttpClientTried) return sHttpClient;
        synchronized (ImgurViewer.class) {
            if (sHttpClientTried) return sHttpClient;
            sHttpClientTried = true;
            try {
                Object base = Class.forName("zd.r1").getMethod("k").invoke(null);
                if (base == null) return null;
                Object builder = base.getClass().getMethod("newBuilder").invoke(base);
                Class<?> bc = builder.getClass();
                bc.getMethod("connectTimeout", long.class, TimeUnit.class).invoke(builder, (long) CONNECT_TIMEOUT_S, TimeUnit.SECONDS);
                bc.getMethod("readTimeout", long.class, TimeUnit.class).invoke(builder, (long) READ_TIMEOUT_S, TimeUnit.SECONDS);
                sHttpClient = bc.getMethod("build").invoke(builder);
            } catch (Throwable ignored) {
                sHttpClient = null;
            }
            return sHttpClient;
        }
    }

    private static volatile OkHttpHandles sOkHttpHandles;

    private static final class OkHttpHandles {
        final ClassLoader loader;
        final Constructor<?> cReqBuilder;
        final Method mUrl;
        final Method mHeader;
        final Method mBuild;
        final Method mNewCall;
        final Method mExecute;
        final Method mCode;
        final Method mBody;
        final Method mBodyString;
        final Method mClose;

        OkHttpHandles(ClassLoader cl, Class<?> clientClass) throws Exception {
            this.loader = cl;
            Class<?> reqBuilderClass = Class.forName("okhttp3.Request$Builder", true, cl);
            Class<?> reqClass = Class.forName("okhttp3.Request", true, cl);
            Class<?> callClass = Class.forName("okhttp3.Call", true, cl);
            Class<?> respClass = Class.forName("okhttp3.Response", true, cl);
            Class<?> respBodyClass = Class.forName("okhttp3.ResponseBody", true, cl);

            this.cReqBuilder = reqBuilderClass.getConstructor();
            this.mUrl = reqBuilderClass.getMethod("url", String.class);
            this.mHeader = reqBuilderClass.getMethod("header", String.class, String.class);
            this.mBuild = reqBuilderClass.getMethod("build");
            this.mNewCall = clientClass.getMethod("newCall", reqClass);
            this.mExecute = callClass.getMethod("execute");
            this.mCode = respClass.getMethod("code");
            this.mBody = respClass.getMethod("body");
            this.mBodyString = respBodyClass.getMethod("string");
            this.mClose = respClass.getMethod("close");
        }
    }

    private static OkHttpHandles okHttpHandles(Object client) throws Exception {
        ClassLoader cl = client.getClass().getClassLoader();
        OkHttpHandles h = sOkHttpHandles;
        if (h != null && h.loader == cl) return h;
        synchronized (ImgurViewer.class) {
            h = sOkHttpHandles;
            if (h != null && h.loader == cl) return h;
            h = new OkHttpHandles(cl, client.getClass());
            sOkHttpHandles = h;
            return h;
        }
    }

    private static String httpGetOkHttp(String url, String authHeader) {
        Object client = getOkHttpClient();
        if (client == null) return null;
        OkHttpHandles h = null;
        Object resp = null;
        try {
            h = okHttpHandles(client);
            Object rb = h.cReqBuilder.newInstance();
            h.mUrl.invoke(rb, url);
            h.mHeader.invoke(rb, "User-Agent", USER_AGENT);
            h.mHeader.invoke(rb, "Accept", "application/json");
            if (authHeader != null) {
                h.mHeader.invoke(rb, "Authorization", authHeader);
            }
            Object req = h.mBuild.invoke(rb);
            Object call = h.mNewCall.invoke(client, req);
            resp = h.mExecute.invoke(call);
            int code = (Integer) h.mCode.invoke(resp);
            if (code != 200) return null;
            Object body = h.mBody.invoke(resp);
            if (body == null) return null;
            Object str = h.mBodyString.invoke(body);
            return str instanceof String ? (String) str : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (resp != null && h != null) {
                try {
                    h.mClose.invoke(resp);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String httpGetUrlConnection(String url, String authHeader) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_S * 1000);
            conn.setReadTimeout(READ_TIMEOUT_S * 1000);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            if (authHeader != null) {
                conn.setRequestProperty("Authorization", authHeader);
            }
            if (conn.getResponseCode() != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
