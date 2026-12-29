package app.mightymorphing.extension.joey;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parallel HTTP/1.1 Range video downloader writing directly to file offsets via
 * {@link RandomAccessFile}/{@link FileChannel#write(ByteBuffer, long)} with zero extra RAM
 * buffering, redirect final-URL targeting, HTTP 429 single-stream fallback, truncation checks,
 * cancellation cleanup, and live progress callbacks.
 */
@SuppressWarnings("unused")
public final class FastVideoDownloader {
    private static final String TAG = "MightyFastVid";
    private static final String PREFS = "mighty_morphing";
    private static final String KEY_FAST_VIDEO_DOWNLOADS = "fast_video_downloads";

    static final long CHUNK_THRESHOLD_BYTES = 1024L * 1024L;
    static final long MIN_CHUNK_BYTES = 256L * 1024L;
    static final int MAX_YOUTUBE_THREADS = 4;
    static final int MAX_THREADS = 16;

    private static final int IO_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_CHUNK_RETRIES = 2;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 25_000;
    private static final long RETRY_BACKOFF_MS = 200L;
    private static final long MAX_RETRY_AFTER_MS = 2_000L;
    private static final String PART_SUFFIX = ".fvpart";
    private static final String DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36";

    private static final Pattern CONTENT_RANGE_TOTAL = Pattern.compile(
            "bytes\\s+(?:\\d+-\\d+|\\*)/(\\d+)", Pattern.CASE_INSENSITIVE);

    private static volatile Boolean sEnabled;
    private static volatile ThreadPoolExecutor sPool;

    private static final ConcurrentHashMap<Integer, ActiveJob> sActiveJobs = new ConcurrentHashMap<>();

    // Cached reflection handles for Joey's DownloadService / FileDownloader / NotificationCompat.
    private static volatile boolean sReflectReady;
    private static volatile boolean sReflectFailed;
    private static volatile Method sDsStartFg;     // DownloadService.H(int)
    private static volatile Method sDsFileVideo;   // DownloadService.F(String, String)
    private static volatile Method sDsDone;        // DownloadService.b(DownloadService, int)
    private static volatile Method sDsCanNotify;   // DownloadService.g(DownloadService, int)
    private static volatile Method sDsNotify;      // DownloadService.d(DownloadService, int, Notification)
    private static volatile Method sDsUserAgent;   // DownloadService.x(String)
    private static volatile Method sTaskGetUrl;    // y3.a.getUrl()
    private static volatile Method sTaskGetPath;   // y3.a.G()
    private static volatile Method sMuxSingle;     // ab.g.c(String, String, String)
    private static volatile Method sNotifProgress; // androidx.core.app.n$d.s(int, int, boolean)
    private static volatile Method sNotifBuild;    // androidx.core.app.n$d.b()
    private static volatile Method sCancelEventId; // ea.j.a()

    public interface ProgressListener {
        void onProgress(long downloaded, long total);
    }

    public interface CancelToken {
        boolean isCancelled();
    }

    public static final class StreamExpiredException extends IOException {
        public StreamExpiredException(String message) {
            super(message);
        }
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("Download cancelled");
        }
    }

    public static final class Result {
        public final boolean usedParallel;
        public final int chunks;
        public final long bytes;
        public final long totalBytes;
        public final boolean fellBackSingle;
        public final boolean rangeUnsupported;
        public final String finalUrl;

        Result(boolean usedParallel, int chunks, long bytes, long totalBytes,
               boolean fellBackSingle, boolean rangeUnsupported, String finalUrl) {
            this.usedParallel = usedParallel;
            this.chunks = chunks;
            this.bytes = bytes;
            this.totalBytes = totalBytes;
            this.fellBackSingle = fellBackSingle;
            this.rangeUnsupported = rangeUnsupported;
            this.finalUrl = finalUrl;
        }
    }

    private static final class ProbeInfo {
        final String finalUrl;
        final long totalBytes;
        final boolean rangeSupported;
        final HttpURLConnection openGetConn;
        final byte[] prefetchedFirstByte;

        ProbeInfo(String finalUrl, long totalBytes, boolean rangeSupported,
                  HttpURLConnection openGetConn, byte[] prefetchedFirstByte) {
            this.finalUrl = finalUrl;
            this.totalBytes = totalBytes;
            this.rangeSupported = rangeSupported;
            this.openGetConn = openGetConn;
            this.prefetchedFirstByte = prefetchedFirstByte;
        }
    }

    private static final class ActiveJob {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();

        void cancel() {
            cancelled.set(true);
            for (HttpURLConnection conn : connections) {
                disconnectQuietly(conn);
            }
            connections.clear();
        }

        void track(HttpURLConnection conn) {
            if (conn == null) return;
            if (cancelled.get()) {
                disconnectQuietly(conn);
                return;
            }
            connections.add(conn);
        }

        void untrack(HttpURLConnection conn) {
            if (conn != null) {
                connections.remove(conn);
            }
        }
    }

    private static final class RateLimitException extends IOException {
        final long retryAfterMs;

        RateLimitException(long retryAfterMs) {
            super("HTTP 429 Too Many Requests");
            this.retryAfterMs = retryAfterMs;
        }
    }

    private static final class RangeIgnoredException extends IOException {
        RangeIgnoredException(String message) {
            super(message);
        }
    }

    private FastVideoDownloader() {
    }

    // -------------------------------------------------------------------------
    // Settings ("mighty_morphing")
    // -------------------------------------------------------------------------

    /** Whether parallel chunked video downloads are enabled. Default is true. */
    public static boolean isEnabled(Context context) {
        Boolean cached = sEnabled;
        if (cached != null) return cached;
        Context app = appContext(context);
        if (app == null) return true;
        try {
            boolean enabled = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_FAST_VIDEO_DOWNLOADS, true);
            sEnabled = enabled;
            return enabled;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Updates fast_video_downloads preference and volatile cache immediately. */
    public static void setEnabled(Context context, boolean enabled) {
        sEnabled = enabled;
        Context app = appContext(context);
        if (app == null) return;
        try {
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(KEY_FAST_VIDEO_DOWNLOADS, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Clears cached volatile setting flag (e.g. after backup restore). */
    public static void clearCache() {
        sEnabled = null;
    }

    /** Reuses MorpheSettings.imageDownloadThreads (1 = Off, 2, 4, 8, 16). Default 4. */
    public static int threads(Context context) {
        try {
            return MorpheSettings.imageDownloadThreads(context);
        } catch (Throwable ignored) {
            return 4;
        }
    }

    private static Context appContext(Context context) {
        if (context == null) return null;
        try {
            Context app = context.getApplicationContext();
            return app != null ? app : context;
        } catch (Throwable ignored) {
            return context;
        }
    }

    // -------------------------------------------------------------------------
    // URL eligibility
    // -------------------------------------------------------------------------

    /**
     * Returns true for direct HTTP(S) video URLs (MP4/WebM/MKV/MOV/M4V/v.redd.it direct tracks).
     * Rejects manifests (DASH .mpd, HLS .m3u8/.m3u) and image files.
     */
    static boolean isEligibleDirectVideoUrl(String url) {
        if (url == null || url.length() < 8) return false;
        if (!url.regionMatches(true, 0, "http://", 0, 7)
                && !url.regionMatches(true, 0, "https://", 0, 8)) {
            return false;
        }
        String host;
        String path;
        try {
            URL parsed = new URL(url);
            host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.US);
            path = parsed.getPath() == null ? "" : parsed.getPath().toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return false;
        }
        if (host.isEmpty()) return false;

        // Reject adaptive manifests and playlists so Joey's normal downloader stays safe.
        if (path.endsWith(".mpd") || path.endsWith(".m3u8") || path.endsWith(".m3u")
                || path.contains("dashplaylist") || path.contains("hlsplaylist")) {
            return false;
        }
        // Reject image extensions explicitly.
        if (path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png")
                || path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".bmp")
                || path.endsWith(".avif") || path.endsWith(".heic") || path.endsWith(".svg")) {
            return false;
        }
        if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
                || path.endsWith(".mov") || path.endsWith(".m4v") || path.endsWith(".3gp")) {
            return true;
        }
        return host.equals("v.redd.it")
                || host.endsWith(".v.redd.it")
                || host.equals("video.twimg.com")
                || host.endsWith(".redgifs.com")
                || host.endsWith(".gfycat.com");
    }

    // -------------------------------------------------------------------------
    // Core download API
    // -------------------------------------------------------------------------

    public static Result download(
            String url,
            String userAgent,
            long knownTotal,
            int requestedThreads,
            boolean allowSingleFallback,
            File dest,
            ProgressListener progress,
            CancelToken cancel
    ) throws IOException {
        ActiveJob job = new ActiveJob();
        return downloadWithJob(url, userAgent, knownTotal, requestedThreads,
                allowSingleFallback, dest, progress, cancel, job);
    }

    private static Result downloadWithJob(
            String url,
            String userAgent,
            long knownTotal,
            int requestedThreads,
            boolean allowSingleFallback,
            File dest,
            ProgressListener progress,
            CancelToken cancel,
            ActiveJob job
    ) throws IOException {
        if (url == null || url.isEmpty()) {
            throw new IOException("Empty download URL");
        }
        if (dest == null) {
            throw new IOException("Null destination file");
        }
        checkCancelled(cancel, job);

        String ua = (userAgent == null || userAgent.isEmpty()) ? DEFAULT_UA : userAgent;
        int cappedThreads = clampThreads(requestedThreads);

        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File partFile = new File(parent, dest.getName() + PART_SUFFIX);
        deleteQuietly(partFile);

        boolean moved = false;
        try {
            if (cappedThreads <= 1) {
                if (!allowSingleFallback) {
                    return new Result(false, 1, 0L, knownTotal, false, true, url);
                }
                long written = downloadSingleStream(url, ua, knownTotal, partFile,
                        null, null, progress, cancel, job);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(false, 1, written, knownTotal > 0L ? knownTotal : written,
                        false, false, url);
            }

            ProbeInfo probe = probeServer(url, ua, knownTotal, cancel, job);
            String finalUrl = probe.finalUrl != null && !probe.finalUrl.isEmpty() ? probe.finalUrl : url;
            long total = probe.totalBytes > 0L ? probe.totalBytes : knownTotal;

            int chunks = computeChunkCount(total, cappedThreads, probe.rangeSupported);
            if (chunks <= 1) {
                if (!allowSingleFallback) {
                    disconnectQuietly(probe.openGetConn);
                    return new Result(false, 1, 0L, total, false, !probe.rangeSupported, finalUrl);
                }
                long written = downloadSingleStream(finalUrl, ua, total, partFile,
                        probe.openGetConn, probe.prefetchedFirstByte, progress, cancel, job);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(false, 1, written, total > 0L ? total : written,
                        false, !probe.rangeSupported, finalUrl);
            }

            // Close any open GET probe connection before parallel Range workers start.
            disconnectQuietly(probe.openGetConn);

            try {
                long written = downloadParallel(finalUrl, ua, total, chunks, partFile,
                        probe.prefetchedFirstByte, progress, cancel, job);
                verifyExactSize(partFile, written, total);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(true, chunks, written, total, false, false, finalUrl);
            } catch (CancelledException | StreamExpiredException e) {
                throw e;
            } catch (RateLimitException rle) {
                deleteQuietly(partFile);
                sleepInterruptible(rle.retryAfterMs, cancel, job);
                long written = downloadSingleStream(finalUrl, ua, total, partFile,
                        null, null, progress, cancel, job);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(false, 1, written, total > 0L ? total : written,
                        true, false, finalUrl);
            } catch (RangeIgnoredException ignored) {
                deleteQuietly(partFile);
                if (!allowSingleFallback) {
                    return new Result(false, 1, 0L, total, false, true, finalUrl);
                }
                long written = downloadSingleStream(finalUrl, ua, total, partFile,
                        null, null, progress, cancel, job);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(false, 1, written, total > 0L ? total : written,
                        true, true, finalUrl);
            } catch (IOException io) {
                deleteQuietly(partFile);
                if (!allowSingleFallback) {
                    throw io;
                }
                checkCancelled(cancel, job);
                long written = downloadSingleStream(finalUrl, ua, total, partFile,
                        null, null, progress, cancel, job);
                commitPart(partFile, dest, written);
                moved = true;
                return new Result(false, 1, written, total > 0L ? total : written,
                        true, false, finalUrl);
            }
        } finally {
            if (!moved) {
                deleteQuietly(partFile);
            }
        }
    }

    static int clampThreads(int requested) {
        if (requested <= 1) return 1;
        return Math.min(requested, MAX_THREADS);
    }

    static int computeChunkCount(long totalBytes, int requestedThreads, boolean rangeSupported) {
        if (!rangeSupported || requestedThreads <= 1) return 1;
        if (totalBytes < CHUNK_THRESHOLD_BYTES) return 1;
        long maxBySize = totalBytes / MIN_CHUNK_BYTES;
        return (int) Math.max(1L, Math.min(requestedThreads, maxBySize));
    }

    static long[][] partitionRanges(long startOffset, long totalBytes, int chunks) {
        long remaining = totalBytes - startOffset;
        int actualChunks = (int) Math.max(1L, Math.min(chunks, remaining));
        long[][] ranges = new long[actualChunks][2];
        long base = remaining / actualChunks;
        long rem = remaining % actualChunks;
        long cursor = startOffset;
        for (int i = 0; i < actualChunks; i++) {
            long len = base + (i < rem ? 1L : 0L);
            ranges[i][0] = cursor;
            ranges[i][1] = cursor + len - 1L;
            cursor += len;
        }
        return ranges;
    }

    static long parseContentRangeTotal(String header) {
        if (header == null || header.isEmpty()) return -1L;
        Matcher m = CONTENT_RANGE_TOTAL.matcher(header.trim());
        if (!m.find()) return -1L;
        try {
            long v = Long.parseLong(m.group(1));
            return v > 0L ? v : -1L;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static ProbeInfo probeServer(
            String url,
            String ua,
            long knownTotal,
            CancelToken cancel,
            ActiveJob job
    ) throws IOException {
        // First try HEAD (zero body bytes, resolves redirects to finalUrl).
        String currentUrl = url;
        HttpURLConnection headConn = null;
        try {
            headConn = openFollowingRedirects(currentUrl, "HEAD", ua, null, cancel, job);
            currentUrl = headConn.getURL().toString();
            int code = headConn.getResponseCode();
            if (code == 403 || code == 410) {
                throw new StreamExpiredException("HTTP " + code + " on HEAD");
            }
            if (code == 200) {
                String acceptRanges = headConn.getHeaderField("Accept-Ranges");
                String contentEncoding = headConn.getHeaderField("Content-Encoding");
                long cl = headConn.getContentLengthLong();
                if (cl <= 0L) cl = knownTotal;
                boolean identity = isIdentityEncoding(contentEncoding);
                boolean hasBytes = acceptRanges != null
                        && acceptRanges.toLowerCase(Locale.US).contains("bytes");
                boolean explicitlyNone = acceptRanges != null
                        && acceptRanges.toLowerCase(Locale.US).contains("none");
                if (explicitlyNone || !identity) {
                    return new ProbeInfo(currentUrl, cl, false, null, null);
                }
                if (hasBytes && cl > 0L) {
                    return new ProbeInfo(currentUrl, cl, true, null, null);
                }
            }
        } catch (StreamExpiredException | CancelledException e) {
            throw e;
        } catch (IOException ignored) {
            // Fall through to Range: bytes=0-0 GET probe.
        } finally {
            job.untrack(headConn);
            disconnectQuietly(headConn);
        }

        // Fall back to GET Range: bytes=0-0 probe to detect Content-Range support.
        HttpURLConnection getConn = openFollowingRedirects(currentUrl, "GET", ua, "bytes=0-0", cancel, job);
        String finalUrl = getConn.getURL().toString();
        try {
            int code = getConn.getResponseCode();
            if (code == 403 || code == 410) {
                job.untrack(getConn);
                disconnectQuietly(getConn);
                throw new StreamExpiredException("HTTP " + code + " on probe");
            }
            if (code == 429) {
                long retryAfter = parseRetryAfterMs(getConn.getHeaderField("Retry-After"));
                job.untrack(getConn);
                disconnectQuietly(getConn);
                sleepInterruptible(retryAfter, cancel, job);
                return new ProbeInfo(finalUrl, knownTotal, false, null, null);
            }
            String contentEncoding = getConn.getHeaderField("Content-Encoding");
            boolean identity = isIdentityEncoding(contentEncoding);
            if (code == 206) {
                long parsedTotal = parseContentRangeTotal(getConn.getHeaderField("Content-Range"));
                long total = parsedTotal > 0L ? parsedTotal : knownTotal;
                byte[] firstByte = null;
                try (InputStream in = getConn.getInputStream()) {
                    int b = in.read();
                    if (b >= 0) {
                        firstByte = new byte[]{(byte) b};
                    }
                }
                job.untrack(getConn);
                disconnectQuietly(getConn);
                boolean rangeOk = identity && total > 0L && firstByte != null;
                return new ProbeInfo(finalUrl, total, rangeOk, null, firstByte);
            }
            if (code == 200) {
                long cl = getConn.getContentLengthLong();
                if (cl <= 0L) cl = knownTotal;
                // Keep openGetConn so caller can stream directly without a second request.
                return new ProbeInfo(finalUrl, cl, false, getConn, null);
            }
            job.untrack(getConn);
            disconnectQuietly(getConn);
            throw new IOException("Unexpected HTTP " + code + " on probe");
        } catch (IOException e) {
            job.untrack(getConn);
            disconnectQuietly(getConn);
            throw e;
        }
    }

    private static long downloadParallel(
            String finalUrl,
            String ua,
            long totalBytes,
            int chunks,
            File partFile,
            byte[] prefetchedFirstByte,
            ProgressListener progress,
            CancelToken cancel,
            ActiveJob job
    ) throws IOException {
        long startOffset = prefetchedFirstByte != null ? prefetchedFirstByte.length : 0L;
        long[][] ranges = partitionRanges(startOffset, totalBytes, chunks);

        final AtomicLong downloaded = new AtomicLong(0L);
        final AtomicBoolean abort = new AtomicBoolean(false);
        final AtomicReferenceError firstError = new AtomicReferenceError();

        try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw");
             FileChannel channel = raf.getChannel()) {

            if (prefetchedFirstByte != null && prefetchedFirstByte.length > 0) {
                writeFully(channel, prefetchedFirstByte, prefetchedFirstByte.length, 0L);
                long d = downloaded.addAndGet(prefetchedFirstByte.length);
                if (progress != null) progress.onProgress(d, totalBytes);
            }

            ThreadPoolExecutor pool = getPool();
            List<Future<Long>> futures = new ArrayList<>(ranges.length);
            for (int i = 0; i < ranges.length; i++) {
                final long start = ranges[i][0];
                final long end = ranges[i][1];
                futures.add(pool.submit(() -> {
                    try {
                        return downloadRangeChunk(finalUrl, ua, start, end, totalBytes,
                                channel, downloaded, progress, cancel, job, abort);
                    } catch (Throwable t) {
                        abort.set(true);
                        firstError.record(t);
                        for (HttpURLConnection c : job.connections) {
                            disconnectQuietly(c);
                        }
                        throw t instanceof Exception ? (Exception) t : new IOException(t);
                    }
                }));
            }

            long totalWritten = startOffset;
            IOException deferred = null;
            for (Future<Long> f : futures) {
                try {
                    totalWritten += f.get();
                } catch (InterruptedException ie) {
                    abort.set(true);
                    Thread.currentThread().interrupt();
                    deferred = new CancelledException();
                } catch (ExecutionException ee) {
                    abort.set(true);
                    Throwable cause = ee.getCause();
                    firstError.record(cause);
                }
            }

            Throwable err = firstError.get();
            if (err != null) {
                if (err instanceof CancelledException) throw (CancelledException) err;
                if (err instanceof StreamExpiredException) throw (StreamExpiredException) err;
                if (err instanceof RateLimitException) throw (RateLimitException) err;
                if (err instanceof RangeIgnoredException) throw (RangeIgnoredException) err;
                if (err instanceof IOException) throw (IOException) err;
                throw new IOException(err);
            }
            if (deferred != null) throw deferred;
            channel.force(false);
            return totalWritten;
        }
    }

    private static long downloadRangeChunk(
            String finalUrl,
            String ua,
            long start,
            long end,
            long totalBytes,
            FileChannel channel,
            AtomicLong downloaded,
            ProgressListener progress,
            CancelToken cancel,
            ActiveJob job,
            AtomicBoolean abort
    ) throws IOException {
        long expectedLen = end - start + 1L;
        long chunkWritten = 0L;
        byte[] buf = new byte[IO_BUFFER_BYTES];
        IOException lastErr = null;

        for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
            if (abort.get() || isCancelled(cancel, job)) {
                throw new CancelledException();
            }
            if (attempt > 0) {
                sleepInterruptible(RETRY_BACKOFF_MS * attempt, cancel, job);
                if (abort.get() || isCancelled(cancel, job)) {
                    throw new CancelledException();
                }
            }
            long rangeStart = start + chunkWritten;
            HttpURLConnection conn = null;
            InputStream in = null;
            try {
                conn = openFollowingRedirects(finalUrl, "GET", ua,
                        "bytes=" + rangeStart + "-" + end, cancel, job);
                int code = conn.getResponseCode();
                if (code == 429) {
                    throw new RateLimitException(parseRetryAfterMs(conn.getHeaderField("Retry-After")));
                }
                if (code == 403 || code == 410) {
                    throw new StreamExpiredException("HTTP " + code + " on chunk");
                }
                if (code == 200) {
                    throw new RangeIgnoredException("Server returned HTTP 200 instead of 206");
                }
                if (code != 206) {
                    throw new IOException("Chunk HTTP " + code);
                }
                String contentRange = conn.getHeaderField("Content-Range");
                if (contentRange != null && !contentRange.trim().isEmpty()) {
                    String prefix = "bytes " + rangeStart + "-";
                    if (!contentRange.trim().toLowerCase(Locale.US).startsWith(prefix)) {
                        throw new RangeIgnoredException("Unexpected Content-Range: " + contentRange);
                    }
                }
                in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_BYTES);
                while (chunkWritten < expectedLen) {
                    if (abort.get() || isCancelled(cancel, job)) {
                        throw new CancelledException();
                    }
                    int toRead = (int) Math.min(buf.length, expectedLen - chunkWritten);
                    int n = in.read(buf, 0, toRead);
                    if (n < 0) break;
                    if (n > 0) {
                        writeFully(channel, buf, n, start + chunkWritten);
                        chunkWritten += n;
                        long d = downloaded.addAndGet(n);
                        if (progress != null) progress.onProgress(d, totalBytes);
                    }
                }
                if (chunkWritten == expectedLen) {
                    return chunkWritten;
                }
                lastErr = new IOException("Truncated chunk " + chunkWritten + "/" + expectedLen);
            } catch (CancelledException | StreamExpiredException | RateLimitException
                     | RangeIgnoredException e) {
                throw e;
            } catch (IOException io) {
                if (abort.get() || isCancelled(cancel, job)) {
                    throw new CancelledException();
                }
                lastErr = io;
            } finally {
                closeQuietly(in);
                job.untrack(conn);
                disconnectQuietly(conn);
            }
        }
        throw lastErr != null ? lastErr : new IOException("Chunk download failed");
    }

    private static long downloadSingleStream(
            String url,
            String ua,
            long knownTotal,
            File partFile,
            HttpURLConnection existingConn,
            byte[] prefetchedFirstByte,
            ProgressListener progress,
            CancelToken cancel,
            ActiveJob job
    ) throws IOException {
        HttpURLConnection conn = existingConn;
        InputStream in = null;
        long total = knownTotal;
        long written = 0L;
        try {
            if (conn == null) {
                checkCancelled(cancel, job);
                conn = openFollowingRedirects(url, "GET", ua, null, cancel, job);
                int code = conn.getResponseCode();
                if (code == 403 || code == 410) {
                    throw new StreamExpiredException("HTTP " + code);
                }
                if (code == 429) {
                    sleepInterruptible(parseRetryAfterMs(conn.getHeaderField("Retry-After")), cancel, job);
                    job.untrack(conn);
                    disconnectQuietly(conn);
                    conn = openFollowingRedirects(url, "GET", ua, null, cancel, job);
                    code = conn.getResponseCode();
                    if (code == 403 || code == 410) {
                        throw new StreamExpiredException("HTTP " + code);
                    }
                }
                if (code != 200 && code != 206) {
                    throw new IOException("Unexpected HTTP " + code);
                }
                long cl = conn.getContentLengthLong();
                if (cl > 0L) total = cl;
            } else {
                long cl = conn.getContentLengthLong();
                if (cl > 0L) total = cl;
            }

            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(partFile), IO_BUFFER_BYTES)) {
                if (prefetchedFirstByte != null && prefetchedFirstByte.length > 0 && existingConn != null) {
                    out.write(prefetchedFirstByte);
                    written += prefetchedFirstByte.length;
                    if (progress != null) progress.onProgress(written, total);
                }
                in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_BYTES);
                byte[] buf = new byte[IO_BUFFER_BYTES];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    checkCancelled(cancel, job);
                    if (n > 0) {
                        out.write(buf, 0, n);
                        written += n;
                        if (progress != null) progress.onProgress(written, total);
                    }
                }
                out.flush();
            }
            verifyExactSize(partFile, written, total);
            return written;
        } finally {
            closeQuietly(in);
            job.untrack(conn);
            disconnectQuietly(conn);
        }
    }

    private static HttpURLConnection openFollowingRedirects(
            String startUrl,
            String method,
            String ua,
            String rangeHeader,
            CancelToken cancel,
            ActiveJob job
    ) throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            checkCancelled(cancel, job);
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (rangeHeader != null) {
                conn.setRequestProperty("Range", rangeHeader);
            }
            job.track(conn);
            int code;
            try {
                code = conn.getResponseCode();
            } catch (IOException e) {
                job.untrack(conn);
                disconnectQuietly(conn);
                throw e;
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                job.untrack(conn);
                disconnectQuietly(conn);
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Redirect without Location (HTTP " + code + ")");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static void writeFully(FileChannel channel, byte[] buf, int length, long position)
            throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(buf, 0, length);
        long pos = position;
        while (bb.hasRemaining()) {
            int n = channel.write(bb, pos);
            if (n <= 0) {
                throw new IOException("Short FileChannel write");
            }
            pos += n;
        }
    }

    private static void verifyExactSize(File file, long written, long expectedTotal) throws IOException {
        if (expectedTotal > 0L && written != expectedTotal) {
            throw new IOException("Truncated download: got " + written + " expected " + expectedTotal);
        }
        long diskLen = file.length();
        if (diskLen != written) {
            throw new IOException("File size mismatch: disk=" + diskLen + " written=" + written);
        }
    }

    private static void commitPart(File partFile, File dest, long expectedBytes) throws IOException {
        if (dest.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
        }
        if (!partFile.renameTo(dest)) {
            throw new IOException("Failed to rename " + partFile.getName() + " to " + dest.getName());
        }
        if (dest.length() != expectedBytes) {
            throw new IOException("Committed file size mismatch");
        }
    }

    private static boolean isIdentityEncoding(String encoding) {
        if (encoding == null || encoding.trim().isEmpty()) return true;
        return "identity".equalsIgnoreCase(encoding.trim());
    }

    private static long parseRetryAfterMs(String header) {
        if (header == null || header.trim().isEmpty()) return RETRY_BACKOFF_MS;
        try {
            long sec = Long.parseLong(header.trim());
            if (sec <= 0L) return RETRY_BACKOFF_MS;
            return Math.min(sec * 1000L, MAX_RETRY_AFTER_MS);
        } catch (NumberFormatException ignored) {
            return RETRY_BACKOFF_MS;
        }
    }

    private static boolean isCancelled(CancelToken cancel, ActiveJob job) {
        return (job != null && job.cancelled.get()) || (cancel != null && cancel.isCancelled());
    }

    private static void checkCancelled(CancelToken cancel, ActiveJob job) throws CancelledException {
        if (isCancelled(cancel, job)) {
            throw new CancelledException();
        }
    }

    private static void sleepInterruptible(long ms, CancelToken cancel, ActiveJob job) throws CancelledException {
        long remaining = Math.max(0L, ms);
        long deadline = System.currentTimeMillis() + remaining;
        while (remaining > 0L) {
            checkCancelled(cancel, job);
            try {
                Thread.sleep(Math.min(remaining, 100L));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new CancelledException();
            }
            remaining = deadline - System.currentTimeMillis();
        }
    }

    private static ThreadPoolExecutor getPool() {
        ThreadPoolExecutor exec = sPool;
        if (exec != null) return exec;
        synchronized (FastVideoDownloader.class) {
            exec = sPool;
            if (exec != null) return exec;
            AtomicInteger seq = new AtomicInteger(1);
            ThreadFactory factory = r -> {
                Thread t = new Thread(r, "morphe-vid-chunk-" + seq.getAndIncrement());
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY);
                return t;
            };
            exec = new ThreadPoolExecutor(
                    MAX_THREADS, MAX_THREADS, 15L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), factory);
            exec.allowCoreThreadTimeOut(true);
            sPool = exec;
            return exec;
        }
    }

    private static final class AtomicReferenceError {
        private Throwable error;

        synchronized void record(Throwable t) {
            if (t == null) return;
            if (error == null) {
                error = t;
            } else if (t instanceof CancelledException && !(error instanceof CancelledException)) {
                error = t;
            } else if (t instanceof StreamExpiredException && !(error instanceof CancelledException)
                    && !(error instanceof StreamExpiredException)) {
                error = t;
            } else if (t instanceof RateLimitException && !(error instanceof CancelledException)
                    && !(error instanceof StreamExpiredException)
                    && !(error instanceof RateLimitException)) {
                error = t;
            }
        }

        synchronized Throwable get() {
            return error;
        }
    }

    // -------------------------------------------------------------------------
    // Joey DownloadService hooks (all wrapped in try/catch Throwable)
    // -------------------------------------------------------------------------

    /**
     * Hooked at the start of {@code DownloadService.onEvent(Lea/j;)V} so tapping Cancel on
     * Joey's download notification aborts in-flight parallel chunks immediately.
     */
    public static void onCancelEvent(Object cancelEvent) {
        if (cancelEvent == null || sActiveJobs.isEmpty()) return;
        try {
            Method getId = sCancelEventId;
            if (getId == null) {
                getId = cancelEvent.getClass().getMethod("a");
                sCancelEventId = getId;
            }
            Object idObj = getId.invoke(cancelEvent);
            if (idObj instanceof Integer) {
                ActiveJob job = sActiveJobs.get(idObj);
                if (job != null) {
                    job.cancel();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Hooked in {@code DownloadService.y(Intent)} right before FileDownloader starts a direct
     * {@code DOWNLOADURL} transfer. Returns {@code true} if handled (completed or cancelled),
     * or {@code false} to fall back seamlessly to Joey's normal downloader.
     */
    public static boolean tryDownloadForService(
            Object serviceObj,
            String url,
            String destPath,
            Object notifBuilder,
            int notifId
    ) {
        File dest = null;
        ActiveJob job = null;
        try {
            if (!(serviceObj instanceof Context) || url == null || destPath == null) return false;
            Context ctx = (Context) serviceObj;
            if (!isEnabled(ctx)) return false;
            int t = threads(ctx);
            if (t <= 1) return false;
            if (!isEligibleDirectVideoUrl(url)) return false;
            if (!ensureReflection(serviceObj)) return false;

            dest = new File(destPath);
            job = new ActiveJob();
            sActiveJobs.put(notifId, job);

            // Keep DownloadService alive in foreground (idempotent if we fall back to FileDownloader).
            invokeQuietly(sDsStartFg, serviceObj, notifId);
            String ua = resolveServiceUserAgent(url);
            final ActiveJob activeJob = job;

            Result res = downloadWithJob(
                    url, ua, -1L, t, /*allowSingleFallback=*/false, dest,
                    (done, total) -> updateServiceProgress(serviceObj, notifBuilder, notifId, done, total),
                    () -> activeJob.cancelled.get(),
                    activeJob);

            if (res.rangeUnsupported) {
                // Range not supported or file < 1 MB: fall back cleanly to Joey's normal downloader.
                return false;
            }
            if (dest.length() <= 0L) {
                deleteQuietly(dest);
                return false;
            }

            // Hand off to Joey's normal filing + completion notification + cleanup flow.
            sDsFileVideo.invoke(serviceObj, destPath, dest.getName());
            invokeQuietly(sDsDone, null, serviceObj, notifId);
            Log.i(TAG, "fast direct dl ok chunks=" + res.chunks + " bytes=" + res.bytes);
            return true;
        } catch (CancelledException ce) {
            deleteQuietly(dest);
            invokeQuietly(sDsDone, null, serviceObj, notifId);
            return true;
        } catch (Throwable t) {
            deleteQuietly(dest);
            Log.w(TAG, "fast direct dl fallback: " + t.getClass().getSimpleName());
            return false;
        } finally {
            if (job != null) {
                sActiveJobs.remove(notifId, job);
            }
        }
    }

    /**
     * Hooked in {@code DownloadService.y(Intent)} for {@code REDDIT_VIDEO_URL} downloads when
     * {@code DOWNLOAD_IN_CACHE} is false. Handles single video + optional single audio track
     * (typical v.redd.it MP4 downloads); multi-segment DASH playlists return {@code false} and
     * continue on Joey's normal downloader.
     */
    public static boolean tryDownloadRedditForService(
            Object serviceObj,
            List<?> tasks,
            String outPath,
            Object notifBuilder,
            int notifId
    ) {
        File videoFile = null;
        File audioFile = null;
        File outFile = null;
        ActiveJob job = null;
        try {
            if (!(serviceObj instanceof Context) || tasks == null || outPath == null) return false;
            int size = tasks.size();
            if (size < 1 || size > 2) return false;
            Context ctx = (Context) serviceObj;
            if (!isEnabled(ctx)) return false;
            int t = threads(ctx);
            if (t <= 1) return false;
            if (!ensureReflection(serviceObj)) return false;

            String videoUrl = null;
            String videoPath = null;
            String audioUrl = null;
            String audioPath = null;

            for (Object task : tasks) {
                if (task == null) return false;
                String taskUrl = (String) sTaskGetUrl.invoke(task);
                String taskPath = (String) sTaskGetPath.invoke(task);
                if (taskUrl == null || taskPath == null) return false;
                if (!isEligibleDirectVideoUrl(taskUrl)) return false;
                if (taskPath.contains(".video")) {
                    if (videoUrl != null) return false;
                    videoUrl = taskUrl;
                    videoPath = taskPath;
                } else if (taskPath.contains(".audio")) {
                    if (audioUrl != null) return false;
                    audioUrl = taskUrl;
                    audioPath = taskPath;
                } else {
                    return false;
                }
            }
            if (videoUrl == null || videoPath == null) return false;

            videoFile = new File(videoPath);
            audioFile = audioPath != null ? new File(audioPath) : null;
            outFile = new File(outPath);
            job = new ActiveJob();
            sActiveJobs.put(notifId, job);

            invokeQuietly(sDsStartFg, serviceObj, notifId);
            postBuilderNotification(serviceObj, notifBuilder, notifId);
            String ua = resolveServiceUserAgent(videoUrl);
            final ActiveJob activeJob = job;

            Result vRes = downloadWithJob(
                    videoUrl, ua, -1L, t, /*allowSingleFallback=*/false, videoFile,
                    (done, total) -> updateServiceProgress(serviceObj, notifBuilder, notifId, done, total),
                    () -> activeJob.cancelled.get(),
                    activeJob);
            if (vRes.rangeUnsupported) {
                // Range unsupported or < 1 MB: let Joey's normal downloader handle it.
                return false;
            }
            if (videoFile.length() <= 0L) {
                deleteQuietly(videoFile);
                return false;
            }

            String finalAudioPath = "";
            if (audioUrl != null && audioFile != null) {
                String audioUa = resolveServiceUserAgent(audioUrl);
                downloadWithJob(
                        audioUrl, audioUa, -1L, t, /*allowSingleFallback=*/true, audioFile,
                        null, () -> activeJob.cancelled.get(), activeJob);
                if (audioFile.length() > 0L) {
                    finalAudioPath = audioPath;
                }
            }

            if (activeJob.cancelled.get()) {
                throw new CancelledException();
            }

            sMuxSingle.invoke(null, videoPath, finalAudioPath, outPath);
            if (outFile.length() <= 0L) {
                deleteQuietly(outFile);
                return false;
            }

            deleteQuietly(videoFile);
            deleteQuietly(audioFile);

            // Matches DownloadService.J when downloadInCache == false.
            sDsFileVideo.invoke(serviceObj, outPath, outFile.getName());
            invokeQuietly(sDsDone, null, serviceObj, notifId);
            Log.i(TAG, "fast reddit dl ok chunks=" + vRes.chunks + " bytes=" + vRes.bytes);
            return true;
        } catch (CancelledException ce) {
            deleteQuietly(videoFile);
            deleteQuietly(audioFile);
            deleteQuietly(outFile);
            invokeQuietly(sDsDone, null, serviceObj, notifId);
            return true;
        } catch (Throwable t) {
            deleteQuietly(videoFile);
            deleteQuietly(audioFile);
            deleteQuietly(outFile);
            Log.w(TAG, "fast reddit dl fallback: " + t.getClass().getSimpleName());
            return false;
        } finally {
            if (job != null) {
                sActiveJobs.remove(notifId, job);
            }
        }
    }

    private static boolean ensureReflection(Object serviceObj) {
        if (sReflectReady) return true;
        if (sReflectFailed) return false;
        synchronized (FastVideoDownloader.class) {
            if (sReflectReady) return true;
            if (sReflectFailed) return false;
            try {
                Class<?> dsClass = serviceObj.getClass();
                ClassLoader cl = dsClass.getClassLoader();
                Class<?> notifClass = Class.forName("android.app.Notification", true, cl);
                Class<?> builderClass = Class.forName("androidx.core.app.n$d", true, cl);
                Class<?> taskClass = Class.forName("y3.a", true, cl);
                Class<?> muxClass = Class.forName("ab.g", true, cl);

                Method h = dsClass.getDeclaredMethod("H", int.class);
                h.setAccessible(true);
                Method f = dsClass.getMethod("F", String.class, String.class);
                Method b = dsClass.getDeclaredMethod("b", dsClass, int.class);
                b.setAccessible(true);
                Method g = dsClass.getDeclaredMethod("g", dsClass, int.class);
                g.setAccessible(true);
                Method d = dsClass.getDeclaredMethod("d", dsClass, int.class, notifClass);
                d.setAccessible(true);
                Method x = dsClass.getDeclaredMethod("x", String.class);
                x.setAccessible(true);

                sDsStartFg = h;
                sDsFileVideo = f;
                sDsDone = b;
                sDsCanNotify = g;
                sDsNotify = d;
                sDsUserAgent = x;
                sTaskGetUrl = taskClass.getMethod("getUrl");
                sTaskGetPath = taskClass.getMethod("G");
                sMuxSingle = muxClass.getMethod("c", String.class, String.class, String.class);
                sNotifProgress = builderClass.getMethod("s", int.class, int.class, boolean.class);
                sNotifBuild = builderClass.getMethod("b");
                sReflectReady = true;
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "reflection init failed: " + t.getClass().getSimpleName());
                sReflectFailed = true;
                return false;
            }
        }
    }

    private static String resolveServiceUserAgent(String url) {
        try {
            Method m = sDsUserAgent;
            if (m != null) {
                Object ua = m.invoke(null, url);
                if (ua instanceof String && !((String) ua).isEmpty()) {
                    return (String) ua;
                }
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_UA;
    }

    private static void postBuilderNotification(Object serviceObj, Object builder, int notifId) {
        if (builder == null || sNotifBuild == null || sDsNotify == null) return;
        try {
            Object notif = sNotifBuild.invoke(builder);
            if (notif != null) {
                sDsNotify.invoke(null, serviceObj, notifId, notif);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateServiceProgress(
            Object serviceObj,
            Object builder,
            int notifId,
            long done,
            long total
    ) {
        if (builder == null || total <= 0L || sDsCanNotify == null || sNotifProgress == null
                || sNotifBuild == null || sDsNotify == null) {
            return;
        }
        try {
            Object allowed = sDsCanNotify.invoke(null, serviceObj, notifId);
            if (!Boolean.TRUE.equals(allowed)) return;
            int pct = (int) Math.min(100L, Math.max(0L, (done * 100L) / total));
            sNotifProgress.invoke(builder, 100, pct, false);
            Object notif = sNotifBuild.invoke(builder);
            if (notif != null) {
                sDsNotify.invoke(null, serviceObj, notifId, notif);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void invokeQuietly(Method m, Object target, Object... args) {
        if (m == null) return;
        try {
            m.invoke(target, args);
        } catch (Throwable ignored) {
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void disconnectQuietly(HttpURLConnection conn) {
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Throwable ignored) {
            }
        }
    }
}
