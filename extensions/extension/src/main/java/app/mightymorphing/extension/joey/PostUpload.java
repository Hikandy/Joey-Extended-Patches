package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles post media uploads (images, GIFs, and videos) directly to Reddit using streaming
 * multipart S3 uploads, JPEG video poster thumbnails, and optional body text on media posts
 * (`image`, `video`, `videogif`, `link`). Also converts inline `reddit-media:` markers in
 * `self` posts to `richtext_json`.
 */
public final class PostUpload {
    private static final String TAG = "MightyPostUpload";
    static final String MEDIA_BODY_TAG = "mm_media_body";
    static final String VIDEO_GIF_TAG = "mm_video_gif_toggle";

    private static final int ID_IMAGE_CONTAINER = 0x7f0a03a3;
    private static final int ID_MEDIA_FILE_NAME = 0x7f0a0450;
    private static final int ID_PREVIEW_IMAGE = 0x7f0a0520;
    private static final int MAX_POSTER_DIM = 1280;
    private static final int STREAM_BUFFER_SIZE = 32 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 30_000;
    private static final int LEASE_READ_TIMEOUT_MS = 25_000;
    private static final int UPLOAD_READ_TIMEOUT_MS = 120_000;
    private static final String USER_AGENT = "Joey:o.o.joey:2.1.6.5";

    private static final Pattern XML_LOCATION = Pattern.compile(
            "<Location>(.*?)</Location>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final ThreadLocal<String> PENDING_BODY = new ThreadLocal<>();

    private PostUpload() {}

    // region UI attachment & draft guard

    /**
     * Attaches an optional body text EditText and a hidden "Post as GIF (no sound)" toggle
     * to SubmitActivity's Media tab container (`id/imageContainer`).
     */
    public static void attachBodyUi(Activity activity) {
        if (activity == null) return;
        try {
            ViewGroup container = findViewGroup(activity, "imageContainer", ID_IMAGE_CONTAINER);
            if (container == null) return;
            if (container.findViewWithTag(MEDIA_BODY_TAG) != null) return;

            View fileNameView = findView(activity, "media_file_name_textview", ID_MEDIA_FILE_NAME);
            View previewView = findView(activity, "previewImage", ID_PREVIEW_IMAGE);

            int insertIdx = container.getChildCount();
            if (fileNameView != null) {
                int idx = container.indexOfChild(fileNameView);
                if (idx >= 0) insertIdx = idx;
            } else if (previewView != null) {
                int idx = container.indexOfChild(previewView);
                if (idx >= 0) insertIdx = idx;
            }

            EditText refEdit = getEditTextField(activity, "F1");
            if (refEdit == null) refEdit = getEditTextField(activity, "J1");
            int textColor = refEdit != null ? refEdit.getCurrentTextColor() : Color.WHITE;
            int hintColor = refEdit != null ? refEdit.getCurrentHintTextColor() : Color.GRAY;
            float textSizePx = refEdit != null ? refEdit.getTextSize() : sp(activity, 15f);

            // "Post as GIF (no sound)" checkbox (shown only after a video is uploaded)
            CheckBox gifToggle = createCheckBox(activity);
            gifToggle.setTag(VIDEO_GIF_TAG);
            gifToggle.setText("Post as GIF (no sound)");
            gifToggle.setTextColor(textColor);
            gifToggle.setVisibility(View.GONE);
            gifToggle.setChecked(false);
            gifToggle.setOnCheckedChangeListener((btn, isChecked) -> setBooleanField(activity, "g2", isChecked));
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            int m8 = dp(activity, 8);
            int m4 = dp(activity, 4);
            cbLp.setMargins(m8, m4, m8, 0);
            gifToggle.setLayoutParams(cbLp);

            // Optional body text EditText for media posts
            EditText bodyEdit = new EditText(activity);
            bodyEdit.setTag(MEDIA_BODY_TAG);
            bodyEdit.setHint("Add body text (Optional)");
            bodyEdit.setTextColor(textColor);
            bodyEdit.setHintTextColor(hintColor);
            bodyEdit.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx);
            bodyEdit.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            bodyEdit.setGravity(Gravity.TOP | Gravity.START);
            bodyEdit.setMinLines(3);
            bodyEdit.setMaxLines(8);
            bodyEdit.setVerticalScrollBarEnabled(true);
            bodyEdit.setSingleLine(false);
            bodyEdit.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setColor(Color.TRANSPARENT);
            bg.setCornerRadius(dp(activity, 8));
            bg.setStroke(Math.max(1, dp(activity, 1)), applyAlpha(hintColor, 0x59));
            bodyEdit.setBackground(bg);

            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            editLp.setMargins(m8, m8, m8, m4);
            bodyEdit.setLayoutParams(editLp);

            if (previewView != null) {
                previewView.setMinimumHeight(dp(activity, 180));
            }

            container.addView(gifToggle, insertIdx);
            container.addView(bodyEdit, insertIdx + 1);
        } catch (Throwable t) {
            Log.w(TAG, "attachBodyUi failed: " + t.getClass().getSimpleName());
        }
    }

    /** Returns true when the media post body text box has non-blank text. */
    public static boolean hasMediaBody(Activity activity) {
        if (activity == null) return false;
        try {
            View v = findTagged(activity, MEDIA_BODY_TAG);
            if (!(v instanceof EditText)) return false;
            CharSequence text = ((EditText) v).getText();
            return text != null && !text.toString().trim().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // endregion

    // region Submit builder & API payload hooks

    /**
     * Hooked at the start of SubmitActivity.w4(AccountManager$b).
     * Copies optional media body text into the submission builder when the Media tab is active.
     */
    public static void applyMediaBody(Activity activity, Object builder) {
        if (activity == null || builder == null) return;
        try {
            if (getSelectedTab(activity) != 2) return;
            View v = findTagged(activity, MEDIA_BODY_TAG);
            if (!(v instanceof EditText)) return;
            CharSequence raw = ((EditText) v).getText();
            if (raw == null) return;
            String body = raw.toString();
            if (body.trim().isEmpty()) return;
            setBuilderText(builder, body);
        } catch (Throwable t) {
            Log.w(TAG, "applyMediaBody failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * Hooked at the start of AccountManager.u(AccountManager$b, Captcha, String).
     * Captures builder body text into a ThreadLocal before p1 is overwritten inside u().
     */
    public static void captureBuilder(Object builder) {
        PENDING_BODY.remove();
        if (builder == null) return;
        try {
            String body = readBuilderText(builder);
            if (body != null && !body.trim().isEmpty()) {
                PENDING_BODY.set(body);
            }
        } catch (Throwable t) {
            Log.w(TAG, "captureBuilder failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * Hooked right before f$b.y(Map) in AccountManager.u().
     * Attaches body text for image/video/videogif/link posts, or converts inline
     * `reddit-media:` markers into `richtext_json` for self posts.
     */
    public static void prepareSubmit(Map<String, String> params) {
        String body = PENDING_BODY.get();
        PENDING_BODY.remove();
        applySubmitMap(params, body);
    }

    static void applySubmitMap(Map<String, String> params, String body) {
        if (params == null) return;
        String kind = params.get("kind");
        if ("image".equals(kind) || "video".equals(kind)
                || "videogif".equals(kind) || "link".equals(kind)) {
            if (body != null && !body.trim().isEmpty()) {
                String existing = params.get("text");
                if (existing == null || existing.isEmpty()) {
                    params.put("text", body);
                }
            }
        } else if ("self".equals(kind)) {
            EditorUpload.attachSelfPost(params);
        }
    }

    // endregion

    // region Post media upload (streaming S3)

    /**
     * Hooked at the start of EditorActivity.A3(List, boolean).
     * Handles single image, GIF, or video uploads for posts using streaming multipart S3 uploads.
     */
    public static boolean uploadPostMedia(Activity activity, List<?> uris, boolean post) {
        if (!post || activity == null || uris == null || uris.size() != 1) return false;
        Object item = uris.get(0);
        if (!(item instanceof Uri)) return false;
        Uri uri = (Uri) item;

        String detectedMime = detectMime(activity, uri);
        if (detectedMime == null || (!detectedMime.startsWith("image/") && !detectedMime.startsWith("video/"))) {
            return false;
        }
        String[] normalized = normalizeUploadNameAndMime(detectedMime, queryDisplayName(activity, uri));
        String uploadName = normalized[0];
        String uploadMime = normalized[1];
        boolean isVideo = uploadMime.startsWith("video/");

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<HttpURLConnection> activeConn = new AtomicReference<>();

        ProgressDialog progress = new ProgressDialog(activity);
        progress.setMessage(isVideo ? "Preparing video\u2026" : "Preparing image\u2026");
        progress.setCancelable(true);
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(d -> {
            cancelled.set(true);
            HttpURLConnection c = activeConn.getAndSet(null);
            if (c != null) {
                new Thread(() -> {
                    try {
                        c.disconnect();
                    } catch (Throwable ignored) {
                    }
                }, "mm-upload-cancel").start();
            }
        });
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing()) {
                try {
                    progress.show();
                } catch (Throwable ignored) {
                }
            }
        });

        Thread worker = new Thread(() -> {
            File tempFile = null;
            File posterFile = null;
            try {
                File cacheDir = activity.getCacheDir();
                String ext = extensionForName(uploadName);
                tempFile = new File(cacheDir, "mm_upload_tmp_" + System.currentTimeMillis() + ext);
                copyUriToFile(activity, uri, tempFile, cancelled);
                if (cancelled.get()) return;
                if (tempFile.length() <= 0L) {
                    throw new IllegalStateException("The selected file is empty");
                }

                String token = EditorUpload.token(activity);
                updateMessage(activity, progress, cancelled, isVideo ? "Uploading video\u2026 0%" : "Uploading image\u2026 0%");

                JSONObject lease = requestLease(token, uploadName, uploadMime, activeConn);
                if (cancelled.get()) return;
                String mediaUrl = uploadFileToS3(
                        lease, tempFile, uploadName,
                        isVideo ? "Uploading video\u2026 " : "Uploading image\u2026 ",
                        activity, progress, cancelled, activeConn);
                if (cancelled.get()) return;

                if (isVideo) {
                    updateMessage(activity, progress, cancelled, "Creating video thumbnail\u2026");
                    posterFile = new File(cacheDir, "mm_upload_preview.jpg");
                    createVideoPosterJpeg(tempFile, posterFile);
                    if (cancelled.get()) return;

                    JSONObject posterLease = requestLease(token, "poster.jpg", "image/jpeg", activeConn);
                    if (cancelled.get()) return;
                    String posterUrl = uploadFileToS3(
                            posterLease, posterFile, "poster.jpg",
                            null, activity, progress, cancelled, activeConn);
                    if (cancelled.get()) return;

                    final String finalPreviewPath = posterFile.getAbsolutePath();
                    tempFile.delete();
                    tempFile = null;

                    activity.runOnUiThread(() -> {
                        dismiss(progress);
                        if (cancelled.get() || activity.isFinishing()) return;
                        setKindField(activity, "f"); // video
                        setBooleanField(activity, "g2", false);
                        setGifToggleState(activity, true, false);
                        invokeO3(activity, mediaUrl, posterUrl);
                        invokeP3(activity, finalPreviewPath, uri);
                    });
                } else {
                    File previewFile = new File(cacheDir, "mm_upload_preview" + ext);
                    moveOrCopy(tempFile, previewFile);
                    tempFile = null;
                    final String finalPreviewPath = previewFile.getAbsolutePath();

                    activity.runOnUiThread(() -> {
                        dismiss(progress);
                        if (cancelled.get() || activity.isFinishing()) return;
                        setKindField(activity, "e"); // image
                        setBooleanField(activity, "g2", false);
                        setGifToggleState(activity, false, false);
                        invokeO3(activity, mediaUrl, null);
                        invokeP3(activity, finalPreviewPath, uri);
                    });
                }
            } catch (Throwable failure) {
                if (cancelled.get()) return;
                Log.w(TAG, "post upload failed: " + failure);
                String msg = failure.getMessage();
                String show = (msg == null || msg.trim().isEmpty()) ? "Upload failed" : msg;
                activity.runOnUiThread(() -> {
                    dismiss(progress);
                    if (!activity.isFinishing()) {
                        Toast.makeText(activity, show, Toast.LENGTH_LONG).show();
                    }
                });
            } finally {
                if (tempFile != null && tempFile.exists()) {
                    try {
                        tempFile.delete();
                    } catch (Throwable ignored) {
                    }
                }
                activity.runOnUiThread(() -> dismiss(progress));
            }
        }, "mm-post-upload");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private static JSONObject requestLease(
            String token,
            String fileName,
            String mimeType,
            AtomicReference<HttpURLConnection> activeConn
    ) throws Exception {
        byte[] body = ("filepath=" + urlEncode(fileName) + "&mimetype=" + urlEncode(mimeType))
                .getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection)
                new URL("https://oauth.reddit.com/api/media/asset.json").openConnection();
        activeConn.set(conn);
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(LEASE_READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            String response = EditorUpload.readResponse(conn);
            if (code / 100 != 2) {
                throw new IllegalStateException(extractRedditError(response, "Reddit refused the upload (HTTP " + code + ")"));
            }
            return new JSONObject(response);
        } finally {
            activeConn.compareAndSet(conn, null);
            conn.disconnect();
        }
    }

    private static String extractRedditError(String json, String fallback) {
        if (json == null || json.isEmpty()) return fallback;
        try {
            JSONObject obj = new JSONObject(json);
            String msg = obj.optString("message", "");
            if (!msg.isEmpty()) return msg;
            JSONObject explanation = obj.optJSONObject("explanation");
            if (explanation != null) return explanation.toString();
            String exp = obj.optString("explanation", "");
            if (!exp.isEmpty()) return exp;
            JSONObject j = obj.optJSONObject("json");
            if (j != null) {
                JSONArray errors = j.optJSONArray("errors");
                if (errors != null && errors.length() > 0) {
                    JSONArray first = errors.optJSONArray(0);
                    if (first != null && first.length() >= 2) {
                        return first.optString(1, fallback);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static String uploadFileToS3(
            JSONObject lease,
            File file,
            String fileName,
            String progressPrefix,
            Activity activity,
            ProgressDialog progress,
            AtomicBoolean cancelled,
            AtomicReference<HttpURLConnection> activeConn
    ) throws Exception {
        JSONObject args = lease.getJSONObject("args");
        String action = args.getString("action");
        if (action.startsWith("//")) action = "https:" + action;
        JSONArray fields = args.getJSONArray("fields");

        String boundary = UUID.randomUUID().toString();
        ByteArrayOutputStream prefixBuf = new ByteArrayOutputStream();
        String key = "";
        for (int i = 0; i < fields.length(); i++) {
            JSONObject f = fields.getJSONObject(i);
            String name = f.getString("name");
            String value = f.getString("value");
            if ("key".equals(name)) key = value;
            prefixBuf.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                    + name + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        prefixBuf.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + fileName + "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        byte[] prefix = prefixBuf.toByteArray();
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);

        long fileLen = file.length();
        long totalLen = prefix.length + fileLen + suffix.length;

        HttpURLConnection conn = (HttpURLConnection) new URL(action).openConnection();
        activeConn.set(conn);
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(UPLOAD_READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setFixedLengthStreamingMode(totalLen);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            try (OutputStream out = conn.getOutputStream();
                 InputStream in = new FileInputStream(file)) {
                out.write(prefix);
                byte[] buf = new byte[STREAM_BUFFER_SIZE];
                long written = 0L;
                int lastPct = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled.get()) {
                        throw new IllegalStateException("Upload cancelled");
                    }
                    out.write(buf, 0, n);
                    written += n;
                    if (progressPrefix != null && fileLen > 0L) {
                        int pct = (int) Math.min(100L, (written * 100L) / fileLen);
                        if (pct >= lastPct + 2 || pct == 100) {
                            lastPct = pct;
                            updateMessage(activity, progress, cancelled, progressPrefix + pct + "%");
                        }
                    }
                }
                out.write(suffix);
                out.flush();
            }

            int code = conn.getResponseCode();
            String response = EditorUpload.readResponse(conn);
            if (code / 100 != 2) {
                throw new IllegalStateException("Upload failed (HTTP " + code + ")");
            }
            return parseS3LocationXml(response, action, key);
        } finally {
            activeConn.compareAndSet(conn, null);
            conn.disconnect();
        }
    }

    /**
     * Parses S3 `<Location>` XML response, unescaping XML entities.
     * Falls back to `action + "/" + key` when `<Location>` is absent.
     */
    static String parseS3LocationXml(String xml, String action, String key) {
        if (xml != null && !xml.isEmpty()) {
            Matcher m = XML_LOCATION.matcher(xml);
            if (m.find()) {
                String loc = unescapeXml(m.group(1).trim());
                if (!loc.isEmpty()) {
                    if (loc.startsWith("//")) return "https:" + loc;
                    return loc;
                }
            }
        }
        String base = action == null ? "" : action;
        if (base.startsWith("//")) base = "https:" + base;
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String k = key == null ? "" : key;
        while (k.startsWith("/")) k = k.substring(1);
        if (base.isEmpty()) return k;
        if (k.isEmpty()) return base;
        return base + "/" + k;
    }

    private static String unescapeXml(String s) {
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
    }

    private static void createVideoPosterJpeg(File videoFile, File posterOut) throws Exception {
        Bitmap frame = null;
        Bitmap scaled = null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(videoFile.getAbsolutePath());
            frame = retriever.getFrameAtTime(0L);
            if (frame == null) {
                frame = retriever.getFrameAtTime(-1L);
            }
        } catch (Throwable t) {
            Log.w(TAG, "poster frame extraction failed: " + t.getClass().getSimpleName());
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignored) {
            }
        }
        if (frame == null) {
            frame = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
            new Canvas(frame).drawColor(Color.rgb(24, 24, 24));
        }
        try {
            int w = frame.getWidth();
            int h = frame.getHeight();
            int maxDim = Math.max(w, h);
            Bitmap toSave = frame;
            if (maxDim > MAX_POSTER_DIM && w > 0 && h > 0) {
                float scale = (float) MAX_POSTER_DIM / (float) maxDim;
                int nw = Math.max(1, Math.round(w * scale));
                int nh = Math.max(1, Math.round(h * scale));
                scaled = Bitmap.createScaledBitmap(frame, nw, nh, true);
                toSave = scaled;
            }
            try (FileOutputStream fos = new FileOutputStream(posterOut)) {
                if (!toSave.compress(Bitmap.CompressFormat.JPEG, 85, fos)) {
                    throw new IllegalStateException("Could not create video thumbnail");
                }
            }
        } finally {
            if (scaled != null && scaled != frame) {
                scaled.recycle();
            }
            frame.recycle();
        }
    }

    private static void copyUriToFile(
            Activity activity,
            Uri uri,
            File dest,
            AtomicBoolean cancelled
    ) throws Exception {
        try (InputStream in = activity.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dest)) {
            if (in == null) throw new IllegalStateException("The selected file could not be read");
            byte[] buf = new byte[STREAM_BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled.get()) {
                    throw new IllegalStateException("Upload cancelled");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static void moveOrCopy(File src, File dst) throws Exception {
        if (dst.exists()) dst.delete();
        if (src.renameTo(dst)) return;
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[STREAM_BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            src.delete();
        }
    }

    // endregion

    // region MIME detection & normalization

    private static String detectMime(Activity activity, Uri uri) {
        String mime = null;
        try {
            mime = activity.getContentResolver().getType(uri);
        } catch (Throwable ignored) {
        }
        if (mime != null) {
            mime = mime.trim().toLowerCase(Locale.US);
            if ("image/jpg".equals(mime)) mime = "image/jpeg";
        }
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            String displayName = queryDisplayName(activity, uri);
            mime = mimeFromFileName(displayName);
        }
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            mime = mimeFromFileName(uri.getLastPathSegment());
        }
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    byte[] head = new byte[12];
                    int read = readUpTo(in, head);
                    if (read > 0) {
                        mime = sniffMime(head, read);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return mime;
    }

    private static int readUpTo(InputStream in, byte[] buf) throws Exception {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n <= 0) break;
            total += n;
        }
        return total;
    }

    static String mimeFromFileName(String name) {
        if (name == null || name.isEmpty()) return null;
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".3gp")) return "video/3gpp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return null;
    }

    /** Sniffs common image and video container magic bytes. */
    static String sniffMime(byte[] head, int length) {
        if (head == null || length < 3) return null;
        // GIF87a / GIF89a
        if (length >= 6
                && head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                && head[3] == '8' && (head[4] == '7' || head[4] == '9') && head[5] == 'a') {
            return "image/gif";
        }
        // PNG
        if (length >= 8
                && (head[0] & 0xff) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                && head[4] == 0x0d && head[5] == 0x0a && head[6] == 0x1a && head[7] == 0x0a) {
            return "image/png";
        }
        // JPEG
        if ((head[0] & 0xff) == 0xff && (head[1] & 0xff) == 0xd8 && (head[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        // RIFF....WEBP
        if (length >= 12
                && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return "image/webp";
        }
        // ISO BMFF ftyp box (MP4 / MOV)
        if (length >= 8
                && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
            if (length >= 12
                    && head[8] == 'q' && head[9] == 't' && head[10] == ' ' && head[11] == ' ') {
                return "video/quicktime";
            }
            return "video/mp4";
        }
        return null;
    }

    /**
     * Normalizes MIME type and chooses a safe filename for `/api/media/asset.json`.
     * Returns `[fileName, mimeType]`.
     */
    static String[] normalizeUploadNameAndMime(String rawMime, String displayName) {
        String mime = rawMime == null ? "" : rawMime.trim().toLowerCase(Locale.US);
        if ("image/jpg".equals(mime)) mime = "image/jpeg";
        if (mime.isEmpty() || "application/octet-stream".equals(mime)) {
            String fromName = mimeFromFileName(displayName);
            if (fromName != null) mime = fromName;
        }
        String name;
        if ("video/quicktime".equals(mime)) {
            name = "video.mov";
        } else if ("video/webm".equals(mime)) {
            name = "video.webm";
        } else if ("video/3gpp".equals(mime)) {
            name = "video.3gp";
        } else if (mime.startsWith("video/")) {
            mime = "video/mp4";
            name = "video.mp4";
        } else if ("image/gif".equals(mime)) {
            name = "image.gif";
        } else if ("image/png".equals(mime)) {
            name = "image.png";
        } else if ("image/webp".equals(mime)) {
            name = "image.webp";
        } else {
            mime = "image/jpeg";
            name = "image.jpg";
        }
        return new String[]{name, mime};
    }

    private static String extensionForName(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot) : "";
    }

    private static String queryDisplayName(Activity activity, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = activity.getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return cursor.getString(idx);
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return uri.getLastPathSegment();
    }

    // endregion

    // region Reflection & UI helpers

    private static CheckBox createCheckBox(Activity activity) {
        try {
            Class<?> cls = Class.forName("androidx.appcompat.widget.AppCompatCheckBox");
            Constructor<?> ctor = cls.getConstructor(Context.class);
            Object instance = ctor.newInstance(activity);
            if (instance instanceof CheckBox) {
                CheckBox cb = (CheckBox) instance;
                if (Build.VERSION.SDK_INT >= 21) {
                    EditText ref = getEditTextField(activity, "F1");
                    int color = ref != null ? ref.getCurrentTextColor() : Color.WHITE;
                    cb.setButtonTintList(ColorStateList.valueOf(color));
                }
                return cb;
            }
        } catch (Throwable ignored) {
        }
        return new CheckBox(activity);
    }

    private static void setGifToggleState(Activity activity, boolean visible, boolean checked) {
        View v = findTagged(activity, VIDEO_GIF_TAG);
        if (v instanceof CheckBox) {
            CheckBox cb = (CheckBox) v;
            cb.setChecked(checked);
            cb.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private static View findTagged(Activity activity, String tag) {
        ViewGroup container = findViewGroup(activity, "imageContainer", ID_IMAGE_CONTAINER);
        if (container != null) {
            View found = container.findViewWithTag(tag);
            if (found != null) return found;
        }
        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        return decor != null ? decor.findViewWithTag(tag) : null;
    }

    private static ViewGroup findViewGroup(Activity activity, String name, int fallbackId) {
        View v = findView(activity, name, fallbackId);
        return v instanceof ViewGroup ? (ViewGroup) v : null;
    }

    private static View findView(Activity activity, String name, int fallbackId) {
        int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
        if (id != 0) {
            View v = activity.findViewById(id);
            if (v != null) return v;
        }
        return fallbackId != 0 ? activity.findViewById(fallbackId) : null;
    }

    private static int getSelectedTab(Activity activity) throws Exception {
        Object tabLayout = readField(activity, "O1");
        if (tabLayout == null) return -1;
        Method m = tabLayout.getClass().getMethod("getSelectedTabPosition");
        Object res = m.invoke(tabLayout);
        return res instanceof Integer ? (Integer) res : -1;
    }

    private static EditText getEditTextField(Activity activity, String name) {
        try {
            Object val = readField(activity, name);
            return val instanceof EditText ? (EditText) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void setBooleanField(Object target, String name, boolean value) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.setBoolean(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                Log.w(TAG, "setBooleanField(" + name + ") failed: " + t.getClass().getSimpleName());
                return;
            }
        }
    }

    private static void setKindField(Activity activity, String enumFieldName) {
        try {
            Class<?> kindCls = Class.forName("net.dean.jraw.managers.AccountManager$c");
            Field enumField = kindCls.getField(enumFieldName);
            Object kind = enumField.get(null);
            for (Class<?> c = activity.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField("V0");
                    f.setAccessible(true);
                    f.set(activity, kind);
                    return;
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "setKindField failed: " + t.getClass().getSimpleName());
        }
    }

    private static void setBuilderText(Object builder, String body) throws Exception {
        try {
            Method setter = builder.getClass().getMethod("t", String.class);
            setter.invoke(builder, body);
            return;
        } catch (NoSuchMethodException ignored) {
        }
        Field f = builder.getClass().getDeclaredField("b");
        f.setAccessible(true);
        f.set(builder, body);
    }

    private static String readBuilderText(Object builder) throws Exception {
        try {
            Field f = builder.getClass().getDeclaredField("b");
            f.setAccessible(true);
            Object val = f.get(builder);
            return val instanceof String ? (String) val : null;
        } catch (NoSuchFieldException ignored) {
        }
        Method getter = builder.getClass().getMethod("n", builder.getClass());
        Object val = getter.invoke(null, builder);
        return val instanceof String ? (String) val : null;
    }

    private static void invokeO3(Activity activity, String mediaUrl, String posterUrl) {
        try {
            Method m = findMethod(activity.getClass(), "O3", String.class, String.class);
            if (m != null) {
                m.setAccessible(true);
                m.invoke(activity, mediaUrl, posterUrl);
            }
        } catch (Throwable t) {
            Log.w(TAG, "invokeO3 failed: " + t.getClass().getSimpleName());
        }
    }

    private static void invokeP3(Activity activity, String previewPath, Uri uri) {
        try {
            Method m = findMethod(activity.getClass(), "P3", String.class, Uri.class);
            if (m != null) {
                m.setAccessible(true);
                m.invoke(activity, previewPath, uri);
            }
        } catch (Throwable t) {
            Log.w(TAG, "invokeP3 failed: " + t.getClass().getSimpleName());
        }
    }

    private static Method findMethod(Class<?> start, String name, Class<?>... paramTypes) {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod(name, paramTypes);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static void updateMessage(
            Activity activity,
            ProgressDialog progress,
            AtomicBoolean cancelled,
            String message
    ) {
        if (cancelled.get() || message == null) return;
        activity.runOnUiThread(() -> {
            if (cancelled.get() || activity.isFinishing()) return;
            try {
                if (progress.isShowing()) {
                    progress.setMessage(message);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static void dismiss(ProgressDialog progress) {
        try {
            if (progress.isShowing()) progress.dismiss();
        } catch (Throwable ignored) {
        }
    }

    private static String urlEncode(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8");
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    private static float sp(Context ctx, float value) {
        return value * ctx.getResources().getDisplayMetrics().scaledDensity;
    }

    private static int applyAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    // endregion
}
