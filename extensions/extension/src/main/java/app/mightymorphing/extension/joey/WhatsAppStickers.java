package app.mightymorphing.extension.joey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Movie;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Direct on-device animated sticker exporter for WhatsApp and WhatsApp Business.
 *
 * <p>All decoding, RIFF Animated WebP muxing, resizing, compression, and file I/O execute
 * strictly on a single low-priority background daemon worker thread so 120 Hz scrolling and UI
 * animations are never blocked.
 */
@SuppressWarnings("unused")
public final class WhatsAppStickers {
    private static final String TAG = "MorpheWAStickers";
    private static final String PREFS = "mighty_morphing";
    static final String KEY_ENABLED = "whatsapp_stickers_enabled";
    static final String KEY_DIRECT_LONG_PRESS = "whatsapp_stickers_direct_long_press";

    static final String STORAGE_DIR_NAME = "whatsapp_stickers";
    static final String INDEX_FILE_NAME = "packs.json";
    static final String TRAY_FILE_NAME = "tray.png";
    static final String PAD_1_FILE_NAME = "pad_1.webp";
    static final String PAD_2_FILE_NAME = "pad_2.webp";

    static final String PKG_WHATSAPP = "com.whatsapp";
    static final String PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b";
    static final String ACTION_ENABLE_STICKER_PACK = "com.whatsapp.intent.action.ENABLE_STICKER_PACK";
    static final int REQUEST_CODE_ENABLE_PACK = 0x4d57;
    static final int MENU_ID_ADD_STICKER = 0x4d4f5741;

    static final int STICKER_DIM = 512;
    static final int TRAY_DIM = 96;
    static final int MAX_STICKER_BYTES = 480 * 1024;
    static final int MAX_TRAY_BYTES = 48 * 1024;
    static final int MAX_TOTAL_DURATION_MS = 9500;
    static final int MIN_FRAME_DURATION_MS = 20;
    static final int MIN_STICKERS_PER_PACK = 3;
    static final int MAX_STICKERS_PER_PACK = 30;
    private static final int MAX_DOWNLOAD_BYTES = 24 * 1024 * 1024;

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_.-]+");

    private static final int[][] ENCODE_PASSES = {
            {32, 72},
            {24, 58},
            {18, 45},
            {12, 34},
            {8, 24},
            {4, 15},
    };

    private static final Object PACK_LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor STICKER_WORKER = createWorker();

    private static volatile Boolean sEnabled;
    private static volatile Boolean sDirectLongPress;

    private WhatsAppStickers() {
    }

    private static ThreadPoolExecutor createWorker() {
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                runnable.run();
            }, "morphe-whatsapp-sticker");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        };
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static ThreadPoolExecutor workerForTest() {
        return STICKER_WORKER;
    }

    // region Settings

    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        if (context == null) return true;
        boolean value = prefs(context).getBoolean(KEY_ENABLED, true);
        sEnabled = value;
        return value;
    }

    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        if (context != null) {
            prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        }
    }

    public static boolean isDirectLongPress(Context context) {
        Boolean cached = sDirectLongPress;
        if (cached != null) return cached;
        if (context == null) return false;
        boolean value = prefs(context).getBoolean(KEY_DIRECT_LONG_PRESS, false);
        sDirectLongPress = value;
        return value;
    }

    public static void setDirectLongPress(Context context, boolean direct) {
        sDirectLongPress = direct;
        if (context != null) {
            prefs(context).edit().putBoolean(KEY_DIRECT_LONG_PRESS, direct).apply();
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        return (app != null ? app : context).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // endregion

    // region Pure Helpers (Unit-Testable on JVM)

    static final class PackInfo {
        final String id;
        final String name;
        int version;
        final List<String> stickers;

        PackInfo(String id, String name, int version, List<String> stickers) {
            this.id = id;
            this.name = name;
            this.version = Math.max(1, version);
            this.stickers = stickers;
        }
    }

    static final class RawFrame {
        final Bitmap bitmap;
        final int durationMs;

        RawFrame(Bitmap bitmap, int durationMs) {
            this.bitmap = bitmap;
            this.durationMs = Math.max(MIN_FRAME_DURATION_MS, durationMs);
        }
    }

    static final class EncodedFramePayload {
        final byte[] subchunks;
        final boolean hasAlpha;
        final int durationMs;

        EncodedFramePayload(byte[] subchunks, boolean hasAlpha, int durationMs) {
            this.subchunks = subchunks;
            this.hasAlpha = hasAlpha;
            this.durationMs = Math.max(MIN_FRAME_DURATION_MS, durationMs);
        }
    }

    static boolean isSafeAssetSegment(String segment) {
        if (segment == null || segment.isEmpty() || segment.length() > 128) return false;
        if (segment.contains("..") || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0) {
            return false;
        }
        return SAFE_SEGMENT.matcher(segment).matches();
    }

    static List<String> computeDisplayedStickerFiles(List<String> realStickers) {
        if (realStickers == null || realStickers.isEmpty()) return Collections.emptyList();
        int realCount = Math.min(realStickers.size(), MAX_STICKERS_PER_PACK);
        List<String> out = new ArrayList<>(Math.max(realCount, MIN_STICKERS_PER_PACK));
        for (int i = 0; i < realCount; i++) {
            out.add(realStickers.get(i));
        }
        int padIdx = 1;
        while (out.size() < MIN_STICKERS_PER_PACK) {
            out.add(padIdx == 1 ? PAD_1_FILE_NAME : PAD_2_FILE_NAME);
            padIdx++;
        }
        return out;
    }

    static int selectTargetPackIndex(List<Integer> packSizes) {
        if (packSizes == null || packSizes.isEmpty()) return 0;
        for (int i = packSizes.size() - 1; i >= 0; i--) {
            Integer sz = packSizes.get(i);
            if (sz == null || sz < MAX_STICKERS_PER_PACK) return i;
        }
        return packSizes.size();
    }

    static String packIdForIndex(int index) {
        return "joey_anim_" + (Math.max(0, index) + 1);
    }

    static String packNameForIndex(int index) {
        int safe = Math.max(0, index);
        return safe == 0 ? "Joey Stickers" : "Joey Stickers " + (safe + 1);
    }

    static boolean isStickerCandidateUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.contains("youtube.com") || lower.contains("youtu.be")) return false;
        int hash = lower.indexOf('#');
        if (hash >= 0) lower = lower.substring(0, hash);
        int q = lower.indexOf('?');
        String base = q >= 0 ? lower.substring(0, q) : lower;
        String query = q >= 0 ? lower.substring(q + 1) : "";

        if (base.endsWith(".jpg") || base.endsWith(".jpeg") || base.endsWith(".png")) {
            return false;
        }
        if (base.endsWith(".gif") || base.endsWith(".gifv")) return true;
        if (base.endsWith(".webp") && (lower.contains("giphy.com") || lower.contains("tenor.com")
                || base.contains("200.webp") || base.contains("giphy.webp"))) {
            return true;
        }
        if ((query.contains("format=mp4") || query.contains("fm=mp4"))
                && (lower.contains("redd.it") || lower.contains("redditmedia.com"))) {
            return true;
        }
        if (lower.contains("giphy.com") || lower.contains("tenor.com")) return true;
        if (base.endsWith(".mp4") && (lower.contains("giphy.com") || lower.contains("tenor.com"))) {
            return true;
        }
        return false;
    }

    // endregion

    // region RIFF Animated WebP Muxer & Subchunk Extractor (RFC 9649)

    static EncodedFramePayload extractWebpFramePayload(byte[] singleFrameWebp, int durationMs) {
        if (singleFrameWebp == null || singleFrameWebp.length < 12) return null;
        if (!matchesFourCC(singleFrameWebp, 0, "RIFF") || !matchesFourCC(singleFrameWebp, 8, "WEBP")) {
            return null;
        }
        ByteArrayOutputStream sub = new ByteArrayOutputStream(singleFrameWebp.length);
        boolean hasAlpha = false;
        boolean hasBitstream = false;
        int offset = 12;
        while (offset + 8 <= singleFrameWebp.length) {
            int chunkSize = readU32LE(singleFrameWebp, offset + 4);
            if (chunkSize < 0 || offset + 8L + chunkSize > singleFrameWebp.length) break;
            int pad = chunkSize & 1;
            int total = 8 + chunkSize + pad;
            if (matchesFourCC(singleFrameWebp, offset, "VP8X")
                    || matchesFourCC(singleFrameWebp, offset, "ICCP")
                    || matchesFourCC(singleFrameWebp, offset, "EXIF")
                    || matchesFourCC(singleFrameWebp, offset, "XMP ")) {
                // Forbidden inside ANMF subchunks.
            } else if (matchesFourCC(singleFrameWebp, offset, "ALPH")) {
                hasAlpha = true;
                writeChunkWithPad(sub, singleFrameWebp, offset, chunkSize);
            } else if (matchesFourCC(singleFrameWebp, offset, "VP8 ")) {
                hasBitstream = true;
                writeChunkWithPad(sub, singleFrameWebp, offset, chunkSize);
            } else if (matchesFourCC(singleFrameWebp, offset, "VP8L")) {
                hasBitstream = true;
                if (chunkSize >= 5 && (singleFrameWebp[offset + 8 + 4] & 0x10) != 0) {
                    hasAlpha = true;
                }
                writeChunkWithPad(sub, singleFrameWebp, offset, chunkSize);
            }
            offset += total;
            if (offset > singleFrameWebp.length) break;
        }
        if (!hasBitstream) return null;
        return new EncodedFramePayload(sub.toByteArray(), hasAlpha, durationMs);
    }

    static List<EncodedFramePayload> ensureMinimumAnimatedFrames(List<EncodedFramePayload> frames) {
        if (frames == null || frames.isEmpty()) return Collections.emptyList();
        if (frames.size() >= 2) return new ArrayList<>(frames);
        EncodedFramePayload only = frames.get(0);
        int half = Math.max(120, Math.min(500, only.durationMs / 2));
        List<EncodedFramePayload> out = new ArrayList<>(2);
        out.add(new EncodedFramePayload(only.subchunks, only.hasAlpha, half));
        out.add(new EncodedFramePayload(only.subchunks, only.hasAlpha, half));
        return out;
    }

    static byte[] muxAnimatedWebp(int width, int height, List<EncodedFramePayload> rawFrames) {
        List<EncodedFramePayload> frames = ensureMinimumAnimatedFrames(rawFrames);
        if (frames.isEmpty()) return null;

        int[] durations = new int[frames.size()];
        long sum = 0L;
        boolean anyAlpha = false;
        for (int i = 0; i < frames.size(); i++) {
            EncodedFramePayload f = frames.get(i);
            int d = Math.max(MIN_FRAME_DURATION_MS, f.durationMs);
            durations[i] = d;
            sum += d;
            if (f.hasAlpha) anyAlpha = true;
        }
        if (sum > MAX_TOTAL_DURATION_MS) {
            double scale = (double) MAX_TOTAL_DURATION_MS / (double) sum;
            long clampedSum = 0L;
            for (int i = 0; i < durations.length; i++) {
                durations[i] = Math.max(MIN_FRAME_DURATION_MS, (int) Math.floor(durations[i] * scale));
                clampedSum += durations[i];
            }
            if (clampedSum > MAX_TOTAL_DURATION_MS && durations.length > 0) {
                int diff = (int) (clampedSum - MAX_TOTAL_DURATION_MS);
                durations[durations.length - 1] = Math.max(MIN_FRAME_DURATION_MS, durations[durations.length - 1] - diff);
            }
        }

        int chunksBytes = 18 + 14; // VP8X (18) + ANIM (14)
        for (EncodedFramePayload f : frames) {
            int payloadSize = 16 + f.subchunks.length;
            chunksBytes += 8 + payloadSize + (payloadSize & 1);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(12 + chunksBytes);
        // RIFF header
        writeFourCC(out, "RIFF");
        writeU32LE(out, 4 + chunksBytes);
        writeFourCC(out, "WEBP");

        // VP8X (18 bytes)
        writeFourCC(out, "VP8X");
        writeU32LE(out, 10);
        out.write(0x02 | (anyAlpha ? 0x10 : 0x00));
        out.write(0);
        out.write(0);
        out.write(0);
        writeU24LE(out, Math.max(0, width - 1));
        writeU24LE(out, Math.max(0, height - 1));

        // ANIM (14 bytes): transparent BGRA background, loop forever (0)
        writeFourCC(out, "ANIM");
        writeU32LE(out, 6);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        writeU16LE(out, 0);

        // ANMF chunks
        for (int i = 0; i < frames.size(); i++) {
            EncodedFramePayload f = frames.get(i);
            int payloadSize = 16 + f.subchunks.length;
            writeFourCC(out, "ANMF");
            writeU32LE(out, payloadSize);
            writeU24LE(out, 0); // frameX / 2
            writeU24LE(out, 0); // frameY / 2
            writeU24LE(out, Math.max(0, width - 1));
            writeU24LE(out, Math.max(0, height - 1));
            writeU24LE(out, durations[i]);
            out.write(0x03); // dispose=1 (to background) + blend=1 (do not blend)
            out.write(f.subchunks, 0, f.subchunks.length);
            if ((payloadSize & 1) != 0) out.write(0);
        }

        return out.toByteArray();
    }

    private static byte[] buildStandaloneWebpFrame(byte[] subchunks, int frameW, int frameH) {
        if (subchunks == null || subchunks.length == 0) return null;
        boolean hasAlpha = false;
        int offset = 0;
        while (offset + 8 <= subchunks.length) {
            int size = readU32LE(subchunks, offset + 4);
            if (size < 0 || offset + 8L + size > subchunks.length) break;
            if (matchesFourCC(subchunks, offset, "ALPH")) {
                hasAlpha = true;
                break;
            }
            offset += 8 + size + (size & 1);
        }
        int vp8xBytes = hasAlpha ? 18 : 0;
        int totalChunks = vp8xBytes + subchunks.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(12 + totalChunks);
        writeFourCC(out, "RIFF");
        writeU32LE(out, 4 + totalChunks);
        writeFourCC(out, "WEBP");
        if (hasAlpha) {
            writeFourCC(out, "VP8X");
            writeU32LE(out, 10);
            out.write(0x10); // alpha flag
            out.write(0);
            out.write(0);
            out.write(0);
            writeU24LE(out, Math.max(0, frameW - 1));
            writeU24LE(out, Math.max(0, frameH - 1));
        }
        out.write(subchunks, 0, subchunks.length);
        return out.toByteArray();
    }

    private static void writeChunkWithPad(ByteArrayOutputStream out, byte[] src, int offset, int chunkSize) {
        out.write(src, offset, 8 + chunkSize);
        if ((chunkSize & 1) != 0) out.write(0);
    }

    private static boolean matchesFourCC(byte[] buf, int offset, String cc) {
        return buf != null && offset >= 0 && offset + 4 <= buf.length
                && buf[offset] == (byte) cc.charAt(0)
                && buf[offset + 1] == (byte) cc.charAt(1)
                && buf[offset + 2] == (byte) cc.charAt(2)
                && buf[offset + 3] == (byte) cc.charAt(3);
    }

    private static void writeFourCC(ByteArrayOutputStream out, String cc) {
        out.write(cc.charAt(0));
        out.write(cc.charAt(1));
        out.write(cc.charAt(2));
        out.write(cc.charAt(3));
    }

    private static int readU16LE(byte[] buf, int offset) {
        return (buf[offset] & 0xFF) | ((buf[offset + 1] & 0xFF) << 8);
    }

    private static int readU24LE(byte[] buf, int offset) {
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16);
    }

    private static int readU32LE(byte[] buf, int offset) {
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
    }

    private static void writeU16LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeU24LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
    }

    private static void writeU32LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    // endregion

    // region On-Device Decoders & Multi-Pass Encoder (Background Worker Only)

    @SuppressWarnings("deprecation")
    static byte[] encodeStickerWebp(List<RawFrame> sourceFrames) {
        if (sourceFrames == null || sourceFrames.isEmpty()) return null;
        Bitmap.CompressFormat format = Build.VERSION.SDK_INT >= 30
                ? Bitmap.CompressFormat.WEBP_LOSSY
                : Bitmap.CompressFormat.WEBP;
        byte[] lastResult = null;
        for (int[] pass : ENCODE_PASSES) {
            int maxFrames = pass[0];
            int quality = pass[1];
            List<RawFrame> sampled = subsampleFrames(sourceFrames, maxFrames);
            List<EncodedFramePayload> payloads = new ArrayList<>(sampled.size());
            for (RawFrame rf : sampled) {
                Bitmap fitted = fitToStickerCanvas(rf.bitmap);
                if (fitted == null) continue;
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(24 * 1024);
                    if (!fitted.compress(format, quality, baos)) continue;
                    EncodedFramePayload payload = extractWebpFramePayload(baos.toByteArray(), rf.durationMs);
                    if (payload != null) payloads.add(payload);
                } finally {
                    if (fitted != rf.bitmap && !fitted.isRecycled()) {
                        fitted.recycle();
                    }
                }
            }
            if (payloads.isEmpty()) continue;
            byte[] muxed = muxAnimatedWebp(STICKER_DIM, STICKER_DIM, payloads);
            if (muxed != null) {
                lastResult = muxed;
                if (muxed.length <= MAX_STICKER_BYTES) {
                    return muxed;
                }
            }
        }
        return lastResult != null && lastResult.length <= MAX_STICKER_BYTES ? lastResult : null;
    }

    private static List<RawFrame> subsampleFrames(List<RawFrame> src, int maxFrames) {
        if (src.size() <= maxFrames) return src;
        List<RawFrame> out = new ArrayList<>(maxFrames);
        double step = (double) src.size() / (double) maxFrames;
        for (int i = 0; i < maxFrames; i++) {
            int start = (int) Math.floor(i * step);
            int end = Math.min(src.size(), Math.max(start + 1, (int) Math.floor((i + 1) * step)));
            int dur = 0;
            for (int j = start; j < end; j++) {
                dur += src.get(j).durationMs;
            }
            out.add(new RawFrame(src.get(start).bitmap, Math.max(MIN_FRAME_DURATION_MS, dur)));
        }
        return out;
    }

    private static Bitmap fitToStickerCanvas(Bitmap src) {
        if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) return null;
        if (src.getWidth() == STICKER_DIM && src.getHeight() == STICKER_DIM && src.hasAlpha()) {
            return src;
        }
        Bitmap canvasBmp = Bitmap.createBitmap(STICKER_DIM, STICKER_DIM, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(canvasBmp);
        canvas.drawColor(Color.TRANSPARENT);
        float scale = Math.min(
                (float) STICKER_DIM / (float) src.getWidth(),
                (float) STICKER_DIM / (float) src.getHeight());
        float dw = src.getWidth() * scale;
        float dh = src.getHeight() * scale;
        float left = (STICKER_DIM - dw) * 0.5f;
        float top = (STICKER_DIM - dh) * 0.5f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(src, null, new RectF(left, top, left + dw, top + dh), paint);
        return canvasBmp;
    }

    private static List<RawFrame> decodeMediaToFrames(Context appCtx, byte[] bytes, File fileOrNull) {
        byte[] header = bytes;
        if ((header == null || header.length < 12) && fileOrNull != null && fileOrNull.isFile()) {
            header = readFileHead(fileOrNull, 16);
        }
        if (header != null && header.length >= 3
                && header[0] == 'G' && header[1] == 'I' && header[2] == 'F') {
            byte[] gifBytes = bytes != null ? bytes : readAllBytes(fileOrNull, MAX_DOWNLOAD_BYTES);
            return decodeGifFrames(gifBytes);
        }
        if (header != null && header.length >= 12
                && matchesFourCC(header, 0, "RIFF") && matchesFourCC(header, 8, "WEBP")) {
            byte[] webpBytes = bytes != null ? bytes : readAllBytes(fileOrNull, MAX_DOWNLOAD_BYTES);
            return decodeWebpFrames(webpBytes);
        }
        boolean isVideo = header != null && header.length >= 8
                && (matchesFourCC(header, 4, "ftyp")
                || ((header[0] & 0xFF) == 0x1A && (header[1] & 0xFF) == 0x45
                && (header[2] & 0xFF) == 0xDF && (header[3] & 0xFF) == 0xA3));
        if (isVideo) {
            File temp = null;
            try {
                File source = fileOrNull;
                if (source == null || !source.isFile()) {
                    if (bytes == null || bytes.length == 0) return Collections.emptyList();
                    temp = File.createTempFile("morphe_wa_src_", ".mp4", appCtx.getCacheDir());
                    try (FileOutputStream fos = new FileOutputStream(temp)) {
                        fos.write(bytes);
                    }
                    source = temp;
                }
                return decodeVideoFrames(source);
            } catch (Throwable t) {
                Log.w(TAG, "video decode failed", t);
                return Collections.emptyList();
            } finally {
                if (temp != null) temp.delete();
            }
        }
        // Fallback: static image decode.
        byte[] imgBytes = bytes != null ? bytes : readAllBytes(fileOrNull, MAX_DOWNLOAD_BYTES);
        if (imgBytes == null || imgBytes.length == 0) return Collections.emptyList();
        Bitmap bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length);
        if (bmp == null) return Collections.emptyList();
        Bitmap fitted = fitToStickerCanvas(bmp);
        if (fitted != bmp && !bmp.isRecycled()) bmp.recycle();
        return fitted != null ? Collections.singletonList(new RawFrame(fitted, 500)) : Collections.emptyList();
    }

    private static List<RawFrame> decodeWebpFrames(byte[] bytes) {
        if (bytes == null || bytes.length < 12) return Collections.emptyList();
        if (!matchesFourCC(bytes, 0, "RIFF") || !matchesFourCC(bytes, 8, "WEBP")) {
            return Collections.emptyList();
        }
        int canvasW = 0;
        int canvasH = 0;
        List<int[]> anmfRanges = new ArrayList<>();
        int offset = 12;
        while (offset + 8 <= bytes.length) {
            int chunkSize = readU32LE(bytes, offset + 4);
            if (chunkSize < 0 || offset + 8L + chunkSize > bytes.length) break;
            if (matchesFourCC(bytes, offset, "VP8X") && chunkSize >= 10) {
                canvasW = readU24LE(bytes, offset + 8 + 4) + 1;
                canvasH = readU24LE(bytes, offset + 8 + 7) + 1;
            } else if (matchesFourCC(bytes, offset, "ANMF") && chunkSize > 16) {
                anmfRanges.add(new int[]{offset + 8, chunkSize});
            }
            offset += 8 + chunkSize + (chunkSize & 1);
        }

        if (anmfRanges.isEmpty() || canvasW <= 0 || canvasH <= 0) {
            Bitmap single = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (single == null) return Collections.emptyList();
            Bitmap fitted = fitToStickerCanvas(single);
            if (fitted != single && !single.isRecycled()) single.recycle();
            return fitted != null ? Collections.singletonList(new RawFrame(fitted, 500)) : Collections.emptyList();
        }

        List<RawFrame> out = new ArrayList<>();
        Bitmap accum = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(accum);
        Paint clearPaint = new Paint();
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        int maxSampled = 36;
        int totalFrames = anmfRanges.size();
        int step = Math.max(1, (int) Math.ceil((double) totalFrames / (double) maxSampled));
        int pendingDur = 0;
        long totalDurMs = 0L;

        try {
            for (int i = 0; i < totalFrames; i++) {
                int[] range = anmfRanges.get(i);
                int pStart = range[0];
                int pSize = range[1];
                int frameX = readU24LE(bytes, pStart) * 2;
                int frameY = readU24LE(bytes, pStart + 3) * 2;
                int frameW = readU24LE(bytes, pStart + 6) + 1;
                int frameH = readU24LE(bytes, pStart + 9) + 1;
                int dur = Math.max(MIN_FRAME_DURATION_MS, readU24LE(bytes, pStart + 12));
                int flags = bytes[pStart + 15] & 0xFF;
                boolean disposeToBg = (flags & 0x01) != 0;
                boolean noBlend = (flags & 0x02) != 0;

                byte[] sub = Arrays.copyOfRange(bytes, pStart + 16, pStart + pSize);
                byte[] standalone = buildStandaloneWebpFrame(sub, frameW, frameH);
                Bitmap frameBmp = standalone != null
                        ? BitmapFactory.decodeByteArray(standalone, 0, standalone.length)
                        : null;
                if (frameBmp != null) {
                    if (noBlend) {
                        canvas.drawRect(frameX, frameY, frameX + frameW, frameY + frameH, clearPaint);
                    }
                    canvas.drawBitmap(frameBmp, frameX, frameY, null);
                    frameBmp.recycle();
                }

                pendingDur += dur;
                boolean take = (i % step == 0) || (i == totalFrames - 1);
                if (take && totalDurMs < MAX_TOTAL_DURATION_MS) {
                    Bitmap snap = fitToStickerCanvas(accum);
                    if (snap != null) {
                        out.add(new RawFrame(snap, pendingDur));
                        totalDurMs += pendingDur;
                    }
                    pendingDur = 0;
                }

                if (disposeToBg) {
                    canvas.drawRect(frameX, frameY, frameX + frameW, frameY + frameH, clearPaint);
                }
            }
        } finally {
            if (!accum.isRecycled()) accum.recycle();
        }
        return out;
    }

    @SuppressWarnings("deprecation")
    private static List<RawFrame> decodeGifFrames(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return Collections.emptyList();
        Movie movie = Movie.decodeByteArray(bytes, 0, bytes.length);
        if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
            Bitmap single = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (single == null) return Collections.emptyList();
            Bitmap fitted = fitToStickerCanvas(single);
            if (fitted != single && !single.isRecycled()) single.recycle();
            return fitted != null ? Collections.singletonList(new RawFrame(fitted, 500)) : Collections.emptyList();
        }
        int totalDur = movie.duration();
        if (totalDur <= 0) {
            Bitmap bmp = Bitmap.createBitmap(STICKER_DIM, STICKER_DIM, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            applyCenteredMatrix(c, movie.width(), movie.height());
            movie.setTime(0);
            movie.draw(c, 0f, 0f);
            return Collections.singletonList(new RawFrame(bmp, 500));
        }
        int clampedDur = Math.min(totalDur, MAX_TOTAL_DURATION_MS);
        int maxFrames = 32;
        int step = Math.max(70, (int) Math.ceil((double) clampedDur / (double) maxFrames));
        List<RawFrame> frames = new ArrayList<>();
        for (int t = 0; t < clampedDur && frames.size() < maxFrames; t += step) {
            Bitmap bmp = Bitmap.createBitmap(STICKER_DIM, STICKER_DIM, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.drawColor(Color.TRANSPARENT);
            c.save();
            applyCenteredMatrix(c, movie.width(), movie.height());
            movie.setTime(t);
            movie.draw(c, 0f, 0f);
            c.restore();
            frames.add(new RawFrame(bmp, step));
        }
        return frames;
    }

    private static void applyCenteredMatrix(Canvas canvas, int srcW, int srcH) {
        float scale = Math.min((float) STICKER_DIM / (float) srcW, (float) STICKER_DIM / (float) srcH);
        float dx = (STICKER_DIM - srcW * scale) * 0.5f;
        float dy = (STICKER_DIM - srcH * scale) * 0.5f;
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate(dx, dy);
        canvas.concat(m);
    }

    private static List<RawFrame> decodeVideoFrames(File videoFile) {
        if (videoFile == null || !videoFile.isFile()) return Collections.emptyList();
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        List<RawFrame> frames = new ArrayList<>();
        try {
            mmr.setDataSource(videoFile.getAbsolutePath());
            String durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long durMs = 1500L;
            if (durStr != null) {
                try {
                    long parsed = Long.parseLong(durStr.trim());
                    if (parsed > 0L) durMs = parsed;
                } catch (Throwable ignored) {
                }
            }
            long clampedDur = Math.min(durMs, MAX_TOTAL_DURATION_MS);
            int maxFrames = 24;
            int step = Math.max(84, (int) Math.ceil((double) clampedDur / (double) maxFrames));
            for (long t = 0L; t < clampedDur && frames.size() < maxFrames; t += step) {
                Bitmap raw;
                if (Build.VERSION.SDK_INT >= 27) {
                    raw = mmr.getScaledFrameAtTime(
                            t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, STICKER_DIM, STICKER_DIM);
                } else {
                    raw = mmr.getFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                }
                if (raw == null) continue;
                Bitmap fitted = fitToStickerCanvas(raw);
                if (fitted != raw && !raw.isRecycled()) raw.recycle();
                if (fitted != null) {
                    frames.add(new RawFrame(fitted, step));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "MediaMetadataRetriever failed", t);
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return frames;
    }

    private static void recycleFrames(List<RawFrame> frames) {
        if (frames == null) return;
        for (RawFrame rf : frames) {
            if (rf != null && rf.bitmap != null && !rf.bitmap.isRecycled()) {
                rf.bitmap.recycle();
            }
        }
    }

    // endregion

    // region Pack Storage & Generated Assets

    private static File rootDir(Context appCtx) {
        return new File(appCtx.getFilesDir(), STORAGE_DIR_NAME);
    }

    private static File indexFile(Context appCtx) {
        return new File(rootDir(appCtx), INDEX_FILE_NAME);
    }

    private static File packDir(Context appCtx, String packId) {
        return new File(rootDir(appCtx), packId);
    }

    static List<PackInfo> queryPacks(Context appCtx) {
        synchronized (PACK_LOCK) {
            return readPacksLocked(appCtx);
        }
    }

    static PackInfo queryPackById(Context appCtx, String packId) {
        if (!isSafeAssetSegment(packId)) return null;
        synchronized (PACK_LOCK) {
            for (PackInfo p : readPacksLocked(appCtx)) {
                if (packId.equals(p.id)) return p;
            }
            return null;
        }
    }

    static List<String> queryDisplayedStickerFiles(Context appCtx, String packId) {
        PackInfo pack = queryPackById(appCtx, packId);
        if (pack == null || pack.stickers.isEmpty()) return Collections.emptyList();
        return computeDisplayedStickerFiles(pack.stickers);
    }

    static File resolvePackAssetFile(Context appCtx, String packId, String fileName) {
        if (!isSafeAssetSegment(packId) || !isSafeAssetSegment(fileName)) return null;
        File dir = packDir(appCtx, packId);
        File file = new File(dir, fileName);
        if (file.isFile() && file.length() > 0L) return file;
        if (TRAY_FILE_NAME.equals(fileName)) {
            ensureTrayIcon(dir, null);
        } else if (PAD_1_FILE_NAME.equals(fileName) || PAD_2_FILE_NAME.equals(fileName)) {
            ensurePadSticker(dir, fileName);
        }
        return file.isFile() && file.length() > 0L ? file : null;
    }

    private static List<PackInfo> readPacksLocked(Context appCtx) {
        File idx = indexFile(appCtx);
        if (!idx.isFile()) return new ArrayList<>();
        try {
            byte[] raw = readAllBytes(idx, 512 * 1024);
            if (raw == null || raw.length == 0) return new ArrayList<>();
            JSONObject obj = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            JSONArray arr = obj.optJSONArray("packs");
            if (arr == null) return new ArrayList<>();
            List<PackInfo> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) continue;
                String id = p.optString("id", "");
                if (!isSafeAssetSegment(id)) continue;
                String name = p.optString("name", packNameForIndex(i));
                int version = Math.max(1, p.optInt("version", 1));
                JSONArray st = p.optJSONArray("stickers");
                List<String> list = new ArrayList<>();
                if (st != null) {
                    for (int j = 0; j < st.length(); j++) {
                        String fn = st.optString(j, "");
                        if (isSafeAssetSegment(fn)) list.add(fn);
                    }
                }
                out.add(new PackInfo(id, name, version, list));
            }
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "failed reading packs.json", t);
            return new ArrayList<>();
        }
    }

    private static void writePacksLocked(Context appCtx, List<PackInfo> packs) {
        File root = rootDir(appCtx);
        if (!root.isDirectory() && !root.mkdirs()) return;
        try {
            JSONArray arr = new JSONArray();
            for (PackInfo p : packs) {
                JSONObject obj = new JSONObject();
                obj.put("id", p.id);
                obj.put("name", p.name);
                obj.put("version", Math.max(1, p.version));
                JSONArray st = new JSONArray();
                for (String fn : p.stickers) st.put(fn);
                obj.put("stickers", st);
                arr.put(obj);
            }
            JSONObject rootObj = new JSONObject();
            rootObj.put("packs", arr);
            byte[] data = rootObj.toString().getBytes(StandardCharsets.UTF_8);
            File idx = indexFile(appCtx);
            File tmp = new File(root, INDEX_FILE_NAME + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
            }
            if (idx.exists()) idx.delete();
            tmp.renameTo(idx);
        } catch (Throwable t) {
            Log.w(TAG, "failed writing packs.json", t);
        }
    }

    private static PackInfo saveStickerToPack(Context appCtx, byte[] webpBytes, Bitmap traySource) {
        synchronized (PACK_LOCK) {
            List<PackInfo> packs = readPacksLocked(appCtx);
            List<Integer> sizes = new ArrayList<>(packs.size());
            for (PackInfo p : packs) sizes.add(p.stickers.size());
            int idx = selectTargetPackIndex(sizes);
            PackInfo target;
            if (idx < packs.size()) {
                target = packs.get(idx);
            } else {
                target = new PackInfo(packIdForIndex(idx), packNameForIndex(idx), 1, new ArrayList<>());
                packs.add(target);
            }
            File dir = packDir(appCtx, target.id);
            if (!dir.isDirectory() && !dir.mkdirs()) return null;

            String fileName = "sticker_" + System.currentTimeMillis() + ".webp";
            File stickerFile = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(stickerFile)) {
                fos.write(webpBytes);
            } catch (Throwable t) {
                Log.w(TAG, "failed saving sticker file", t);
                return null;
            }
            target.stickers.add(fileName);
            target.version = Math.max(1, target.version) + 1;

            if (target.stickers.size() == 1 || !new File(dir, TRAY_FILE_NAME).isFile()) {
                ensureTrayIcon(dir, traySource);
            }
            if (target.stickers.size() < MIN_STICKERS_PER_PACK) {
                ensurePadSticker(dir, PAD_1_FILE_NAME);
                ensurePadSticker(dir, PAD_2_FILE_NAME);
            }
            writePacksLocked(appCtx, packs);
            notifyProviderChanged(appCtx, target.id);
            return new PackInfo(target.id, target.name, target.version, new ArrayList<>(target.stickers));
        }
    }

    @SuppressWarnings("deprecation")
    private static void ensureTrayIcon(File dir, Bitmap sourceOrNull) {
        if (dir == null) return;
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File trayFile = new File(dir, TRAY_FILE_NAME);
        Bitmap tray = Bitmap.createBitmap(TRAY_DIM, TRAY_DIM, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(tray);
        c.drawColor(Color.TRANSPARENT);
        try {
            if (sourceOrNull != null && !sourceOrNull.isRecycled()) {
                float scale = Math.min(
                        (float) TRAY_DIM / sourceOrNull.getWidth(),
                        (float) TRAY_DIM / sourceOrNull.getHeight());
                float dw = sourceOrNull.getWidth() * scale;
                float dh = sourceOrNull.getHeight() * scale;
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                c.drawBitmap(sourceOrNull, null, new RectF(
                        (TRAY_DIM - dw) * 0.5f, (TRAY_DIM - dh) * 0.5f,
                        (TRAY_DIM + dw) * 0.5f, (TRAY_DIM + dh) * 0.5f), paint);
            } else {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(0xFFF0A202);
                c.drawRoundRect(new RectF(6f, 6f, TRAY_DIM - 6f, TRAY_DIM - 6f), 22f, 22f, p);
                p.setColor(0xFF102022);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextSize(54f);
                p.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = p.getFontMetrics();
                float cy = (TRAY_DIM - (fm.ascent + fm.descent)) * 0.5f;
                c.drawText("J", TRAY_DIM * 0.5f, cy, p);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(12 * 1024);
            tray.compress(Bitmap.CompressFormat.PNG, 100, baos);
            if (baos.size() > MAX_TRAY_BYTES) {
                baos.reset();
                Bitmap.CompressFormat webp = Build.VERSION.SDK_INT >= 30
                        ? Bitmap.CompressFormat.WEBP_LOSSY
                        : Bitmap.CompressFormat.WEBP;
                tray.compress(webp, 80, baos);
            }
            try (FileOutputStream fos = new FileOutputStream(trayFile)) {
                fos.write(baos.toByteArray());
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureTrayIcon failed", t);
        } finally {
            if (!tray.isRecycled()) tray.recycle();
        }
    }

    @SuppressWarnings("deprecation")
    private static void ensurePadSticker(File dir, String fileName) {
        if (dir == null) return;
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File padFile = new File(dir, fileName);
        if (padFile.isFile() && padFile.length() > 0L) return;
        Bitmap b1 = Bitmap.createBitmap(STICKER_DIM, STICKER_DIM, Bitmap.Config.ARGB_8888);
        Bitmap b2 = Bitmap.createBitmap(STICKER_DIM, STICKER_DIM, Bitmap.Config.ARGB_8888);
        try {
            drawPadBadge(b1, PAD_1_FILE_NAME.equals(fileName) ? "JOEY" : "MORE", 0xFFF0A202);
            drawPadBadge(b2, PAD_1_FILE_NAME.equals(fileName) ? "JOEY" : "MORE", 0xFF1E8E8E);
            Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= 30
                    ? Bitmap.CompressFormat.WEBP_LOSSY
                    : Bitmap.CompressFormat.WEBP;
            ByteArrayOutputStream s1 = new ByteArrayOutputStream(4096);
            ByteArrayOutputStream s2 = new ByteArrayOutputStream(4096);
            b1.compress(fmt, 70, s1);
            b2.compress(fmt, 70, s2);
            EncodedFramePayload p1 = extractWebpFramePayload(s1.toByteArray(), 600);
            EncodedFramePayload p2 = extractWebpFramePayload(s2.toByteArray(), 600);
            if (p1 == null || p2 == null) return;
            byte[] muxed = muxAnimatedWebp(STICKER_DIM, STICKER_DIM, Arrays.asList(p1, p2));
            if (muxed != null) {
                try (FileOutputStream fos = new FileOutputStream(padFile)) {
                    fos.write(muxed);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensurePadSticker failed", t);
        } finally {
            if (!b1.isRecycled()) b1.recycle();
            if (!b2.isRecycled()) b2.recycle();
        }
    }

    private static void drawPadBadge(Bitmap bmp, String label, int strokeColor) {
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.TRANSPARENT);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xDD102022);
        c.drawRoundRect(new RectF(116f, 196f, 396f, 316f), 44f, 44f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(8f);
        p.setColor(strokeColor);
        c.drawRoundRect(new RectF(116f, 196f, 396f, 316f), 44f, 44f, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(54f);
        p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = p.getFontMetrics();
        float cy = (STICKER_DIM - (fm.ascent + fm.descent)) * 0.5f;
        c.drawText(label, STICKER_DIM * 0.5f, cy, p);
    }

    private static void notifyProviderChanged(Context appCtx, String packId) {
        try {
            ContentResolver resolver = appCtx.getContentResolver();
            if (resolver == null) return;
            String auth = WhatsAppStickerProvider.authorityOf(appCtx);
            resolver.notifyChange(Uri.parse("content://" + auth + "/metadata"), null);
            if (packId != null) {
                resolver.notifyChange(Uri.parse("content://" + auth + "/metadata/" + packId), null);
                resolver.notifyChange(Uri.parse("content://" + auth + "/stickers/" + packId), null);
            }
        } catch (Throwable ignored) {
        }
    }

    // endregion

    // region WhatsApp Whitelist & Intent Flow

    private static List<String> installedWhatsAppPackages(Context context) {
        List<String> found = new ArrayList<>(2);
        PackageManager pm = context.getPackageManager();
        if (pm == null) return found;
        for (String pkg : new String[]{PKG_WHATSAPP, PKG_WHATSAPP_BUSINESS}) {
            try {
                pm.getPackageInfo(pkg, 0);
                found.add(pkg);
            } catch (Throwable ignored) {
            }
        }
        return found;
    }

    private static boolean isPackWhitelisted(Context appCtx, String waPkg, String packId) {
        Cursor cursor = null;
        try {
            String authority = WhatsAppStickerProvider.authorityOf(appCtx);
            Uri uri = new Uri.Builder()
                    .scheme("content")
                    .authority(waPkg + ".provider.sticker_whitelist_check")
                    .appendPath("is_whitelisted")
                    .appendQueryParameter("authority", authority)
                    .appendQueryParameter("identifier", packId)
                    .build();
            cursor = appCtx.getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex("result");
                if (idx >= 0) return cursor.getInt(idx) == 1;
            }
        } catch (Throwable t) {
            Log.d(TAG, "whitelist check failed for " + waPkg, t);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private static void dispatchPackToWhatsApp(Activity activity, PackInfo pack, String targetWaPkg) {
        if (activity == null || activity.isFinishing() || pack == null) return;
        Context appCtx = activity.getApplicationContext();
        String authority = WhatsAppStickerProvider.authorityOf(appCtx);
        if (targetWaPkg == null) {
            List<String> installed = installedWhatsAppPackages(appCtx);
            if (installed.isEmpty()) {
                Toast.makeText(activity,
                        "Saved to " + pack.name + " (" + pack.stickers.size() + "/" + MAX_STICKERS_PER_PACK
                                + ") \u2014 install WhatsApp to import",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (installed.size() > 1) {
                String[] labels = {"WhatsApp", "WhatsApp Business"};
                MorpheDialog.choices(activity, "Choose WhatsApp app", labels, 0,
                        choice -> dispatchPackToWhatsApp(activity, pack,
                                choice == 1 ? PKG_WHATSAPP_BUSINESS : PKG_WHATSAPP));
                return;
            }
            targetWaPkg = installed.get(0);
        }

        if (isPackWhitelisted(appCtx, targetWaPkg, pack.id)) {
            notifyProviderChanged(appCtx, pack.id);
            Toast.makeText(activity,
                    "Added to " + pack.name + " (" + pack.stickers.size() + "/" + MAX_STICKERS_PER_PACK
                            + ") \u2014 ready in WhatsApp!",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent intent = new Intent(ACTION_ENABLE_STICKER_PACK);
            intent.setPackage(targetWaPkg);
            intent.putExtra("sticker_pack_id", pack.id);
            intent.putExtra("sticker_pack_authority", authority);
            intent.putExtra("sticker_pack_name", pack.name);
            activity.startActivityForResult(intent, REQUEST_CODE_ENABLE_PACK);
        } catch (Throwable t) {
            Log.w(TAG, "failed launching ENABLE_STICKER_PACK", t);
            Toast.makeText(activity,
                    "Saved to " + pack.name + ", but could not open WhatsApp",
                    Toast.LENGTH_LONG).show();
        }
    }

    // endregion

    // region UI Entrypoints (Zero Blocking Work on Main Thread)

    /** Entrypoint for long-pressing an inline comment GIF in {@link CommentMedia}. */
    public static void onCommentGifLongPress(Activity activity, String mediaUrl, String fallbackUrl,
                                             byte[] ramCachedBytes) {
        if (activity == null || activity.isFinishing()) return;
        if (!isEnabled(activity)) return;
        if (isDirectLongPress(activity)) {
            exportMedia(activity, mediaUrl, fallbackUrl, null, ramCachedBytes);
            return;
        }
        try {
            LinearLayout page = MorpheDialog.page(activity, "Comment GIF", null);
            AlertDialog[] holder = new AlertDialog[1];

            TextView addBtn = MorpheDialog.action(activity, "Add as WhatsApp sticker", MorpheDialog.GOLD);
            addBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                exportMedia(activity, mediaUrl, fallbackUrl, null, ramCachedBytes);
            });
            page.addView(addBtn);

            float density = activity.getResources().getDisplayMetrics().density;
            TextView manageBtn = MorpheDialog.action(activity, "Manage WhatsApp stickers", MorpheDialog.SUB);
            LinearLayout.LayoutParams manageLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            manageLp.topMargin = Math.round(10 * density);
            manageBtn.setLayoutParams(manageLp);
            manageBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                showManagerDialog(activity);
            });
            page.addView(manageBtn);

            TextView closeBtn = MorpheDialog.action(activity, "Cancel", MorpheDialog.SUB);
            closeBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
            });
            page.addView(MorpheDialog.actions(activity, closeBtn));

            holder[0] = MorpheDialog.show(activity, page);
        } catch (Throwable t) {
            Log.w(TAG, "onCommentGifLongPress dialog failed", t);
        }
    }

    /** Hooked inside {@code PhotoViewer.onCreateOptionsMenu(Menu)}. */
    public static void onCreateViewerMenu(Activity activity, Menu menu) {
        if (activity == null || menu == null) return;
        if (!isEnabled(activity)) return;
        if (!isViewerStickerEligible(activity)) return;
        if (menu.findItem(MENU_ID_ADD_STICKER) != null) return;
        MenuItem item = menu.add(Menu.NONE, MENU_ID_ADD_STICKER, Menu.NONE, "Add as WhatsApp sticker");
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
    }

    /** Hooked inside {@code PhotoViewer.onOptionsItemSelected(MenuItem)}. */
    public static boolean onViewerMenuSelected(Activity activity, MenuItem item) {
        if (activity == null || item == null) return false;
        if (item.getItemId() != MENU_ID_ADD_STICKER) return false;
        ImageMetadata.ViewerMediaInfo info = ImageMetadata.inspectViewerMedia(activity);
        String url = info != null && info.url != null && !info.url.isEmpty()
                ? info.url : readPhotoViewerUrl(activity);
        File local = info != null ? info.localFile : null;
        exportMedia(activity, url, null, local, null);
        return true;
    }

    /** Entrypoint for {@link ImageMetadata} GIF / silent video details dialog. */
    public static void exportMedia(Activity activity, String url, File localFile, byte[] ramCachedBytes) {
        exportMedia(activity, url, null, localFile, ramCachedBytes);
    }

    static void exportMedia(Activity activity, String primaryUrl, String fallbackUrl,
                            File localFile, byte[] ramCachedBytes) {
        if (activity == null || activity.isFinishing()) return;
        Context appCtx = activity.getApplicationContext();
        WeakReference<Activity> actRef = new WeakReference<>(activity);
        Toast.makeText(activity, "Converting to WhatsApp sticker\u2026", Toast.LENGTH_SHORT).show();

        STICKER_WORKER.execute(() -> {
            List<RawFrame> frames = null;
            try {
                byte[] bytes = ramCachedBytes;
                File fileToUse = localFile != null && localFile.isFile() ? localFile : null;

                if (bytes == null && fileToUse == null) {
                    bytes = CommentMedia.loadOrFetchBytesBlocking(appCtx, primaryUrl, fallbackUrl);
                }
                if (bytes == null && fileToUse == null) {
                    if (primaryUrl != null && !primaryUrl.isEmpty()) {
                        bytes = downloadDirectBlocking(primaryUrl);
                    }
                    if (bytes == null && fallbackUrl != null && !fallbackUrl.isEmpty()) {
                        bytes = downloadDirectBlocking(fallbackUrl);
                    }
                }
                if (bytes == null && fileToUse == null) {
                    postToast(actRef, "Could not load GIF/video data");
                    return;
                }

                frames = decodeMediaToFrames(appCtx, bytes, fileToUse);
                if (frames == null || frames.isEmpty()) {
                    postToast(actRef, "Unsupported or empty GIF/video");
                    return;
                }

                byte[] webp = encodeStickerWebp(frames);
                if (webp == null || webp.length == 0 || webp.length > MAX_STICKER_BYTES) {
                    postToast(actRef, "GIF too large to fit under WhatsApp's 500 KB limit");
                    return;
                }

                Bitmap traySrc = frames.get(0).bitmap;
                PackInfo saved = saveStickerToPack(appCtx, webp, traySrc);
                if (saved == null) {
                    postToast(actRef, "Failed to save sticker pack");
                    return;
                }

                MAIN.post(() -> {
                    Activity live = actRef.get();
                    if (live == null || live.isFinishing()) return;
                    dispatchPackToWhatsApp(live, saved, null);
                });
            } catch (Throwable t) {
                Log.w(TAG, "sticker export failed", t);
                postToast(actRef, "Failed to create WhatsApp sticker");
            } finally {
                recycleFrames(frames);
            }
        });
    }

    private static void postToast(WeakReference<Activity> actRef, String message) {
        MAIN.post(() -> {
            Activity live = actRef.get();
            if (live != null && !live.isFinishing()) {
                Toast.makeText(live, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static boolean isViewerStickerEligible(Activity activity) {
        ImageMetadata.ViewerMediaInfo info = ImageMetadata.inspectViewerMedia(activity);
        if (info != null) {
            if (info.kind == 1) return true; // KIND_GIF
            if (info.kind == 2 && !info.hasAudio) {
                return info.url == null || info.url.isEmpty()
                        || ImageMetadata.isGifLikeUrl(info.url)
                        || isStickerCandidateUrl(info.url);
            }
            if (info.url != null && isStickerCandidateUrl(info.url)) return true;
        }
        String url = readPhotoViewerUrl(activity);
        return isStickerCandidateUrl(url);
    }

    private static String readPhotoViewerUrl(Activity activity) {
        if (activity == null) return null;
        try {
            Class<?> cls = activity.getClass();
            for (String fieldName : new String[]{"S0", "Q0", "P0", "i1"}) {
                try {
                    Field f = cls.getDeclaredField(fieldName);
                    f.setAccessible(true);
                    Object v = f.get(activity);
                    if (v instanceof String && !((String) v).isEmpty()) {
                        return (String) v;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (activity.getIntent() != null) {
                String extra = activity.getIntent().getStringExtra("url");
                if (extra != null && !extra.isEmpty()) return extra;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] downloadDirectBlocking(String url) {
        if (url == null || url.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() / 100 != 2) return null;
            int len = conn.getContentLength();
            if (len > MAX_DOWNLOAD_BYTES) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(len > 0 ? len : 65536);
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[16 * 1024];
                int n;
                int total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) return null;
                    out.write(buf, 0, n);
                }
            }
            return out.size() > 0 ? out.toByteArray() : null;
        } catch (Throwable t) {
            Log.d(TAG, "direct download failed", t);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readFileHead(File file, int maxBytes) {
        byte[] buf = new byte[maxBytes];
        int total = 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            while (total < maxBytes) {
                int r = fis.read(buf, total, maxBytes - total);
                if (r <= 0) break;
                total += r;
            }
        } catch (Throwable ignored) {
        }
        return total > 0 ? Arrays.copyOf(buf, total) : null;
    }

    private static byte[] readAllBytes(File file, int maxBytes) {
        if (file == null || !file.isFile()) return null;
        long len = file.length();
        if (len <= 0L || len > maxBytes) return null;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] out = new byte[(int) len];
            int off = 0;
            while (off < out.length) {
                int r = fis.read(out, off, out.length - off);
                if (r <= 0) break;
                off += r;
            }
            return off == out.length ? out : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // endregion

    // region Settings Pack Manager

    public static String summaryText(Context context) {
        if (context == null) return "0 stickers";
        List<PackInfo> packs = queryPacks(context.getApplicationContext());
        int total = 0;
        int nonEmpty = 0;
        for (PackInfo p : packs) {
            if (!p.stickers.isEmpty()) {
                total += p.stickers.size();
                nonEmpty++;
            }
        }
        if (total == 0) return "0 stickers exported yet";
        return total + (total == 1 ? " sticker" : " stickers")
                + " in " + nonEmpty + (nonEmpty == 1 ? " pack" : " packs");
    }

    public static void showManagerDialog(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        Context appCtx = activity.getApplicationContext();
        float density = activity.getResources().getDisplayMetrics().density;
        List<PackInfo> packs = queryPacks(appCtx);

        LinearLayout page = MorpheDialog.page(activity, "WhatsApp stickers",
                "Long-press any inline comment GIF or tap \u22EE inside the media viewer to add stickers.");
        AlertDialog[] holder = new AlertDialog[1];

        int totalStickers = 0;
        long totalBytes = 0L;
        for (PackInfo p : packs) {
            totalStickers += p.stickers.size();
            File dir = packDir(appCtx, p.id);
            if (dir.isDirectory()) {
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) totalBytes += f.length();
                }
            }
        }

        TextView stats = new TextView(activity);
        stats.setTextColor(MorpheDialog.text(activity));
        stats.setTextSize(14);
        stats.setPadding(0, Math.round(4 * density), 0, Math.round(12 * density));
        String mb = String.format(Locale.US, "%.2f MB", totalBytes / (1024.0 * 1024.0));
        stats.setText(totalStickers + (totalStickers == 1 ? " sticker" : " stickers")
                + " \u00B7 " + packs.size() + (packs.size() == 1 ? " pack" : " packs")
                + " \u00B7 " + mb);
        page.addView(stats);

        PackInfo latestNonEmpty = null;
        for (int i = packs.size() - 1; i >= 0; i--) {
            if (!packs.get(i).stickers.isEmpty()) {
                latestNonEmpty = packs.get(i);
                break;
            }
        }

        if (latestNonEmpty != null) {
            PackInfo targetPack = latestNonEmpty;
            TextView sendBtn = MorpheDialog.action(activity,
                    "Add \"" + targetPack.name + "\" to WhatsApp", MorpheDialog.GOLD);
            sendBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                dispatchPackToWhatsApp(activity, targetPack, null);
            });
            page.addView(sendBtn);

            TextView undoBtn = MorpheDialog.action(activity, "Remove last sticker", MorpheDialog.SUB);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Math.round(8 * density);
            undoBtn.setLayoutParams(lp);
            undoBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                removeLastStickerAsync(activity);
            });
            page.addView(undoBtn);

            TextView clearBtn = MorpheDialog.action(activity, "Clear all stickers", MorpheDialog.SUB);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = Math.round(8 * density);
            clearBtn.setLayoutParams(clp);
            clearBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                clearAllStickersAsync(activity);
            });
            page.addView(clearBtn);
        }

        TextView close = MorpheDialog.action(activity, "Close", MorpheDialog.SUB);
        close.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout bar = MorpheDialog.actions(activity, close);
        bar.setPadding(0, Math.round(14 * density), 0, 0);
        page.addView(bar);
        holder[0] = MorpheDialog.show(activity, page);
    }

    private static void removeLastStickerAsync(Activity activity) {
        Context appCtx = activity.getApplicationContext();
        WeakReference<Activity> actRef = new WeakReference<>(activity);
        STICKER_WORKER.execute(() -> {
            synchronized (PACK_LOCK) {
                List<PackInfo> packs = readPacksLocked(appCtx);
                for (int i = packs.size() - 1; i >= 0; i--) {
                    PackInfo p = packs.get(i);
                    if (!p.stickers.isEmpty()) {
                        String removed = p.stickers.remove(p.stickers.size() - 1);
                        p.version = Math.max(1, p.version) + 1;
                        new File(packDir(appCtx, p.id), removed).delete();
                        writePacksLocked(appCtx, packs);
                        notifyProviderChanged(appCtx, p.id);
                        postToast(actRef, "Removed last sticker from " + p.name);
                        return;
                    }
                }
            }
        });
    }

    private static void clearAllStickersAsync(Activity activity) {
        Context appCtx = activity.getApplicationContext();
        WeakReference<Activity> actRef = new WeakReference<>(activity);
        STICKER_WORKER.execute(() -> {
            synchronized (PACK_LOCK) {
                List<PackInfo> packs = readPacksLocked(appCtx);
                for (PackInfo p : packs) {
                    p.stickers.clear();
                    p.version = Math.max(1, p.version) + 1;
                    deleteDirRecursive(packDir(appCtx, p.id));
                    notifyProviderChanged(appCtx, p.id);
                }
                writePacksLocked(appCtx, packs);
                notifyProviderChanged(appCtx, null);
            }
            postToast(actRef, "Cleared all exported WhatsApp stickers");
        });
    }

    private static void deleteDirRecursive(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) deleteDirRecursive(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    // endregion
}
