package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Batch downloader for Joey album viewers (Reddit galleries, Imgur albums, Vgy albums).
 * Adds a "Download all (N)" floating pill and upgrades Joey's toolbar "Download album" action.
 */
@SuppressWarnings("unused")
public final class AlbumDownloader {
    private static final String PREFS = "mighty_morphing";
    private static final String KEY_ENABLED = "album_download_enabled";
    private static final String KEY_PILL = "album_download_pill";
    private static final String KEY_SUBFOLDER = "album_download_subfolder";
    private static final String KEY_CONFIRM = "album_download_confirm";

    private static final String CHANNEL_ID = "morphe_album_downloads";
    private static final String CHANNEL_NAME = "Album downloads";
    private static final int JOEY_MENU_DOWNLOAD_ID = 0x7f0a0279;
    private static final int MENU_ID_DOWNLOAD_ALL = 0x4d4f0081;
    private static final int PILL_TAG = 0x4d4f0082;
    private static final int IO_BUFFER_BYTES = 32 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_SUBFOLDER_LEN = 60;
    private static final int MAX_FILENAME_LEN = 120;

    private static volatile Handler sMain;
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger NOTIF_SEQ = new AtomicInteger(49200);
    private static final Map<String, Integer> RES_IDS = new ConcurrentHashMap<>();
    private static final Map<String, Object> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Object> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Object MISSING = new Object();

    private static volatile ThreadPoolExecutor sWorker;
    private static volatile boolean sChannelCreated;
    private static volatile Boolean sEnabled;
    private static volatile Boolean sShowPill;
    private static volatile Boolean sUseSubfolder;
    private static volatile Boolean sConfirm;
    private static volatile boolean sPrefsWatched;
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_WATCH =
            (sp, key) -> clearCache(key);

    private AlbumDownloader() {
    }

    // --- Settings in "mighty_morphing" SharedPreferences ---

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        SharedPreferences sp = prefs(context);
        boolean val = sp.getBoolean(KEY_ENABLED, true);
        sEnabled = val;
        return val;
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static boolean showPill(Context context) {
        Boolean cached = sShowPill;
        if (cached != null) return cached;
        if (context == null) return true;
        boolean val = prefs(context).getBoolean(KEY_PILL, true);
        sShowPill = val;
        return val;
    }

    public static void setShowPill(Context context, boolean show) {
        sShowPill = show;
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_PILL, show).apply();
    }

    public static boolean useSubfolder(Context context) {
        Boolean cached = sUseSubfolder;
        if (cached != null) return cached;
        if (context == null) return true;
        boolean val = prefs(context).getBoolean(KEY_SUBFOLDER, true);
        sUseSubfolder = val;
        return val;
    }

    public static void setUseSubfolder(Context context, boolean enabled) {
        sUseSubfolder = enabled;
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_SUBFOLDER, enabled).apply();
    }

    public static boolean confirmBeforeDownload(Context context) {
        Boolean cached = sConfirm;
        if (cached != null) return cached;
        if (context == null) return false;
        boolean val = prefs(context).getBoolean(KEY_CONFIRM, false);
        sConfirm = val;
        return val;
    }

    public static void setConfirmBeforeDownload(Context context, boolean confirm) {
        sConfirm = confirm;
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_CONFIRM, confirm).apply();
    }

    static void clearCache(String key) {
        if (key == null || KEY_ENABLED.equals(key)) sEnabled = null;
        if (key == null || KEY_PILL.equals(key)) sShowPill = null;
        if (key == null || KEY_SUBFOLDER.equals(key)) sUseSubfolder = null;
        if (key == null || KEY_CONFIRM.equals(key)) sConfirm = null;
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences sp = (app != null ? app : context).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sPrefsWatched) {
            synchronized (AlbumDownloader.class) {
                if (!sPrefsWatched) {
                    try {
                        sp.registerOnSharedPreferenceChangeListener(PREFS_WATCH);
                        sPrefsWatched = true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return sp;
    }

    // --- Hook entrypoints called from BaseAlbumActivity ---

    /** Hooked after MenuInflater.inflate in BaseAlbumActivity.onCreateOptionsMenu(Menu). */
    public static void onCreateOptionsMenu(Activity activity, Menu menu) {
        if (activity == null || menu == null) return;
        try {
            if (!isEnabled(activity)) return;
            int count = extractItemCount(activity);
            String label = formatButtonLabel(count);
            MenuItem joeyItem = menu.findItem(JOEY_MENU_DOWNLOAD_ID);
            if (joeyItem != null) {
                joeyItem.setTitle(label);
                joeyItem.setVisible(true);
                return;
            }
            MenuItem ours = menu.findItem(MENU_ID_DOWNLOAD_ALL);
            if (ours == null) {
                ours = menu.add(Menu.NONE, MENU_ID_DOWNLOAD_ALL, 100, label);
                ours.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
            } else {
                ours.setTitle(label);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the start of BaseAlbumActivity.onOptionsItemSelected(MenuItem). */
    public static boolean onOptionsItemSelected(Activity activity, MenuItem item) {
        if (activity == null || item == null) return false;
        try {
            if (item.getItemId() != MENU_ID_DOWNLOAD_ALL) return false;
            if (!isEnabled(activity)) return false;
            triggerDownload(activity, false);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Hooked at the end of BaseAlbumActivity.onResume(). */
    public static void attach(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (!isEnabled(activity) || !showPill(activity)) {
                hideExistingPill(activity);
                return;
            }
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor == null) return;
            Object existing = decor.getTag(PILL_TAG);
            if (existing instanceof PillState) {
                refreshPill((PillState) existing);
                return;
            }
            PillState state = new PillState(activity);
            decor.setTag(PILL_TAG, state);
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnPreDrawListener(() -> {
                    try {
                        updatePill(state);
                    } catch (Throwable ignored) {
                    }
                    return true;
                });
            }
            decor.post(() -> {
                try {
                    updatePill(state);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** Hooked at the start of BaseAlbumActivity.y3() once album items are loaded. */
    public static void onItemsReady(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (!isEnabled(activity)) return;
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null) {
                Object existing = decor.getTag(PILL_TAG);
                if (existing instanceof PillState) {
                    refreshPill((PillState) existing);
                }
            }
            if (extractItemCount(activity) > 0) {
                activity.invalidateOptionsMenu();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Replaces BaseAlbumActivity.z3() (called on a background thread by Joey's menu item 0x7f0a0279).
     * Falls back to Joey's original A3() when disabled or when no items can be extracted.
     */
    public static void downloadFromJoeyMenu(Activity activity) {
        if (activity == null) return;
        try {
            if (!isEnabled(activity)) {
                invokeFallbackA3(activity);
                return;
            }
            main().post(() -> {
                try {
                    if (!triggerDownload(activity, true)) {
                        invokeFallbackA3(activity);
                    }
                } catch (Throwable ignored) {
                    invokeFallbackA3(activity);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void invokeFallbackA3(Activity activity) {
        try {
            Method m = findMethod(activity.getClass(), "A3");
            if (m != null) m.invoke(activity);
        } catch (Throwable ignored) {
        }
    }

    private static boolean triggerDownload(Activity activity, boolean allowFallbackWhenEmpty) {
        if (activity == null || activity.isFinishing()) return false;
        AlbumPlan plan = extractPlan(activity);
        if (plan == null || plan.items.isEmpty()) {
            if (!allowFallbackWhenEmpty) {
                toast(activity.getApplicationContext(), "Album is still loading");
            }
            return false;
        }
        if (IN_FLIGHT.contains(plan.key)) {
            toast(activity.getApplicationContext(), "Already downloading this album");
            return true;
        }
        if (confirmBeforeDownload(activity)) {
            showConfirmDialog(activity, plan);
        } else {
            startPlan(activity.getApplicationContext(), plan);
        }
        return true;
    }

    private static void showConfirmDialog(Activity activity, AlbumPlan plan) {
        int count = plan.items.size();
        String msg = count == 1 ? "Download 1 item?" : "Download " + count + " items?";
        new AlertDialog.Builder(activity)
                .setTitle("Download all")
                .setMessage(msg + "\n" + plan.title)
                .setPositiveButton("Download", (d, w) -> startPlan(activity.getApplicationContext(), plan))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static void startPlan(Context appCtx, AlbumPlan plan) {
        if (appCtx == null || plan == null || plan.items.isEmpty()) return;
        Context ctx = appCtx.getApplicationContext() != null ? appCtx.getApplicationContext() : appCtx;
        if (!IN_FLIGHT.add(plan.key)) {
            toast(ctx, "Already downloading this album");
            return;
        }
        int total = plan.items.size();
        toast(ctx, total == 1 ? "Downloading 1 item\u2026" : "Downloading " + total + " items\u2026");
        final int notifId = NOTIF_SEQ.incrementAndGet();
        final boolean subfolder = useSubfolder(ctx);
        showProgressNotification(ctx, notifId, plan.title, formatProgressText(1, total), 0, total, true);
        getWorker().execute(() -> {
            try {
                runBatchDownload(ctx, plan, subfolder, notifId);
            } catch (Throwable t) {
                showCompleteNotification(ctx, notifId, plan.title, "Album download failed");
                toast(ctx, "Album download failed");
            } finally {
                IN_FLIGHT.remove(plan.key);
            }
        });
    }

    private static void runBatchDownload(Context appCtx, AlbumPlan plan, boolean useSubfolder, int notifId) {
        List<AlbumItem> items = plan.items;
        int total = items.size();
        int saved = 0;
        int failed = 0;
        String folderName = useSubfolder ? sanitizeSubfolder(plan.title, plan.key) : null;

        // Resolve/create SAF subfolder once if Joey has a configured SAF tree URI.
        Uri treeUri = getJoeyTreeUri();
        Uri safTargetUri = null;
        if (treeUri != null) {
            safTargetUri = folderName != null
                    ? getOrCreateSafSubfolder(appCtx, treeUri, folderName)
                    : treeUri;
        }

        for (int i = 0; i < total; i++) {
            AlbumItem item = items.get(i);
            int oneBased = i + 1;
            showProgressNotification(appCtx, notifId, plan.title,
                    formatProgressText(oneBased, total), i, total, false);
            try {
                boolean ok = downloadAndSaveItem(appCtx, item, oneBased, total, plan.title, folderName, safTargetUri);
                if (ok) saved++;
                else failed++;
            } catch (Throwable ignored) {
                failed++;
            }
        }

        String summary = formatSummaryText(saved, failed);
        showCompleteNotification(appCtx, notifId, plan.title, summary);
        toast(appCtx, summary);
    }

    private static boolean downloadAndSaveItem(
            Context appCtx,
            AlbumItem item,
            int oneBasedIndex,
            int totalCount,
            String albumTitle,
            String subfolder,
            Uri safTargetUri
    ) {
        if (item == null || !isHttpUrl(item.url)) return false;

        boolean useVideoStream = item.video || isVideoUrl(item.url);
        InputStream in = null;
        HttpURLConnection conn = null;
        String contentType = null;
        try {
            if (!useVideoStream) {
                // Reuse FastImageLoader so HTTP/2 + multi-thread Range chunking work automatically.
                try {
                    in = FastImageLoader.getStreamFromNetwork(appCtx, item.url, null);
                } catch (Throwable ignored) {
                    in = null;
                }
            }
            if (in == null) {
                conn = openFollowingRedirects(item.url);
                if (conn == null) return false;
                contentType = conn.getContentType();
                in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_BYTES);
            }

            boolean isVideo = useVideoStream || isVideoMime(contentType);
            String ext = detectExtension(item.url, contentType, isVideo);
            String mime = mimeTypeForExtension(ext);
            String fileName = buildItemFileName(oneBasedIndex, totalCount, albumTitle,
                    item.nameHint != null && !item.nameHint.isEmpty() ? item.nameHint : item.url,
                    contentType, isVideo);

            if (safTargetUri != null) {
                if (saveStreamToSaf(appCtx, safTargetUri, in, fileName, mime)) return true;
                // Do not retry the already-partially-consumed stream on fallback.
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveStreamToMediaStore(appCtx, in, fileName, mime, subfolder, isVideo);
            }
            return saveStreamToLegacy(appCtx, in, fileName, mime, subfolder);
        } catch (Throwable ignored) {
            return false;
        } finally {
            closeQuietly(in);
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static HttpURLConnection openFollowingRedirects(String urlStr) throws IOException {
        String current = urlStr;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!isHttpUrl(current)) return null;
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Joey");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return conn;
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) return null;
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            conn.disconnect();
            return null;
        }
        return null;
    }

    // --- Storage helpers (SAF subfolder -> MediaStore API 29+ -> legacy external Pictures/Joey) ---

    private static Uri getJoeyTreeUri() {
        try {
            Class<?> cls = Class.forName("mb.k");
            Method e = findMethod(cls, "e");
            if (e == null) return null;
            Object manager = e.invoke(null);
            if (manager == null) return null;
            Method d = findMethod(manager.getClass(), "d");
            if (d == null) return null;
            Object uri = d.invoke(manager);
            return uri instanceof Uri ? (Uri) uri : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Uri getOrCreateSafSubfolder(Context appCtx, Uri treeUri, String folderName) {
        ContentResolver resolver = appCtx.getContentResolver();
        try {
            String docId = DocumentsContract.isDocumentUri(appCtx, treeUri)
                    ? DocumentsContract.getDocumentId(treeUri)
                    : DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
            try (Cursor c = resolver.query(
                    childrenUri,
                    new String[]{
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE
                    },
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String id = c.getString(0);
                        String name = c.getString(1);
                        String mime = c.getString(2);
                        if (folderName.equals(name) && DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                            return DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return DocumentsContract.createDocument(
                    resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, folderName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean saveStreamToSaf(Context appCtx, Uri parentDirUri, InputStream in,
                                           String fileName, String mime) {
        ContentResolver resolver = appCtx.getContentResolver();
        Uri created = null;
        try {
            created = DocumentsContract.createDocument(resolver, parentDirUri, mime, fileName);
            if (created == null) return false;
            try (OutputStream out = resolver.openOutputStream(created)) {
                if (out == null) throw new IOException("openOutputStream returned null");
                long bytes = copyStream(in, out);
                if (bytes <= 0L) throw new IOException("Empty download");
            }
            return true;
        } catch (Throwable ignored) {
            if (created != null) {
                try {
                    DocumentsContract.deleteDocument(resolver, created);
                } catch (Throwable ignored2) {
                }
            }
            return false;
        }
    }

    private static boolean saveStreamToMediaStore(Context appCtx, InputStream in, String fileName,
                                                  String mime, String subfolder, boolean isVideo) {
        ContentResolver resolver = appCtx.getContentResolver();
        Uri itemUri = null;
        try {
            String baseDir = isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES;
            String relPath = subfolder != null && !subfolder.isEmpty()
                    ? baseDir + "/Joey/" + subfolder
                    : baseDir + "/Joey";
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = isVideo
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            itemUri = resolver.insert(collection, values);
            if (itemUri == null) return false;
            try (OutputStream out = resolver.openOutputStream(itemUri)) {
                if (out == null) throw new IOException("openOutputStream returned null");
                long bytes = copyStream(in, out);
                if (bytes <= 0L) throw new IOException("Empty download");
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(itemUri, values, null, null);
            return true;
        } catch (Throwable ignored) {
            if (itemUri != null) {
                try {
                    resolver.delete(itemUri, null, null);
                } catch (Throwable ignored2) {
                }
            }
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean saveStreamToLegacy(Context appCtx, InputStream in, String fileName,
                                              String mime, String subfolder) {
        File dst = null;
        try {
            File base = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Joey");
            File dir = subfolder != null && !subfolder.isEmpty() ? new File(base, subfolder) : base;
            if (!dir.exists() && !dir.mkdirs()) return false;
            dst = new File(dir, fileName);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), IO_BUFFER_BYTES)) {
                long bytes = copyStream(in, out);
                if (bytes <= 0L) throw new IOException("Empty download");
            }
            MediaScannerConnection.scanFile(appCtx, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
            return true;
        } catch (Throwable ignored) {
            if (dst != null && dst.exists()) {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                } catch (Throwable ignored2) {
                }
            }
            return false;
        }
    }

    private static long copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[IO_BUFFER_BYTES];
        long total = 0L;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) {
                out.write(buf, 0, n);
                total += n;
            }
        }
        out.flush();
        return total;
    }

    // --- Floating "Download all" pill overlay ---

    private static final class PillState {
        final WeakReference<Activity> activityRef;
        FrameLayout container;
        TextView pill;
        View toolbar;
        View toolbarParent;
        View appbar;
        int lastCount = -1;
        boolean shown = true;
        int lastToolbarVis = -1;
        float lastToolbarAlpha = -1f;
        int lastToolbarTop = Integer.MIN_VALUE;
        float lastToolbarTy = Float.NaN;
        int lastParentTop = Integer.MIN_VALUE;
        float lastParentTy = Float.NaN;
        int lastAppbarVis = -1;
        int lastAppbarTop = Integer.MIN_VALUE;
        float lastAppbarTy = Float.NaN;
        int lastTopMargin = -1;
        boolean toolbarChecked;

        PillState(Activity activity) {
            this.activityRef = new WeakReference<>(activity);
        }
    }

    private static void hideExistingPill(Activity activity) {
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor == null) return;
            Object existing = decor.getTag(PILL_TAG);
            if (existing instanceof PillState && ((PillState) existing).pill != null) {
                ((PillState) existing).pill.setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshPill(PillState state) {
        Activity activity = state.activityRef.get();
        if (activity == null || activity.isFinishing()) return;
        if (!showPill(activity) || !isEnabled(activity)) {
            if (state.pill != null) state.pill.setVisibility(View.GONE);
            return;
        }
        if (state.pill == null) {
            buildPill(activity, state);
        }
        if (state.pill == null) return;
        int count = extractItemCount(activity);
        if (count != state.lastCount) {
            state.lastCount = count;
            state.pill.setText(formatButtonLabel(count));
        }
        state.pill.setVisibility(count > 0 && state.shown ? View.VISIBLE : View.GONE);
        state.toolbarChecked = false;
        placePill(activity, state);
    }

    private static void buildPill(Activity activity, PillState state) {
        View pager = findView(activity.getWindow().getDecorView(), "viewPager");
        if (pager == null || !(pager.getParent() instanceof ViewGroup)) return;
        ViewGroup frame = (ViewGroup) pager.getParent();

        FrameLayout container = new FrameLayout(activity);
        container.setClipChildren(false);
        container.setClickable(false);
        container.setFocusable(false);

        TextView pill = new TextView(activity);
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pill.setSingleLine(true);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x99000000);
        bg.setCornerRadius(dp(activity, 16));
        bg.setStroke(Math.max(1, dp(activity, 1)), 0x33FFFFFF);
        pill.setBackground(bg);
        pill.setContentDescription("Download all album items");
        pill.setVisibility(View.GONE);
        pill.setOnClickListener(v -> {
            Activity a = state.activityRef.get();
            if (a != null && !a.isFinishing()) {
                triggerDownload(a, false);
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.rightMargin = dp(activity, 16);
        lp.topMargin = dp(activity, 64);
        container.addView(pill, lp);

        int at = frame.indexOfChild(pager) + 1;
        View appbar = findView(frame, "appbar");
        if (appbar != null && appbar.getParent() == frame) at = frame.indexOfChild(appbar);
        frame.addView(container, at, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        state.container = container;
        state.pill = pill;
        state.appbar = appbar;
    }

    private static void updatePill(PillState state) {
        Activity activity = state.activityRef.get();
        if (activity == null || activity.isFinishing()) return;
        if (!isEnabled(activity) || !showPill(activity)) {
            if (state.pill != null && state.pill.getVisibility() != View.GONE) {
                state.pill.setVisibility(View.GONE);
            }
            return;
        }
        if (state.pill == null) {
            buildPill(activity, state);
            if (state.pill == null) return;
        }

        // O(1) fast path when toolbar state is unchanged.
        if (state.toolbarChecked && toolbarUnchanged(state)) {
            return;
        }

        View decor = activity.getWindow().getDecorView();
        View toolbar = state.toolbar;
        if (toolbar == null || !toolbar.isAttachedToWindow()) {
            toolbar = findView(decor, "toolbar");
            state.toolbar = toolbar;
            state.appbar = findView(decor, "appbar");
        }
        int count = extractItemCount(activity);
        if (count != state.lastCount) {
            state.lastCount = count;
            state.pill.setText(formatButtonLabel(count));
        }
        boolean toolbarShown = toolbar == null
                || (toolbar.getVisibility() == View.VISIBLE && toolbar.getAlpha() > 0.5f);
        snapshotToolbar(state);
        placePill(activity, state);

        boolean shouldShow = count > 0 && toolbarShown;
        if (shouldShow != state.shown) {
            state.shown = shouldShow;
            state.pill.animate().cancel();
            if (shouldShow) {
                state.pill.setVisibility(View.VISIBLE);
                state.pill.animate().alpha(1f).setDuration(180).start();
            } else {
                state.pill.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                    if (!state.shown && state.pill != null) state.pill.setVisibility(View.GONE);
                }).start();
            }
        } else if (shouldShow && state.pill.getVisibility() != View.VISIBLE) {
            state.pill.setAlpha(1f);
            state.pill.setVisibility(View.VISIBLE);
        }
    }

    private static void placePill(Activity activity, PillState state) {
        if (state.pill == null || state.container == null) return;
        View toolbar = state.toolbar;
        if (toolbar == null || toolbar.getHeight() <= 0) return;
        int[] tLoc = new int[2];
        int[] cLoc = new int[2];
        toolbar.getLocationInWindow(tLoc);
        state.container.getLocationInWindow(cLoc);
        int topMargin = Math.max(dp(activity, 8), (tLoc[1] - cLoc[1]) + toolbar.getHeight() + dp(activity, 8));
        if (topMargin == state.lastTopMargin) return;
        state.lastTopMargin = topMargin;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) state.pill.getLayoutParams();
        lp.topMargin = topMargin;
        state.pill.setLayoutParams(lp);
    }

    private static boolean toolbarUnchanged(PillState s) {
        View toolbar = s.toolbar;
        if (toolbar == null) return true;
        if (!toolbar.isAttachedToWindow()) return false;
        if (toolbar.getVisibility() != s.lastToolbarVis
                || toolbar.getAlpha() != s.lastToolbarAlpha
                || toolbar.getTop() != s.lastToolbarTop
                || toolbar.getTranslationY() != s.lastToolbarTy) {
            return false;
        }
        View parent = s.toolbarParent;
        if (parent != null) {
            if (toolbar.getParent() != parent) return false;
            if (parent.getTop() != s.lastParentTop || parent.getTranslationY() != s.lastParentTy) {
                return false;
            }
        }
        View appbar = s.appbar;
        if (appbar != null) {
            if (!appbar.isAttachedToWindow()) return false;
            if (appbar.getVisibility() != s.lastAppbarVis
                    || appbar.getTop() != s.lastAppbarTop
                    || appbar.getTranslationY() != s.lastAppbarTy) {
                return false;
            }
        }
        return true;
    }

    private static void snapshotToolbar(PillState s) {
        s.toolbarChecked = true;
        View toolbar = s.toolbar;
        if (toolbar == null) return;
        s.lastToolbarVis = toolbar.getVisibility();
        s.lastToolbarAlpha = toolbar.getAlpha();
        s.lastToolbarTop = toolbar.getTop();
        s.lastToolbarTy = toolbar.getTranslationY();
        View parent = toolbar.getParent() instanceof View ? (View) toolbar.getParent() : null;
        s.toolbarParent = parent;
        if (parent != null) {
            s.lastParentTop = parent.getTop();
            s.lastParentTy = parent.getTranslationY();
        }
        View appbar = s.appbar;
        if (appbar != null) {
            s.lastAppbarVis = appbar.getVisibility();
            s.lastAppbarTop = appbar.getTop();
            s.lastAppbarTy = appbar.getTranslationY();
        }
    }

    // --- Album item & title extraction ---

    static final class AlbumItem {
        final String url;
        final String nameHint;
        final boolean video;

        AlbumItem(String url, String nameHint, boolean video) {
            this.url = url;
            this.nameHint = nameHint;
            this.video = video;
        }
    }

    static final class AlbumPlan {
        final String key;
        final String title;
        final List<AlbumItem> items;

        AlbumPlan(String key, String title, List<AlbumItem> items) {
            this.key = key;
            this.title = title;
            this.items = items;
        }
    }

    private static int extractItemCount(Activity activity) {
        try {
            Class<?> type = activity.getClass();
            for (; type != null; type = type.getSuperclass()) {
                String name = type.getName();
                if (name.endsWith(".RedditGalleryActivity")) {
                    Object list = readField(activity, type, "d1");
                    return list instanceof List ? ((List<?>) list).size() : 0;
                }
                if (name.endsWith(".IAActivity")) {
                    Object list = readField(activity, type, "e1");
                    return list instanceof List ? ((List<?>) list).size() : 0;
                }
                if (name.endsWith(".VgyAlbumActivity")) {
                    Object list = readField(activity, type, "d1");
                    return list instanceof List ? ((List<?>) list).size() : 0;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static AlbumPlan extractPlan(Activity activity) {
        String albumUrl = readAlbumUrl(activity);
        String title = null;
        List<AlbumItem> raw = Collections.emptyList();

        for (Class<?> type = activity.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.endsWith(".RedditGalleryActivity")) {
                Object listObj = readField(activity, type, "d1");
                if (listObj instanceof List) {
                    raw = extractFromRedditItems((List<?>) listObj);
                }
                Object sub = readField(activity, type, "e1");
                title = firstNonEmpty(
                        invokeString(sub, "m", "title"),
                        invokeString(sub, "d0"),
                        invokeString(sub, "w"),
                        extractSlugFromUrl(albumUrl));
                break;
            }
            if (name.endsWith(".IAActivity")) {
                Object listObj = readField(activity, type, "e1");
                if (listObj instanceof List) {
                    raw = extractFromImgurItems((List<?>) listObj);
                }
                title = firstNonEmpty(
                        readIntentTitle(activity),
                        extractSlugFromUrl(albumUrl),
                        "imgur_album");
                break;
            }
            if (name.endsWith(".VgyAlbumActivity")) {
                Object listObj = readField(activity, type, "d1");
                if (listObj instanceof List) {
                    raw = extractFromVgyItems((List<?>) listObj);
                }
                Object model = readField(activity, type, "c1");
                title = firstNonEmpty(
                        invokeString(model, "a"),
                        invokeString(model, "b"),
                        extractSlugFromUrl(albumUrl),
                        "vgy_album");
                break;
            }
        }

        List<AlbumItem> deduped = deduplicateItems(raw);
        if (deduped.isEmpty()) return null;
        String safeTitle = firstNonEmpty(title, "album");
        String key = buildAlbumKey(albumUrl, safeTitle, deduped);
        return new AlbumPlan(key, safeTitle, deduped);
    }

    /** Extracts downloadable items from Joey's RedditGalleryActivity items (La9/b;). */
    static List<AlbumItem> extractFromRedditItems(List<?> items) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<AlbumItem> out = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item == null) continue;
            // La9/b;.g() returns full URL (s.mp4 / s.u / s.gif); .d(int) returns largest preview < maxWidth.
            String url = firstNonEmpty(invokeString(item, "g"), invokeIntString(item, "d", Integer.MAX_VALUE));
            url = unescapeUrl(url);
            if (!isHttpUrl(url)) continue;
            String type = invokeString(item, "f");
            String mediaId = invokeString(item, "b");
            boolean isVideo = isVideoUrl(url)
                    || (type != null && type.toLowerCase(Locale.US).contains("video"));
            out.add(new AlbumItem(url, mediaId, isVideo));
        }
        return out;
    }

    /** Extracts downloadable items from Joey's IAActivity items (Lo/o/joey/jacksonModels/f;). */
    static List<AlbumItem> extractFromImgurItems(List<?> items) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<AlbumItem> out = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item == null) continue;
            boolean animated = invokeBoolean(item, "g");
            String mp4Url = animated ? invokeString(item, "i") : null;
            String url = firstNonEmpty(mp4Url, invokeString(item, "m"), invokeString(item, "l"));
            url = unescapeUrl(url);
            if (url != null && url.toLowerCase(Locale.US).endsWith(".gifv")) {
                url = url.substring(0, url.length() - 5) + ".mp4";
            }
            if (!isHttpUrl(url)) continue;
            String hint = firstNonEmpty(invokeString(item, "b"), invokeString(item, "d"));
            boolean isVideo = animated || isVideoUrl(url);
            out.add(new AlbumItem(url, hint, isVideo));
        }
        return out;
    }

    /** Extracts downloadable items from Joey's VgyAlbumActivity items (List<String>). */
    static List<AlbumItem> extractFromVgyItems(List<?> items) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<AlbumItem> out = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item == null) continue;
            String url = unescapeUrl(item instanceof String ? (String) item : String.valueOf(item));
            if (!isHttpUrl(url)) continue;
            out.add(new AlbumItem(url, null, isVideoUrl(url)));
        }
        return out;
    }

    private static String readAlbumUrl(Activity activity) {
        for (Class<?> type = activity.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().endsWith(".BaseAlbumActivity")) {
                Object val = readField(activity, type, "S0");
                return val instanceof String ? (String) val : null;
            }
        }
        return null;
    }

    private static String readIntentTitle(Activity activity) {
        try {
            Intent intent = activity.getIntent();
            if (intent == null) return null;
            String title = intent.getStringExtra("ALBUM_TITLE");
            if (title == null || title.trim().isEmpty()) title = intent.getStringExtra("TITLE");
            return title;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // --- Pure-Java helpers (unit-tested by AlbumDownloaderTest) ---

    static List<AlbumItem> deduplicateItems(List<AlbumItem> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        Set<String> seen = new LinkedHashSet<>();
        List<AlbumItem> out = new ArrayList<>(raw.size());
        for (AlbumItem item : raw) {
            if (item == null) continue;
            String cleanUrl = unescapeUrl(item.url);
            if (!isHttpUrl(cleanUrl)) continue;
            String key = normalizeUrlForDedup(cleanUrl);
            if (seen.add(key)) {
                out.add(cleanUrl.equals(item.url) ? item : new AlbumItem(cleanUrl, item.nameHint, item.video));
            }
        }
        return out;
    }

    static String normalizeUrlForDedup(String url) {
        if (url == null) return "";
        String s = unescapeUrl(url).trim();
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int schemeEnd = s.indexOf("://");
        if (schemeEnd > 0) {
            String scheme = s.substring(0, schemeEnd).toLowerCase(Locale.US);
            int pathStart = s.indexOf('/', schemeEnd + 3);
            if (pathStart > 0) {
                String host = s.substring(schemeEnd + 3, pathStart).toLowerCase(Locale.US);
                return scheme + "://" + host + s.substring(pathStart);
            }
            return s.toLowerCase(Locale.US);
        }
        return s;
    }

    static String buildAlbumKey(String albumUrl, String title, List<AlbumItem> items) {
        if (albumUrl != null && !albumUrl.trim().isEmpty()) {
            return normalizeUrlForDedup(albumUrl);
        }
        String first = (items != null && !items.isEmpty() && items.get(0) != null)
                ? normalizeUrlForDedup(items.get(0).url) : "";
        return sanitizeSegment(title, "album", 40) + "|" + first;
    }

    static String sanitizeSegment(String raw, String fallback, int maxLen) {
        String s = raw == null ? "" : raw;
        // Replace control chars and filesystem-reserved characters with underscores.
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else if (Character.isWhitespace(c)) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString()
                .replaceAll("_+", "_")
                .replaceAll("^[._ ]+|[._ ]+$", "");
        if (cleaned.length() > maxLen && maxLen > 0) {
            cleaned = cleaned.substring(0, maxLen).replaceAll("[._ ]+$", "");
        }
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return fallback;
        }
        return cleaned;
    }

    static String sanitizeSubfolder(String title, String fallbackId) {
        String cleaned = sanitizeSegment(title, "", MAX_SUBFOLDER_LEN);
        if (!cleaned.isEmpty()) return cleaned;
        String id = sanitizeSegment(fallbackId, "untitled", 32);
        return "album_" + id;
    }

    static String indexPrefix(int oneBasedIndex, int totalCount) {
        int safeIdx = Math.max(1, oneBasedIndex);
        int digits = Math.max(2, String.valueOf(Math.max(1, totalCount)).length());
        return String.format(Locale.US, "%0" + digits + "d", safeIdx);
    }

    static String detectExtension(String url, String contentType, boolean isVideoHint) {
        String fromMime = extFromContentType(contentType);
        if (fromMime != null) return fromMime;

        if (url != null && !url.isEmpty()) {
            String path = url;
            int hash = path.indexOf('#');
            if (hash >= 0) path = path.substring(0, hash);
            String query = "";
            int q = path.indexOf('?');
            if (q >= 0) {
                query = path.substring(q + 1).toLowerCase(Locale.US);
                path = path.substring(0, q);
            }
            int slash = path.lastIndexOf('/');
            String leaf = slash >= 0 ? path.substring(slash + 1) : path;
            String lowerLeaf = leaf.toLowerCase(Locale.US);
            if (lowerLeaf.endsWith(".gifv")) return ".mp4";
            int dot = lowerLeaf.lastIndexOf('.');
            if (dot > 0 && lowerLeaf.length() - dot <= 5) {
                String ext = lowerLeaf.substring(dot);
                if (isKnownExtension(ext)) return ".jpeg".equals(ext) ? ".jpg" : ext;
            }
            if (!query.isEmpty()) {
                String formatExt = extFromFormatQuery(query);
                if (formatExt != null) return formatExt;
            }
        }
        return isVideoHint ? ".mp4" : ".jpg";
    }

    private static String extFromContentType(String contentType) {
        if (contentType == null) return null;
        String mime = contentType.trim().toLowerCase(Locale.US);
        int semi = mime.indexOf(';');
        if (semi >= 0) mime = mime.substring(0, semi).trim();
        if ("image/jpeg".equals(mime) || "image/jpg".equals(mime) || "image/pjpeg".equals(mime)) return ".jpg";
        if ("image/png".equals(mime)) return ".png";
        if ("image/gif".equals(mime)) return ".gif";
        if ("image/webp".equals(mime)) return ".webp";
        if ("image/avif".equals(mime)) return ".avif";
        if ("video/mp4".equals(mime)) return ".mp4";
        if ("video/webm".equals(mime)) return ".webm";
        return null;
    }

    private static String extFromFormatQuery(String lowerQuery) {
        String[] params = lowerQuery.split("&");
        for (String param : params) {
            if (param.startsWith("format=")) {
                String val = param.substring(7);
                if ("pjpg".equals(val) || "jpg".equals(val) || "jpeg".equals(val)) return ".jpg";
                if ("png".equals(val)) return ".png";
                if ("webp".equals(val)) return ".webp";
                if ("gif".equals(val)) return ".gif";
                if ("mp4".equals(val)) return ".mp4";
            }
        }
        return null;
    }

    private static boolean isKnownExtension(String ext) {
        return ".jpg".equals(ext) || ".jpeg".equals(ext) || ".png".equals(ext)
                || ".gif".equals(ext) || ".webp".equals(ext) || ".avif".equals(ext)
                || ".mp4".equals(ext) || ".webm".equals(ext);
    }

    static String mimeTypeForExtension(String ext) {
        if (ext == null) return "application/octet-stream";
        String lower = ext.toLowerCase(Locale.US);
        if (".jpg".equals(lower) || ".jpeg".equals(lower)) return "image/jpeg";
        if (".png".equals(lower)) return "image/png";
        if (".gif".equals(lower)) return "image/gif";
        if (".webp".equals(lower)) return "image/webp";
        if (".avif".equals(lower)) return "image/avif";
        if (".mp4".equals(lower)) return "video/mp4";
        if (".webm".equals(lower)) return "video/webm";
        return "application/octet-stream";
    }

    static boolean isVideoUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        if (lower.contains("v.redd.it")) return true;
        int hash = lower.indexOf('#');
        if (hash >= 0) lower = lower.substring(0, hash);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        return lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".gifv");
    }

    static boolean isVideoMime(String contentType) {
        return contentType != null && contentType.trim().toLowerCase(Locale.US).startsWith("video/");
    }

    static String buildItemFileName(int oneBasedIndex, int totalCount, String albumTitle,
                                    String itemHintOrUrl, String contentType, boolean isVideoHint) {
        String prefix = indexPrefix(oneBasedIndex, totalCount);
        String ext = detectExtension(itemHintOrUrl, contentType, isVideoHint);
        String rawStem = albumTitle;
        String safeStem = sanitizeSegment(rawStem, "item", 48);
        String hintStem = extractLeafStem(itemHintOrUrl);
        if (!hintStem.isEmpty() && !hintStem.equalsIgnoreCase(safeStem)) {
            int room = MAX_FILENAME_LEN - prefix.length() - 1 - safeStem.length() - 1 - ext.length();
            if (room >= 8) {
                String shortHint = sanitizeSegment(hintStem, "", Math.min(24, room));
                if (!shortHint.isEmpty()) {
                    return prefix + "_" + safeStem + "_" + shortHint + ext;
                }
            }
        }
        int maxStem = Math.max(8, MAX_FILENAME_LEN - prefix.length() - 1 - ext.length());
        if (safeStem.length() > maxStem) {
            safeStem = safeStem.substring(0, maxStem).replaceAll("[._ ]+$", "");
            if (safeStem.isEmpty()) safeStem = "item";
        }
        return prefix + "_" + safeStem + ext;
    }

    private static String extractLeafStem(String hintOrUrl) {
        if (hintOrUrl == null || hintOrUrl.trim().isEmpty()) return "";
        String s = hintOrUrl.trim();
        if (isHttpUrl(s)) {
            int hash = s.indexOf('#');
            if (hash >= 0) s = s.substring(0, hash);
            int q = s.indexOf('?');
            if (q >= 0) s = s.substring(0, q);
            int slash = s.lastIndexOf('/');
            if (slash >= 0) s = s.substring(slash + 1);
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.length() - dot <= 5) {
                String tail = s.substring(dot).toLowerCase(Locale.US);
                if (isKnownExtension(tail) || ".gifv".equals(tail)) {
                    s = s.substring(0, dot);
                }
            }
        }
        return sanitizeSegment(s, "", 32);
    }

    static String extractSlugFromUrl(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        String s = url.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.endsWith("/") && s.length() > 1) s = s.substring(0, s.length() - 1);
        int slash = s.lastIndexOf('/');
        if (slash >= 0 && slash < s.length() - 1) return s.substring(slash + 1);
        return null;
    }

    static String formatProgressText(int currentOneBased, int total) {
        return "Downloading album " + currentOneBased + "/" + total;
    }

    static String formatSummaryText(int saved, int failed) {
        if (failed <= 0) {
            return "Saved " + saved + (saved == 1 ? " item" : " items");
        }
        if (saved <= 0) {
            return "Failed to save " + failed + (failed == 1 ? " item" : " items");
        }
        return "Saved " + saved + (saved == 1 ? " item" : " items") + ", " + failed + " failed";
    }

    static String formatButtonLabel(int count) {
        return count > 0 ? "Download all (" + count + ")" : "Download all";
    }

    private static boolean isHttpUrl(String url) {
        if (url == null || url.length() < 8) return false;
        return url.regionMatches(true, 0, "http://", 0, 7)
                || url.regionMatches(true, 0, "https://", 0, 8);
    }

    private static String unescapeUrl(String url) {
        if (url == null) return null;
        return url.replace("&amp;", "&").trim();
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }

    // --- Notifications (POST_NOTIFICATIONS safe on API 33+) ---

    private static boolean canPostNotifications(Context appCtx) {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return appCtx.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureChannel(NotificationManager nm) {
        if (sChannelCreated || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            sChannelCreated = true;
        } catch (Throwable ignored) {
        }
    }

    private static int smallIcon(Context appCtx) {
        try {
            int icon = appCtx.getApplicationInfo().icon;
            return icon != 0 ? icon : android.R.drawable.stat_sys_download;
        } catch (Throwable ignored) {
            return android.R.drawable.stat_sys_download;
        }
    }

    @SuppressWarnings("deprecation")
    private static void showProgressNotification(Context appCtx, int notifId, String title,
                                                 String text, int progress, int max, boolean indeterminate) {
        if (!canPostNotifications(appCtx)) return;
        try {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(appCtx, CHANNEL_ID)
                    : new Notification.Builder(appCtx);
            b.setSmallIcon(smallIcon(appCtx))
                    .setContentTitle(title != null && !title.isEmpty() ? title : "Album download")
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(Math.max(1, max), Math.max(0, progress), indeterminate);
            nm.notify(notifId, b.build());
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private static void showCompleteNotification(Context appCtx, int notifId, String title, String summary) {
        if (!canPostNotifications(appCtx)) return;
        try {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(appCtx, CHANNEL_ID)
                    : new Notification.Builder(appCtx);
            b.setSmallIcon(smallIcon(appCtx))
                    .setContentTitle(title != null && !title.isEmpty() ? title : "Album download")
                    .setContentText(summary)
                    .setAutoCancel(true);
            Intent launch = appCtx.getPackageManager().getLaunchIntentForPackage(appCtx.getPackageName());
            if (launch != null) {
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
                b.setContentIntent(PendingIntent.getActivity(appCtx, notifId, launch, flags));
            }
            nm.notify(notifId, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static Handler main() {
        Handler h = sMain;
        if (h != null) return h;
        synchronized (AlbumDownloader.class) {
            h = sMain;
            if (h == null) {
                h = new Handler(Looper.getMainLooper());
                sMain = h;
            }
            return h;
        }
    }

    private static void toast(Context appCtx, String msg) {
        if (appCtx == null || msg == null) return;
        main().post(() -> {
            try {
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }

    // --- Idle-timeout single daemon worker thread ---

    private static ThreadPoolExecutor getWorker() {
        ThreadPoolExecutor exec = sWorker;
        if (exec != null) return exec;
        synchronized (AlbumDownloader.class) {
            exec = sWorker;
            if (exec != null) return exec;
            ThreadFactory factory = r -> {
                Thread t = new Thread(r, "morphe-album-dl");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            };
            exec = new ThreadPoolExecutor(
                    1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
            exec.allowCoreThreadTimeOut(true);
            sWorker = exec;
            return exec;
        }
    }

    // --- Cached reflection & resource helpers ---

    private static Object readField(Object target, Class<?> owner, String fieldName) {
        String key = owner.getName() + "#" + fieldName;
        Object cached = FIELD_CACHE.get(key);
        if (cached == MISSING) return null;
        try {
            Field f;
            if (cached instanceof Field) {
                f = (Field) cached;
            } else {
                f = owner.getDeclaredField(fieldName);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
            }
            return f.get(target);
        } catch (NoSuchFieldException e) {
            FIELD_CACHE.put(key, MISSING);
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
        StringBuilder sb = new StringBuilder(owner.getName()).append('#').append(name);
        for (Class<?> p : params) sb.append(',').append(p.getName());
        String key = sb.toString();
        Object cached = METHOD_CACHE.get(key);
        if (cached == MISSING) return null;
        if (cached instanceof Method) return (Method) cached;
        try {
            Method m = owner.getMethod(name, params);
            METHOD_CACHE.put(key, m);
            return m;
        } catch (NoSuchMethodException e) {
            METHOD_CACHE.put(key, MISSING);
            return null;
        }
    }

    private static String invokeString(Object target, String methodName, Object... args) {
        if (target == null) return null;
        try {
            Class<?>[] params = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) params[i] = args[i].getClass();
            Method m = findMethod(target.getClass(), methodName, params);
            if (m == null) return null;
            Object res = m.invoke(target, args);
            return res instanceof String ? (String) res : (res != null ? String.valueOf(res) : null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String invokeIntString(Object target, String methodName, int arg) {
        if (target == null) return null;
        try {
            Method m = findMethod(target.getClass(), methodName, int.class);
            if (m == null) return null;
            Object res = m.invoke(target, arg);
            return res instanceof String ? (String) res : (res != null ? String.valueOf(res) : null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean invokeBoolean(Object target, String methodName) {
        if (target == null) return false;
        try {
            Method m = findMethod(target.getClass(), methodName);
            if (m == null) return false;
            Object res = m.invoke(target);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static View findView(View root, String name) {
        if (root == null) return null;
        Context ctx = root.getContext();
        String key = ctx.getPackageName() + ":id/" + name;
        Integer id = RES_IDS.get(key);
        if (id == null) {
            id = ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
            RES_IDS.put(key, id);
        }
        return id == 0 ? null : root.findViewById(id);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
