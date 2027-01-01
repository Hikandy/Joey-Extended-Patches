package app.mightymorphing.extension.joey;

import android.content.Context;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Replaces Joey's Universal Image Loader (UIL) HttpURLConnection fetcher with OkHttp3 HTTP/2,
 * lifts UIL's thread priority from MIN_PRIORITY (1) to 4, and optionally splits images >= 1 MB
 * into parallel HTTP Range chunks over HTTP/1.1 connections (configurable Off / 2 / 4 / 8 / 16).
 */
@SuppressWarnings("unused")
public final class FastImageLoader {
    static final long CHUNK_THRESHOLD_BYTES = 1024L * 1024L;
    static final long MIN_CHUNK_BYTES = 64L * 1024L;

    private static final int MIN_THREAD_PRIORITY = 4;
    private static final int STREAM_BUFFER_BYTES = 32 * 1024;
    private static final int MAX_CHUNK_RETRIES = 2;
    private static final int MAX_NO_RANGE_HOSTS = 64;
    private static final int MAX_RECENT_LOADS = 64;
    private static final long STALE_PART_AGE_MS = 5L * 60L * 1000L;
    private static final String ALLOWED_URI_CHARS = "@#&=*+-_.,:!?()/~'%";
    private static final String PART_PREFIX = "morphe_img_";
    private static final String PART_SUFFIX = ".part";

    private static final Set<String> sNoRangeHosts = ConcurrentHashMap.newKeySet();
    private static final Map<String, LoadInfo> sRecentLoads = new LinkedHashMap<String, LoadInfo>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, LoadInfo> eldest) {
            return size() > MAX_RECENT_LOADS;
        }
    };
    private static final AtomicBoolean sStaleCleaned = new AtomicBoolean(false);
    private static final AtomicLong sTaskSeq = new AtomicLong(0);

    private static volatile OkHttpTransport sTransport;
    private static volatile boolean sTransportInitFailed;
    private static volatile ThreadPoolExecutor sChunkExecutor;

    private FastImageLoader() {
    }

    /** Hooked at the start of Lb5/e$b;.z(int) (UIL ImageLoaderConfiguration.Builder.threadPriority). */
    public static int adjustThreadPriority(int priority) {
        return priority < MIN_THREAD_PRIORITY ? MIN_THREAD_PRIORITY : priority;
    }

    /**
     * Hooked at the start of Lg5/a;.h(String, Object) (UIL BaseImageDownloader.getStreamFromNetwork).
     * Returns null to let Joey's original HttpURLConnection implementation handle the request.
     */
    public static InputStream getStreamFromNetwork(Context context, String imageUri, Object extra)
            throws IOException {
        if (!isHttpUrl(imageUri)) return null;
        OkHttpTransport transport = getTransport();
        if (transport == null) return null;

        String encodedUrl = encodeUri(imageUri);
        int threads = MorpheSettings.imageDownloadThreads(context);
        File tempDir = resolveTempDir(context);
        try {
            return fetchStream(transport, imageUri, encodedUrl, threads, tempDir);
        } catch (IllegalArgumentException badUrl) {
            return null;
        }
    }

    static LoadInfo recentLoadInfo(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (sRecentLoads) {
            LoadInfo info = sRecentLoads.get(url);
            if (info != null) return info;
            String encoded = encodeUri(url);
            if (!encoded.equals(url)) return sRecentLoads.get(encoded);
            return null;
        }
    }

    static void recordLoadInfo(String rawUrl, String finalUrl, LoadInfo info) {
        if (info == null) return;
        synchronized (sRecentLoads) {
            if (rawUrl != null && !rawUrl.isEmpty()) sRecentLoads.put(rawUrl, info);
            if (finalUrl != null && !finalUrl.isEmpty() && !finalUrl.equals(rawUrl)) {
                sRecentLoads.put(finalUrl, info);
            }
        }
    }

    static String normalizeProtocol(String proto) {
        if (proto == null || proto.trim().isEmpty()) return null;
        String lower = proto.trim().toLowerCase(Locale.US);
        if ("h2".equals(lower) || "h2_prior_knowledge".equals(lower) || "http/2".equals(lower)) {
            return "HTTP/2";
        }
        if ("http/1.1".equals(lower) || "http_1_1".equals(lower)) return "HTTP/1.1";
        if ("http/1.0".equals(lower) || "http_1_0".equals(lower)) return "HTTP/1.0";
        if ("quic".equals(lower) || "h3".equals(lower)) return "HTTP/3";
        return proto.trim().toUpperCase(Locale.US);
    }

    static final class LoadInfo {
        final long elapsedMs;
        final long bytes;
        final int chunks;
        final String protocol;

        LoadInfo(long elapsedMs, long bytes, int chunks, String protocol) {
            this.elapsedMs = Math.max(0L, elapsedMs);
            this.bytes = Math.max(0L, bytes);
            this.chunks = Math.max(1, chunks);
            this.protocol = protocol;
        }
    }

    /** Evicts idle pooled sockets from any already-initialized OkHttp clients. */
    public static void evictIdleConnections() {
        OkHttpTransport transport = sTransport;
        if (transport != null) {
            transport.evictIdle();
        }
    }

    /**
     * Fetches text/JSON/HTML over the shared HTTP/2 OkHttp3 client (with transparent gzip and DNS cache).
     * Returns {@code null} when OkHttp3 is unavailable or a non-2xx / transport error occurs so callers can fall back.
     */
    static String fetchTextHttp2(String url, String authorization, int maxBytes) {
        if (!isHttpUrl(url)) return null;
        OkHttpTransport transport = getTransport();
        if (transport == null) return null;
        return transport.fetchText(url, authorization, maxBytes);
    }

    static InputStream fetchStream(Transport transport, String url, int requestedThreads, File tempDir)
            throws IOException {
        return fetchStream(transport, url, url, requestedThreads, tempDir);
    }

    static InputStream fetchStream(Transport transport, String rawUrl, String url, int requestedThreads, File tempDir)
            throws IOException {
        long startMs = System.currentTimeMillis();
        HttpResponseHandle resp0 = transport.execute(url, null, false);
        int code;
        try {
            code = resp0.code();
        } catch (Throwable t) {
            safeClose(resp0);
            if (t instanceof IOException) throw (IOException) t;
            throw new IOException(t);
        }
        if (code != 200) {
            safeClose(resp0);
            throw new IOException("Image request failed with response code " + code);
        }

        String finalUrl = resp0.finalUrl();
        if (finalUrl == null || finalUrl.isEmpty()) finalUrl = url;
        long contentLength = resp0.contentLength();
        String acceptRanges = resp0.header("Accept-Ranges");
        String contentEncoding = resp0.header("Content-Encoding");
        boolean hostBlocked = isHostNoRange(finalUrl);

        int chunks = computeChunkCount(contentLength, requestedThreads, acceptRanges, contentEncoding, hostBlocked);
        if (chunks <= 1) {
            return singleStream(resp0, contentLength, rawUrl, finalUrl, startMs);
        }

        cleanStalePartsOnce(tempDir);
        long[][] ranges = partitionRanges(contentLength, chunks);
        File tmpFile = null;
        RandomAccessFile raf = null;
        FileChannel channel = null;
        try {
            if (tempDir != null && !tempDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempDir.mkdirs();
            }
            tmpFile = File.createTempFile(PART_PREFIX, PART_SUFFIX, tempDir);
            raf = new RandomAccessFile(tmpFile, "rw");
            channel = raf.getChannel();
        } catch (Throwable t) {
            safeCloseChannel(channel);
            safeCloseCloseable(raf);
            safeDelete(tmpFile);
            return singleStream(resp0, contentLength, rawUrl, finalUrl, startMs);
        }

        ChunkedImageStream stream = new ChunkedImageStream(
                transport, rawUrl, finalUrl, contentLength, ranges, resp0, tmpFile, raf, channel, startMs);
        stream.start(getChunkExecutor());
        return stream;
    }

    static int computeChunkCount(long contentLength, int requestedThreads,
                                 String acceptRanges, String contentEncoding, boolean hostBlocked) {
        if (requestedThreads <= 1) return 1;
        if (contentLength < CHUNK_THRESHOLD_BYTES || contentLength > Integer.MAX_VALUE) return 1;
        if (hostBlocked) return 1;
        if (acceptRanges == null || !acceptRanges.toLowerCase(Locale.US).contains("bytes")) return 1;
        if (contentEncoding != null && !contentEncoding.isEmpty()
                && !"identity".equalsIgnoreCase(contentEncoding.trim())) {
            return 1;
        }
        int maxBySize = (int) Math.min(requestedThreads, contentLength / MIN_CHUNK_BYTES);
        return Math.max(1, maxBySize);
    }

    static long[][] partitionRanges(long totalBytes, int chunks) {
        long[][] ranges = new long[chunks][2];
        long base = totalBytes / chunks;
        long rem = totalBytes % chunks;
        long cursor = 0L;
        for (int i = 0; i < chunks; i++) {
            long len = base + (i < rem ? 1L : 0L);
            ranges[i][0] = cursor;
            ranges[i][1] = cursor + len - 1L;
            cursor += len;
        }
        return ranges;
    }

    static boolean isHostNoRange(String url) {
        String host = extractHost(url);
        return host != null && sNoRangeHosts.contains(host);
    }

    static void clearNoRangeHostsForTest() {
        sNoRangeHosts.clear();
    }

    private static void markHostNoRange(String url) {
        String host = extractHost(url);
        if (host == null || host.isEmpty()) return;
        if (sNoRangeHosts.size() >= MAX_NO_RANGE_HOSTS) return;
        sNoRangeHosts.add(host);
    }

    private static String extractHost(String url) {
        if (url == null) return null;
        try {
            String host = new URL(url).getHost();
            return host == null || host.isEmpty() ? null : host.toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static InputStream singleStream(HttpResponseHandle resp, long contentLength,
                                            String rawUrl, String finalUrl, long startMs) {
        int available = (int) Math.max(0L, Math.min(contentLength, Integer.MAX_VALUE));
        return new SizedResponseStream(
                new BufferedInputStream(resp.byteStream(), STREAM_BUFFER_BYTES),
                resp, available, rawUrl, finalUrl, startMs);
    }

    private static boolean isHttpUrl(String url) {
        if (url == null || url.length() < 8) return false;
        return url.regionMatches(true, 0, "http://", 0, 7)
                || url.regionMatches(true, 0, "https://", 0, 8);
    }

    private static String encodeUri(String imageUri) {
        try {
            String encoded = Uri.encode(imageUri, ALLOWED_URI_CHARS);
            return encoded != null ? encoded : imageUri;
        } catch (Throwable ignored) {
            return imageUri;
        }
    }

    private static File resolveTempDir(Context context) {
        try {
            Context target = context != null ? context : ModernUi.getContext();
            if (target != null) {
                File dir = target.getCacheDir();
                if (dir != null) return dir;
            }
        } catch (Throwable ignored) {
        }
        String sysTmp = System.getProperty("java.io.tmpdir");
        return sysTmp != null ? new File(sysTmp) : null;
    }

    private static void cleanStalePartsOnce(File tempDir) {
        if (tempDir == null || !sStaleCleaned.compareAndSet(false, true)) return;
        try {
            File[] files = tempDir.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - STALE_PART_AGE_MS;
            for (File f : files) {
                String name = f.getName();
                if (name.startsWith(PART_PREFIX) && name.endsWith(PART_SUFFIX)
                        && f.lastModified() < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static ThreadPoolExecutor getChunkExecutor() {
        ThreadPoolExecutor exec = sChunkExecutor;
        if (exec != null) return exec;
        synchronized (FastImageLoader.class) {
            exec = sChunkExecutor;
            if (exec != null) return exec;
            AtomicInteger id = new AtomicInteger(1);
            ThreadFactory factory = r -> {
                Thread t = new Thread(r, "morphe-img-chunk-" + id.getAndIncrement());
                t.setDaemon(true);
                t.setPriority(MIN_THREAD_PRIORITY);
                return t;
            };
            exec = new ThreadPoolExecutor(
                    32, 32, 15L, TimeUnit.SECONDS,
                    new PriorityBlockingQueue<>(), factory);
            exec.allowCoreThreadTimeOut(true);
            sChunkExecutor = exec;
            return exec;
        }
    }

    private static OkHttpTransport getTransport() {
        OkHttpTransport t = sTransport;
        if (t != null) return t;
        if (sTransportInitFailed) return null;
        synchronized (FastImageLoader.class) {
            t = sTransport;
            if (t != null) return t;
            if (sTransportInitFailed) return null;
            try {
                t = new OkHttpTransport();
                sTransport = t;
                return t;
            } catch (Throwable ignored) {
                sTransportInitFailed = true;
                return null;
            }
        }
    }

    private static void safeClose(HttpResponseHandle handle) {
        if (handle != null) {
            try {
                handle.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeCancel(HttpResponseHandle handle) {
        if (handle != null) {
            try {
                handle.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeCloseChannel(FileChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeCloseCloseable(RandomAccessFile raf) {
        if (raf != null) {
            try {
                raf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeDelete(File file) {
        if (file != null) {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeFully(FileChannel channel, byte[] buf, int length, long position)
            throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(buf, 0, length);
        long pos = position;
        while (bb.hasRemaining()) {
            int n = channel.write(bb, pos);
            if (n <= 0) {
                throw new IOException("Failed to write chunk data to temp file");
            }
            pos += n;
        }
    }

    interface Transport {
        HttpResponseHandle execute(String url, String rangeHeader, boolean forceHttp11) throws IOException;
    }

    interface HttpResponseHandle {
        int code();

        String finalUrl();

        long contentLength();

        String header(String name);

        default String protocol() {
            return null;
        }

        InputStream byteStream();

        void cancel();

        void close();
    }

    private static final class SizedResponseStream extends InputStream {
        private final InputStream in;
        private final HttpResponseHandle handle;
        private final int totalLength;
        private final String rawUrl;
        private final String finalUrl;
        private final long startMs;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean statsRecorded = new AtomicBoolean(false);
        private long bytesRead;

        SizedResponseStream(InputStream in, HttpResponseHandle handle, int totalLength,
                            String rawUrl, String finalUrl, long startMs) {
            this.in = in;
            this.handle = handle;
            this.totalLength = totalLength;
            this.rawUrl = rawUrl;
            this.finalUrl = finalUrl;
            this.startMs = startMs;
        }

        private void recordStatsIfNeeded() {
            if (bytesRead <= 0L) return;
            if (!statsRecorded.compareAndSet(false, true)) return;
            long elapsed = System.currentTimeMillis() - startMs;
            String proto = normalizeProtocol(handle.protocol());
            recordLoadInfo(rawUrl, finalUrl, new LoadInfo(elapsed, bytesRead, 1, proto));
        }

        @Override
        public int available() {
            return totalLength;
        }

        @Override
        public int read() throws IOException {
            int v = in.read();
            if (v == -1) recordStatsIfNeeded();
            else bytesRead++;
            return v;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n == -1) recordStatsIfNeeded();
            else if (n > 0) bytesRead += n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = in.skip(n);
            if (skipped > 0L) bytesRead += skipped;
            return skipped;
        }

        @Override
        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            try {
                recordStatsIfNeeded();
                in.close();
            } finally {
                safeClose(handle);
            }
        }
    }

    private static final class ChunkTask implements Runnable, Comparable<ChunkTask> {
        private final int priority;
        private final long seq;
        private final Runnable body;

        ChunkTask(int priority, Runnable body) {
            this.priority = priority;
            this.seq = sTaskSeq.getAndIncrement();
            this.body = body;
        }

        @Override
        public void run() {
            body.run();
        }

        @Override
        public int compareTo(ChunkTask other) {
            int p = Integer.compare(this.priority, other.priority);
            if (p != 0) return p;
            return Long.compare(this.seq, other.seq);
        }
    }

    private static final class ChunkedImageStream extends InputStream {
        private final Transport transport;
        private final String rawUrl;
        private final String finalUrl;
        private final long startMs;
        private final long totalBytes;
        private final long[][] ranges;
        private final long[] written;
        private final HttpResponseHandle[] activeHandles;
        private final File tmpFile;
        private final RandomAccessFile raf;
        private final FileChannel channel;
        private final Object monitor = new Object();
        private final AtomicInteger openRefs;
        private final AtomicBoolean streamClosed = new AtomicBoolean(false);
        private final AtomicBoolean statsRecorded = new AtomicBoolean(false);

        private volatile boolean closed;
        private volatile boolean failed;
        private volatile IOException firstError;

        private long readPos;
        private int curChunk;
        private final byte[] singleByte = new byte[1];

        ChunkedImageStream(Transport transport, String rawUrl, String finalUrl, long totalBytes, long[][] ranges,
                           HttpResponseHandle resp0, File tmpFile, RandomAccessFile raf, FileChannel channel,
                           long startMs) {
            this.transport = transport;
            this.rawUrl = rawUrl;
            this.finalUrl = finalUrl;
            this.startMs = startMs;
            this.totalBytes = totalBytes;
            this.ranges = ranges;
            this.written = new long[ranges.length];
            this.activeHandles = new HttpResponseHandle[ranges.length];
            this.activeHandles[0] = resp0;
            this.tmpFile = tmpFile;
            this.raf = raf;
            this.channel = channel;
            this.openRefs = new AtomicInteger(1 + ranges.length);
        }

        private void recordCompletedStats() {
            if (!statsRecorded.compareAndSet(false, true)) return;
            long elapsed = System.currentTimeMillis() - startMs;
            recordLoadInfo(rawUrl, finalUrl, new LoadInfo(elapsed, totalBytes, ranges.length, "HTTP/1.1"));
        }

        void start(ThreadPoolExecutor executor) {
            for (int i = 0; i < ranges.length; i++) {
                final int index = i;
                int priority = (i == 0) ? 0 : 1;
                executor.execute(new ChunkTask(priority, () -> runWorker(index)));
            }
        }

        private void runWorker(int index) {
            try {
                if (index == 0) {
                    drainInitialResponse();
                }
                long start = ranges[index][0];
                long end = ranges[index][1];
                long len = end - start + 1L;
                if (written[index] < len && !closed && !failed) {
                    downloadRangeWithRetry(index, start, end, len);
                }
            } catch (Throwable t) {
                if (!closed) {
                    IOException io = t instanceof IOException ? (IOException) t : new IOException(t);
                    failAll(io);
                }
            } finally {
                HttpResponseHandle leftover;
                synchronized (monitor) {
                    leftover = activeHandles[index];
                    activeHandles[index] = null;
                }
                if (leftover != null) {
                    safeCancel(leftover);
                    safeClose(leftover);
                }
                releaseRef();
            }
        }

        private void drainInitialResponse() {
            HttpResponseHandle resp0;
            synchronized (monitor) {
                resp0 = activeHandles[0];
            }
            if (resp0 == null) return;
            long start = ranges[0][0];
            long len = ranges[0][1] - start + 1L;
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            try {
                InputStream in = resp0.byteStream();
                while (!closed && !failed) {
                    long curWritten;
                    synchronized (monitor) {
                        curWritten = written[0];
                    }
                    if (curWritten >= len) break;
                    int toRead = (int) Math.min(buf.length, len - curWritten);
                    int n = in.read(buf, 0, toRead);
                    if (n == -1) break;
                    if (n > 0) {
                        writeFully(channel, buf, n, start + curWritten);
                        synchronized (monitor) {
                            written[0] = curWritten + n;
                            monitor.notifyAll();
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Fall through to Range retry loop starting from start + written[0].
            } finally {
                synchronized (monitor) {
                    if (activeHandles[0] == resp0) {
                        activeHandles[0] = null;
                    }
                }
                // Send RST_STREAM / abort so we don't drain remaining bytes on HTTP/2.
                safeCancel(resp0);
                safeClose(resp0);
            }
        }

        private void downloadRangeWithRetry(int index, long start, long end, long len) throws IOException {
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            boolean lastWas429 = false;
            IOException lastErr = null;

            for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
                if (closed || failed) return;
                long curWritten;
                synchronized (monitor) {
                    curWritten = written[index];
                }
                if (curWritten >= len) return;

                if (attempt > 0) {
                    long delay = (attempt == 1) ? 150L : 400L;
                    if (!sleepQuietly(delay)) return;
                    if (closed || failed) return;
                }

                long rangeStart = start + curWritten;
                String rangeHeader = "bytes=" + rangeStart + "-" + end;
                boolean forceHttp11 = !lastWas429 && attempt < 2;
                HttpResponseHandle resp = null;
                boolean retryable = true;
                boolean completed = false;
                try {
                    resp = transport.execute(finalUrl, rangeHeader, forceHttp11);
                    synchronized (monitor) {
                        if (closed || failed) {
                            safeCancel(resp);
                            safeClose(resp);
                            resp = null;
                            return;
                        }
                        activeHandles[index] = resp;
                    }

                    int code = resp.code();
                    if (code == 200) {
                        markHostNoRange(finalUrl);
                        retryable = false;
                        throw new IOException("Server ignored Range request for chunk " + index);
                    }
                    if (code == 429) {
                        lastWas429 = true;
                        lastErr = new IOException("Chunk " + index + " rate limited (HTTP 429)");
                        continue;
                    }
                    if (code == 503) {
                        lastErr = new IOException("Chunk " + index + " unavailable (HTTP 503)");
                        continue;
                    }
                    if (code != 206) {
                        retryable = false;
                        throw new IOException("Chunk " + index + " failed with HTTP " + code);
                    }

                    String contentRange = resp.header("Content-Range");
                    if (contentRange != null && !contentRange.trim().isEmpty()) {
                        String expectedPrefix = "bytes " + rangeStart + "-";
                        if (!contentRange.trim().startsWith(expectedPrefix)) {
                            retryable = false;
                            throw new IOException("Chunk " + index + " unexpected Content-Range: " + contentRange);
                        }
                    }

                    InputStream in = resp.byteStream();
                    while (!closed && !failed) {
                        synchronized (monitor) {
                            curWritten = written[index];
                        }
                        if (curWritten >= len) {
                            completed = true;
                            return;
                        }
                        int toRead = (int) Math.min(buf.length, len - curWritten);
                        int n = in.read(buf, 0, toRead);
                        if (n == -1) break;
                        if (n > 0) {
                            writeFully(channel, buf, n, start + curWritten);
                            synchronized (monitor) {
                                written[index] = curWritten + n;
                                monitor.notifyAll();
                            }
                        }
                    }

                    synchronized (monitor) {
                        curWritten = written[index];
                    }
                    if (curWritten >= len) {
                        completed = true;
                        return;
                    }
                    lastErr = new IOException("Chunk " + index + " ended early (" + curWritten + "/" + len + ")");
                } catch (IOException io) {
                    if (!retryable) throw io;
                    lastErr = io;
                } finally {
                    if (resp != null) {
                        synchronized (monitor) {
                            if (activeHandles[index] == resp) {
                                activeHandles[index] = null;
                            }
                        }
                        if (!completed) {
                            safeCancel(resp);
                        }
                        safeClose(resp);
                    }
                }
            }

            if (lastErr != null) throw lastErr;
            throw new IOException("Chunk " + index + " failed");
        }

        private boolean sleepQuietly(long ms) {
            synchronized (monitor) {
                if (closed || failed) return false;
                try {
                    monitor.wait(ms);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                return !closed && !failed;
            }
        }

        private void failAll(IOException error) {
            HttpResponseHandle[] snapshot;
            synchronized (monitor) {
                if (firstError == null) firstError = error;
                failed = true;
                snapshot = new HttpResponseHandle[activeHandles.length];
                System.arraycopy(activeHandles, 0, snapshot, 0, activeHandles.length);
                monitor.notifyAll();
            }
            for (HttpResponseHandle h : snapshot) {
                safeCancel(h);
            }
        }

        private boolean tryAcquireRef() {
            while (true) {
                int cur = openRefs.get();
                if (cur <= 0) return false;
                if (openRefs.compareAndSet(cur, cur + 1)) return true;
            }
        }

        private void releaseRef() {
            if (openRefs.decrementAndGet() == 0) {
                safeCloseChannel(channel);
                safeCloseCloseable(raf);
                safeDelete(tmpFile);
            }
        }

        @Override
        public int available() {
            return (int) Math.max(0L, Math.min(totalBytes, Integer.MAX_VALUE));
        }

        @Override
        public int read() throws IOException {
            int n = read(singleByte, 0, 1);
            return n == -1 ? -1 : (singleByte[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (b == null) throw new NullPointerException();
            if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
            if (len == 0) return 0;

            while (true) {
                int toRead;
                long pos;
                synchronized (monitor) {
                    while (true) {
                        if (failed) {
                            throw firstError != null ? firstError : new IOException("Chunked download failed");
                        }
                        if (closed) return -1;
                        if (readPos >= totalBytes) {
                            recordCompletedStats();
                            return -1;
                        }
                        while (curChunk < ranges.length && readPos > ranges[curChunk][1]) {
                            curChunk++;
                        }
                        if (curChunk >= ranges.length) return -1;
                        long chunkAvailable = (ranges[curChunk][0] + written[curChunk]) - readPos;
                        if (chunkAvailable > 0L) {
                            toRead = (int) Math.min(len, chunkAvailable);
                            pos = readPos;
                            break;
                        }
                        try {
                            monitor.wait();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException("Interrupted waiting for image chunk", e);
                        }
                    }
                }

                if (!tryAcquireRef()) return -1;
                int n;
                try {
                    ByteBuffer dst = ByteBuffer.wrap(b, off, toRead);
                    n = channel.read(dst, pos);
                } finally {
                    releaseRef();
                }
                if (n > 0) {
                    boolean done;
                    synchronized (monitor) {
                        readPos += n;
                        done = readPos >= totalBytes;
                    }
                    if (done) recordCompletedStats();
                    return n;
                }
                if (n < 0) {
                    throw new IOException("Unexpected EOF reading chunk temp file at " + pos);
                }
            }
        }

        @Override
        public void close() {
            if (!streamClosed.compareAndSet(false, true)) return;
            HttpResponseHandle[] snapshot;
            synchronized (monitor) {
                closed = true;
                snapshot = new HttpResponseHandle[activeHandles.length];
                System.arraycopy(activeHandles, 0, snapshot, 0, activeHandles.length);
                monitor.notifyAll();
            }
            for (HttpResponseHandle h : snapshot) {
                safeCancel(h);
            }
            releaseRef();
        }
    }

    private static final class OkHttpTransport implements Transport {
        private final Class<?> builderClass;
        private final Constructor<?> cBuilder;
        private final Method mProtocols;
        private final Method mConnectionPool;
        private final Method mDispatcher;
        private final Method mConnectTimeout;
        private final Method mReadTimeout;
        private final Method mWriteTimeout;
        private final Method mFollowRedirects;
        private final Method mFollowSslRedirects;
        private final Method mRetryOnConnectionFailure;
        private final Method mBuildClient;
        private final Object http11List;

        private final Constructor<?> cPool;
        private final Method mEvictAll;
        private final Constructor<?> cDispatcher;
        private final Method mSetMaxRequests;
        private final Method mSetMaxRequestsPerHost;

        private final Constructor<?> cReqBuilder;
        private final Method mUrl;
        private final Method mReqHeader;
        private final Method mBuildReq;

        private final Method mNewCall;
        private final Method mExecute;
        private final Method mCancel;
        private final Method mCode;
        private final Method mProtocol;
        private final Method mRespHeader;
        private final Method mRespRequest;
        private final Method mReqUrl;
        private final Method mBody;
        private final Method mContentLength;
        private final Method mByteStream;
        private final Method mCloseResp;

        private final Object h2Client;
        private final Object h2Pool;
        private volatile Object chunkClient;
        private volatile Object chunkPool;

        OkHttpTransport() throws Exception {
            ClassLoader cl = OkHttpTransport.class.getClassLoader();
            Class<?> clientClass = Class.forName("okhttp3.OkHttpClient", true, cl);
            this.builderClass = Class.forName("okhttp3.OkHttpClient$Builder", true, cl);
            Class<?> poolClass = Class.forName("okhttp3.ConnectionPool", true, cl);
            Class<?> dispatcherClass = Class.forName("okhttp3.Dispatcher", true, cl);
            Class<?> protocolClass = Class.forName("okhttp3.Protocol", true, cl);
            Class<?> reqBuilderClass = Class.forName("okhttp3.Request$Builder", true, cl);
            Class<?> reqClass = Class.forName("okhttp3.Request", true, cl);
            Class<?> callClass = Class.forName("okhttp3.Call", true, cl);
            Class<?> respClass = Class.forName("okhttp3.Response", true, cl);
            Class<?> respBodyClass = Class.forName("okhttp3.ResponseBody", true, cl);

            this.cBuilder = builderClass.getConstructor();
            this.mProtocols = builderClass.getMethod("protocols", java.util.List.class);
            this.mConnectionPool = builderClass.getMethod("connectionPool", poolClass);
            this.mDispatcher = builderClass.getMethod("dispatcher", dispatcherClass);
            this.mConnectTimeout = builderClass.getMethod("connectTimeout", long.class, TimeUnit.class);
            this.mReadTimeout = builderClass.getMethod("readTimeout", long.class, TimeUnit.class);
            this.mWriteTimeout = builderClass.getMethod("writeTimeout", long.class, TimeUnit.class);
            this.mFollowRedirects = builderClass.getMethod("followRedirects", boolean.class);
            this.mFollowSslRedirects = builderClass.getMethod("followSslRedirects", boolean.class);
            this.mRetryOnConnectionFailure = builderClass.getMethod("retryOnConnectionFailure", boolean.class);
            this.mBuildClient = builderClass.getMethod("build");

            Object http11 = protocolClass.getField("HTTP_1_1").get(null);
            this.http11List = Collections.singletonList(http11);

            this.cPool = poolClass.getConstructor(int.class, long.class, TimeUnit.class);
            this.mEvictAll = poolClass.getMethod("evictAll");
            this.cDispatcher = dispatcherClass.getConstructor();
            this.mSetMaxRequests = dispatcherClass.getMethod("setMaxRequests", int.class);
            this.mSetMaxRequestsPerHost = dispatcherClass.getMethod("setMaxRequestsPerHost", int.class);

            this.cReqBuilder = reqBuilderClass.getConstructor();
            this.mUrl = reqBuilderClass.getMethod("url", String.class);
            this.mReqHeader = reqBuilderClass.getMethod("header", String.class, String.class);
            this.mBuildReq = reqBuilderClass.getMethod("build");

            this.mNewCall = clientClass.getMethod("newCall", reqClass);
            this.mExecute = callClass.getMethod("execute");
            this.mCancel = callClass.getMethod("cancel");
            this.mCode = respClass.getMethod("code");
            this.mProtocol = respClass.getMethod("protocol");
            this.mRespHeader = respClass.getMethod("header", String.class);
            this.mRespRequest = respClass.getMethod("request");
            this.mReqUrl = reqClass.getMethod("url");
            this.mBody = respClass.getMethod("body");
            this.mContentLength = respBodyClass.getMethod("contentLength");
            this.mByteStream = respBodyClass.getMethod("byteStream");
            this.mCloseResp = respClass.getMethod("close");

            // Fresh builder — intentionally NOT derived from zd.r1.k(), which forces Connection: close.
            Object pool = cPool.newInstance(20, 300L, TimeUnit.SECONDS);
            Object dispatcher = cDispatcher.newInstance();
            mSetMaxRequests.invoke(dispatcher, 128);
            mSetMaxRequestsPerHost.invoke(dispatcher, 32);
            Object builder = cBuilder.newInstance();
            mConnectionPool.invoke(builder, pool);
            mDispatcher.invoke(builder, dispatcher);
            try {
                Class<?> dnsClass = Class.forName("okhttp3.Dns", true, cl);
                Object dnsProxy = TurboLoader.createDnsProxyFor(cl);
                if (dnsProxy != null) {
                    builderClass.getMethod("dns", dnsClass).invoke(builder, dnsProxy);
                }
            } catch (Throwable ignored) {
            }
            mConnectTimeout.invoke(builder, 10L, TimeUnit.SECONDS);
            mReadTimeout.invoke(builder, 20L, TimeUnit.SECONDS);
            mWriteTimeout.invoke(builder, 15L, TimeUnit.SECONDS);
            mFollowRedirects.invoke(builder, Boolean.TRUE);
            mFollowSslRedirects.invoke(builder, Boolean.TRUE);
            mRetryOnConnectionFailure.invoke(builder, Boolean.TRUE);
            this.h2Pool = pool;
            this.h2Client = mBuildClient.invoke(builder);
        }

        private Object getChunkClient() throws Exception {
            Object client = chunkClient;
            if (client != null) return client;
            synchronized (this) {
                client = chunkClient;
                if (client != null) return client;
                Object pool = cPool.newInstance(16, 20L, TimeUnit.SECONDS);
                Object dispatcher = cDispatcher.newInstance();
                mSetMaxRequests.invoke(dispatcher, 64);
                mSetMaxRequestsPerHost.invoke(dispatcher, 32);
                Object builder = cBuilder.newInstance();
                mProtocols.invoke(builder, http11List);
                mConnectionPool.invoke(builder, pool);
                mDispatcher.invoke(builder, dispatcher);
                mConnectTimeout.invoke(builder, 10L, TimeUnit.SECONDS);
                mReadTimeout.invoke(builder, 25L, TimeUnit.SECONDS);
                mWriteTimeout.invoke(builder, 15L, TimeUnit.SECONDS);
                mFollowRedirects.invoke(builder, Boolean.TRUE);
                mFollowSslRedirects.invoke(builder, Boolean.TRUE);
                mRetryOnConnectionFailure.invoke(builder, Boolean.TRUE);
                client = mBuildClient.invoke(builder);
                this.chunkPool = pool;
                this.chunkClient = client;
                return client;
            }
        }

        void evictIdle() {
            try {
                if (h2Pool != null) mEvictAll.invoke(h2Pool);
            } catch (Throwable ignored) {
            }
            try {
                Object cp = chunkPool;
                if (cp != null) mEvictAll.invoke(cp);
            } catch (Throwable ignored) {
            }
        }

        String fetchText(String url, String authorization, int maxBytes) {
            Object resp = null;
            try {
                Object rb = cReqBuilder.newInstance();
                mUrl.invoke(rb, url);
                String host = extractHost(url);
                if (host != null && (host.contains("redd.it") || host.contains("redditmedia"))) {
                    mReqHeader.invoke(rb, "User-Agent", "Mozilla/5.0");
                    mReqHeader.invoke(rb, "Referer", "https://www.reddit.com/");
                } else {
                    mReqHeader.invoke(rb, "User-Agent", "Joey");
                }
                if (authorization != null && !authorization.isEmpty()) {
                    mReqHeader.invoke(rb, "Authorization", authorization);
                }
                Object req = mBuildReq.invoke(rb);
                Object call = mNewCall.invoke(h2Client, req);
                resp = mExecute.invoke(call);
                int code = (Integer) mCode.invoke(resp);
                if (code / 100 != 2) {
                    return null;
                }
                Object body = mBody.invoke(resp);
                if (body == null) return "";
                InputStream in = (InputStream) mByteStream.invoke(body);
                if (in == null) return "";
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int limit = maxBytes > 0 ? maxBytes : (2 * 1024 * 1024);
                try {
                    while ((n = in.read(buf)) > 0 && out.size() < limit) {
                        out.write(buf, 0, Math.min(n, limit - out.size()));
                    }
                } finally {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
                return out.toString("UTF-8");
            } catch (Throwable ignored) {
                return null;
            } finally {
                if (resp != null) {
                    try {
                        mCloseResp.invoke(resp);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        @Override
        public HttpResponseHandle execute(String url, String rangeHeader, boolean forceHttp11)
                throws IOException {
            try {
                Object client = forceHttp11 ? getChunkClient() : h2Client;
                Object rb = cReqBuilder.newInstance();
                mUrl.invoke(rb, url);
                String host = extractHost(url);
                if (host != null && (host.contains("redd.it") || host.contains("redditmedia"))) {
                    mReqHeader.invoke(rb, "User-Agent", "Mozilla/5.0");
                    mReqHeader.invoke(rb, "Referer", "https://www.reddit.com/");
                } else {
                    mReqHeader.invoke(rb, "User-Agent", "Joey");
                }
                mReqHeader.invoke(rb, "Accept-Encoding", "identity");
                if (rangeHeader != null) {
                    mReqHeader.invoke(rb, "Range", rangeHeader);
                }
                Object req = mBuildReq.invoke(rb);
                Object call = mNewCall.invoke(client, req);
                Object resp = mExecute.invoke(call);
                return new OkHttpResponseHandle(call, resp);
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof IOException) throw (IOException) cause;
                if (cause instanceof IllegalArgumentException) throw (IllegalArgumentException) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                throw new IOException(cause != null ? cause : ite);
            } catch (RuntimeException re) {
                throw re;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        private final class OkHttpResponseHandle implements HttpResponseHandle {
            private final Object call;
            private final Object resp;
            private final Object body;
            private final int code;
            private final String protocol;
            private final String finalUrl;
            private final long contentLength;

            OkHttpResponseHandle(Object call, Object resp) throws Exception {
                this.call = call;
                this.resp = resp;
                this.code = (Integer) mCode.invoke(resp);
                Object proto = mProtocol.invoke(resp);
                this.protocol = proto != null ? proto.toString() : null;
                Object req = mRespRequest.invoke(resp);
                Object httpUrl = req != null ? mReqUrl.invoke(req) : null;
                this.finalUrl = httpUrl != null ? httpUrl.toString() : null;
                this.body = mBody.invoke(resp);
                this.contentLength = body != null ? (Long) mContentLength.invoke(body) : -1L;
            }

            @Override
            public int code() {
                return code;
            }

            @Override
            public String finalUrl() {
                return finalUrl;
            }

            @Override
            public long contentLength() {
                return contentLength;
            }

            @Override
            public String header(String name) {
                try {
                    return (String) mRespHeader.invoke(resp, name);
                } catch (Throwable ignored) {
                    return null;
                }
            }

            @Override
            public String protocol() {
                return protocol;
            }

            @Override
            public InputStream byteStream() {
                try {
                    return body != null ? (InputStream) mByteStream.invoke(body) : new ByteArrayInputStream(new byte[0]);
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            }

            @Override
            public void cancel() {
                try {
                    mCancel.invoke(call);
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void close() {
                try {
                    mCloseResp.invoke(resp);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
