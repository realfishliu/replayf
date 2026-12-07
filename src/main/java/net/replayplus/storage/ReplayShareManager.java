package net.replayplus.storage;

import net.replayplus.play.ReplayTimeline;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles sharing .rplus replays via system clipboard (with embedded REC_METADATA)
 * and securely downloading + validating shared .rplus links over HTTPS.
 */
public final class ReplayShareManager {
    public enum ImportStatus {
        IDLE,
        DOWNLOADING,
        VALIDATING,
        AWAITING_CONFIRM,
        DONE,
        FAILED,
        CANCELLED
    }

    public static final class PendingImportPreview {
        public final Path tempFile;
        public final Path finalPath;
        public final ReplayMetadata metadata;
        public final String sourceHost;
        public final long fileSizeBytes;

        public PendingImportPreview(Path tempFile, Path finalPath, ReplayMetadata metadata,
                                    String sourceHost, long fileSizeBytes) {
            this.tempFile = tempFile;
            this.finalPath = finalPath;
            this.metadata = metadata;
            this.sourceHost = sourceHost != null ? sourceHost : "";
            this.fileSizeBytes = Math.max(0L, fileSizeBytes);
        }
    }

    public static final long MAX_DOWNLOAD_BYTES = 100L * 1024L * 1024L; // 100 MB compressed cap
    private static final int MAX_REDIRECTS = 5;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;

    private static final Pattern GDRIVE_FILE_D = Pattern.compile("^/file/d/([A-Za-z0-9_-]{10,})(?:/.*)?$");
    private static final Pattern GDRIVE_QUERY_ID = Pattern.compile("(?:^|&)id=([A-Za-z0-9_-]{10,})(?:&|$)");

    private static volatile ImportStatus status = ImportStatus.IDLE;
    private static volatile float progress = 0f;
    private static volatile String detail = "";
    private static volatile String errorMessage = null;
    private static volatile ReplayMetadata importedResult = null;
    private static volatile PendingImportPreview pendingPreview = null;
    private static volatile boolean cancelRequested = false;

    private ReplayShareManager() {}

    public static PendingImportPreview getPendingPreview() {
        return pendingPreview;
    }

    public static ImportStatus getStatus() {
        return status;
    }

    public static float getProgress() {
        return progress;
    }

    public static String getDetail() {
        return detail != null ? detail : "";
    }

    public static String getErrorMessage() {
        return errorMessage;
    }

    public static ReplayMetadata getImportedResult() {
        return importedResult;
    }

    public static boolean isBusy() {
        return status == ImportStatus.DOWNLOADING || status == ImportStatus.VALIDATING;
    }

    public static void resetState() {
        if (isBusy()) return;
        cleanupPendingPreviewTemp();
        status = ImportStatus.IDLE;
        progress = 0f;
        detail = "";
        errorMessage = null;
        importedResult = null;
        pendingPreview = null;
        cancelRequested = false;
    }

    private static void cleanupPendingPreviewTemp() {
        PendingImportPreview p = pendingPreview;
        pendingPreview = null;
        if (p != null && p.tempFile != null) {
            try { Files.deleteIfExists(p.tempFile); } catch (Throwable ignored) {}
        }
    }

    public static ReplayMetadata confirmPendingImport() {
        PendingImportPreview p = pendingPreview;
        pendingPreview = null;
        if (p == null) {
            status = ImportStatus.FAILED;
            errorMessage = "No pending import to confirm.";
            return null;
        }
        try {
            ReplayMetadata committed = commitPendingImport(p);
            importedResult = committed;
            progress = 1.0f;
            detail = "Import complete.";
            status = ImportStatus.DONE;
            return committed;
        } catch (Throwable t) {
            try { Files.deleteIfExists(p.tempFile); } catch (Throwable ignored) {}
            status = ImportStatus.FAILED;
            errorMessage = t.getMessage() != null ? t.getMessage() : "Failed to save imported replay.";
            return null;
        }
    }

    public static void cancelPendingImport() {
        cleanupPendingPreviewTemp();
        if (!isBusy()) {
            status = ImportStatus.IDLE;
            progress = 0f;
            detail = "";
            errorMessage = null;
        }
    }

    public static void requestCancel() {
        cancelRequested = true;
        if (isBusy()) {
            detail = "Cancelling...";
        }
    }

    /**
     * Packages the latest ReplayMetadata inside a clean shareable .rplus copy under
     * {@code .minecraft/replayplus/.share/} and puts it on the OS file clipboard (CF_HDROP on Windows)
     * so pasting in Discord / Explorer attaches the actual .rplus file directly.
     */
    public static String copyReplayFileToClipboard(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) {
            return "No replay selected.";
        }
        String safeName = sanitizeSafeFileName(meta.fileName);
        if (safeName.isEmpty()) {
            return "Invalid replay filename.";
        }
        Path srcPath = ReplayStorage.getReplayPath(meta.fileName);
        if (!Files.exists(srcPath)) {
            return "Replay file not found on disk.";
        }

        try {
            Path shareDir = ReplayStorage.getReplayDir().resolve(".share");
            Files.createDirectories(shareDir);
            cleanupDirectory(shareDir, safeName);
            Path sharePath = shareDir.resolve(safeName);

            ReplayMetadata shareMeta = ReplayStorage.sanitizeMetadataCopy(meta);
            shareMeta.pinned = false;
            boolean ok = ReplayStorage.writeBundledReplay(srcPath, sharePath, shareMeta);
            if (!ok) {
                Files.copy(srcPath, sharePath, StandardCopyOption.REPLACE_EXISTING);
            }

            if (!setSystemClipboardFile(sharePath.toFile())) {
                return "System clipboard busy or unavailable.";
            }
            return null;
        } catch (Throwable t) {
            return t.getMessage() != null ? t.getMessage() : "Clipboard copy failed.";
        }
    }

    public static boolean setSystemClipboardFile(File file) {
        if (file == null || !file.exists()) return false;
        Transferable t = new FileListTransferable(Collections.singletonList(file));
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
                cb.setContents(t, null);
                return true;
            } catch (IllegalStateException busy) {
                try { Thread.sleep(25L); } catch (InterruptedException ignored) {}
            } catch (Throwable err) {
                return false;
            }
        }
        return false;
    }

    public static void cleanupShareCache() {
        try {
            Path shareDir = ReplayStorage.getReplayDir().resolve(".share");
            if (Files.isDirectory(shareDir)) {
                cleanupDirectory(shareDir, null);
            }
        } catch (Throwable ignored) {}
    }

    private static void cleanupDirectory(Path dir, String keepName) {
        try (java.util.stream.Stream<Path> list = Files.list(dir)) {
            list.forEach(p -> {
                if (keepName == null || !p.getFileName().toString().equals(keepName)) {
                    try { Files.deleteIfExists(p); } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    public static void startImportAsync(final String rawUrl) {
        if (isBusy()) return;
        cleanupPendingPreviewTemp();
        cancelRequested = false;
        status = ImportStatus.DOWNLOADING;
        progress = 0f;
        detail = "Validating link...";
        errorMessage = null;
        importedResult = null;

        Thread worker = new Thread(() -> {
            try {
                PendingImportPreview preview = prepareImportSync(rawUrl);
                if (cancelRequested) {
                    if (preview != null && preview.tempFile != null) {
                        try { Files.deleteIfExists(preview.tempFile); } catch (Throwable ignored) {}
                    }
                    status = ImportStatus.CANCELLED;
                    detail = "Cancelled.";
                } else {
                    pendingPreview = preview;
                    progress = 1.0f;
                    detail = "Ready for confirmation.";
                    status = ImportStatus.AWAITING_CONFIRM;
                }
            } catch (Throwable t) {
                if (cancelRequested) {
                    status = ImportStatus.CANCELLED;
                    detail = "Cancelled.";
                } else {
                    status = ImportStatus.FAILED;
                    errorMessage = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    detail = "Import failed.";
                }
            }
        }, "ReplayPlus-LinkImport");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Validates URL safety (HTTPS-only + Anti-SSRF), downloads to temp with strict byte limits,
     * validates GZIP & .rplus headers/records via ReplayTimeline, extracts bundled metadata, and saves locally.
     */
    public static ReplayMetadata downloadAndImportSync(String rawUrl) throws IOException {
        PendingImportPreview preview = prepareImportSync(rawUrl);
        return commitPendingImport(preview);
    }

    public static PendingImportPreview prepareImportSync(String rawUrl) throws IOException {
        String normalized = normalizeShareUrl(rawUrl);
        URL targetUrl = new URL(normalized);
        validateUrlSafety(targetUrl);

        Path replayDir = ReplayStorage.getReplayDir();
        Files.createDirectories(replayDir);
        Path tmpFile = replayDir.resolve(".import_" + System.nanoTime() + ".tmp");
        boolean committed = false;

        try {
            detail = "Connecting securely...";
            HttpURLConnection conn = openSafeConnection(targetUrl);
            try {
                long contentLen = conn.getContentLengthLong();
                if (contentLen > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("File exceeds maximum allowed size (100 MB).");
                }
                detail = "Downloading replay...";

                long downloaded = 0L;
                byte[] headerCheck = new byte[2];
                int headerRead = 0;

                try (InputStream in = new BufferedInputStream(conn.getInputStream(), 16384);
                     OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmpFile), 16384)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (cancelRequested) {
                            throw new IOException("Download cancelled.");
                        }
                        if (n == 0) continue;

                        if (headerRead < 2) {
                            int copy = Math.min(n, 2 - headerRead);
                            System.arraycopy(buf, 0, headerCheck, headerRead, copy);
                            headerRead += copy;
                            if (headerRead == 2) {
                                boolean isGzip = (headerCheck[0] & 0xFF) == 0x1F && (headerCheck[1] & 0xFF) == 0x8B;
                                boolean isZip = headerCheck[0] == 'P' && headerCheck[1] == 'K';
                                if (!isGzip && !isZip) {
                                    throw new IOException("Link did not return a valid .rplus file (expected GZIP or segmented archive).");
                                }
                            }
                        }

                        downloaded += n;
                        if (downloaded > MAX_DOWNLOAD_BYTES) {
                            throw new IOException("Download exceeded 100 MB size limit.");
                        }
                        out.write(buf, 0, n);
                        if (contentLen > 0L) {
                            progress = Math.min(0.9f, (float) downloaded / (float) contentLen * 0.9f);
                            detail = String.format(Locale.US, "Downloading %.1f / %.1f MB",
                                    downloaded / 1048576.0, contentLen / 1048576.0);
                        } else {
                            detail = String.format(Locale.US, "Downloading %.1f MB", downloaded / 1048576.0);
                        }
                    }
                }
                if (downloaded < 16L || headerRead < 2) {
                    throw new IOException("Downloaded file is too small to be a valid replay.");
                }
            } finally {
                conn.disconnect();
            }

            if (cancelRequested) {
                throw new IOException("Import cancelled.");
            }

            status = ImportStatus.VALIDATING;
            progress = 0.94f;
            detail = "Validating .rplus safety & records...";

            ReplayMetadata importedMeta;
            try (ReplayTimeline tl = ReplayTimeline.load(tmpFile)) {
                if (tl.packets.isEmpty() || tl.frames.isEmpty()) {
                    throw new IOException("Replay contains no playable packets or frames.");
                }

                String shortHash = shortSha256Hex(normalized + "_" + System.currentTimeMillis());
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
                String localFile = "shared_" + stamp + "_" + shortHash + ".rplus";
                Path finalPath = ReplayStorage.getReplayPath(localFile);
                long sizeBytes = Files.size(tmpFile);

                importedMeta = ReplayStorage.parseBundledMetadata(
                        tl.bundledMetadataJson, localFile, sizeBytes, tl);
                if (tl.bundledMetadataJson == null || tl.bundledMetadataJson.trim().isEmpty()) {
                    String fallbackTitle = inferFallbackTitleFromUrl(targetUrl);
                    if (!fallbackTitle.isEmpty()) {
                        importedMeta.title = fallbackTitle;
                    }
                }

                String host = targetUrl.getHost() != null ? targetUrl.getHost().toLowerCase(Locale.ROOT) : "";
                PendingImportPreview preview = new PendingImportPreview(tmpFile, finalPath, importedMeta, host, sizeBytes);
                committed = true;
                return preview;
            }
        } finally {
            if (!committed) {
                try { Files.deleteIfExists(tmpFile); } catch (Throwable ignored) {}
            }
        }
    }

    private static ReplayMetadata commitPendingImport(PendingImportPreview preview) throws IOException {
        if (preview == null || preview.tempFile == null || preview.finalPath == null || !Files.exists(preview.tempFile)) {
            throw new IOException("Temporary import file is missing.");
        }
        try {
            Files.move(preview.tempFile, preview.finalPath, StandardCopyOption.REPLACE_EXISTING);
            ReplayStorage.saveMetadata(preview.metadata);
            ReplayStorage.enforceStorageLimit();
            return preview.metadata;
        } finally {
            try { Files.deleteIfExists(preview.tempFile); } catch (Throwable ignored) {}
        }
    }

    public static String normalizeShareUrl(String rawUrl) throws IOException {
        if (rawUrl == null) {
            throw new IOException("Please enter a replay link.");
        }
        String s = rawUrl.trim();
        if (s.startsWith("<") && s.endsWith(">") && s.length() > 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty() || s.length() > 2048) {
            throw new IOException("Invalid link length.");
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 32 || c == 127) {
                throw new IOException("Link contains invalid whitespace or control characters.");
            }
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            throw new IOException("Insecure http:// links are blocked. Only https:// links are allowed.");
        }
        if (!lower.startsWith("https://")) {
            throw new IOException("Only https:// links are supported.");
        }

        URL parsed = new URL("https://" + s.substring(8));
        if (parsed.getUserInfo() != null && !parsed.getUserInfo().isEmpty()) {
            throw new IOException("Links containing embedded credentials are blocked.");
        }

        String host = parsed.getHost() != null ? parsed.getHost().toLowerCase(Locale.ROOT) : "";
        String path = parsed.getPath() != null ? parsed.getPath() : "";
        String query = parsed.getQuery();

        if ("www.dropbox.com".equals(host) || "dropbox.com".equals(host)) {
            if (query == null || query.isEmpty()) {
                return "https://" + host + path + "?dl=1";
            }
            if (query.matches("(^|.*&)dl=0(&.*|$)")) {
                String fixedQ = query.replaceAll("(^|&)dl=0(&|$)", "$1dl=1$2");
                return "https://" + host + path + "?" + fixedQ;
            }
            if (!query.matches("(^|.*&)dl=1(&.*|$)")) {
                return "https://" + host + path + "?" + query + "&dl=1";
            }
        } else if ("drive.google.com".equals(host)) {
            Matcher m = GDRIVE_FILE_D.matcher(path);
            if (m.matches()) {
                return "https://drive.google.com/uc?export=download&id=" + m.group(1);
            }
            if ("/open".equals(path) && query != null) {
                Matcher qm = GDRIVE_QUERY_ID.matcher(query);
                if (qm.find()) {
                    return "https://drive.google.com/uc?export=download&id=" + qm.group(1);
                }
            }
        } else if ("github.com".equals(host) && path.contains("/blob/")) {
            if (query == null || !query.contains("raw=1")) {
                return "https://" + host + path + (query == null || query.isEmpty() ? "?raw=1" : "?" + query + "&raw=1");
            }
        }
        return parsed.toExternalForm();
    }

    public static void validateUrlSafety(URL url) throws IOException {
        resolveAndValidateAddress(url);
    }

    static InetAddress resolveAndValidateAddress(URL url) throws IOException {
        if (url == null) {
            throw new IOException("Invalid URL.");
        }
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("Only https:// links are allowed.");
        }
        int port = url.getPort();
        if (port != -1 && port != 443) {
            throw new IOException("Non-standard HTTPS ports are blocked for security.");
        }
        if (url.getUserInfo() != null && !url.getUserInfo().isEmpty()) {
            throw new IOException("Embedded URL credentials are blocked.");
        }
        String host = url.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("Missing host in URL.");
        }
        String lowerHost = host.trim().toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost) || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")) {
            throw new IOException("Local/internal hostnames are blocked for security.");
        }

        InetAddress[] addrs = InetAddress.getAllByName(host);
        if (addrs == null || addrs.length == 0) {
            throw new IOException("Could not resolve host: " + host);
        }
        InetAddress chosen = null;
        for (InetAddress addr : addrs) {
            if (isBlockedAddress(addr)) {
                throw new IOException("Private, loopback, or internal IP addresses are blocked for security.");
            }
            if (chosen == null) {
                chosen = addr;
            }
        }
        if (chosen == null) {
            throw new IOException("Could not resolve a safe IP for host: " + host);
        }
        return chosen;
    }

    static boolean isBlockedAddress(InetAddress addr) {
        if (addr == null) return true;
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] b = addr.getAddress();
        if (addr instanceof Inet4Address && b.length == 4) {
            return isBlockedIpv4Bytes(b[0] & 0xFF, b[1] & 0xFF, b[2] & 0xFF, b[3] & 0xFF);
        } else if (addr instanceof Inet6Address && b.length == 16) {
            int b0 = b[0] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return true; // fc00::/7 Unique local
            // Check IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d)
            boolean allZeroPrefix = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) {
                    allZeroPrefix = false;
                    break;
                }
            }
            if (allZeroPrefix && ((b[10] == (byte) 0xFF && b[11] == (byte) 0xFF) || (b[10] == 0 && b[11] == 0))) {
                return isBlockedIpv4Bytes(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
            }
        }
        return false;
    }

    private static boolean isBlockedIpv4Bytes(int b0, int b1, int b2, int b3) {
        if (b0 == 0 || b0 == 10 || b0 == 127) return true;
        if (b0 == 100 && (b1 >= 64 && b1 <= 127)) return true; // RFC 6598 CGNAT
        if (b0 == 169 && b1 == 254) return true; // Link-local
        if (b0 == 172 && (b1 >= 16 && b1 <= 31)) return true;
        if (b0 == 192 && b1 == 168) return true;
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return true;
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true; // Benchmark net
        if (b0 >= 224) return true; // Multicast + reserved
        return false;
    }

    private static HttpURLConnection openSafeConnection(URL initialUrl) throws IOException {
        URL cur = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            InetAddress pinnedAddr = resolveAndValidateAddress(cur);
            HttpURLConnection conn = (HttpURLConnection) cur.openConnection();
            if (conn instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                https.setSSLSocketFactory(new PinnedSSLSocketFactory(
                        https.getSSLSocketFactory(), cur.getHost(), pinnedAddr));
            }
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "ReplayF-Mod/1.0 (Minecraft-1.8.9)");
            conn.setRequestProperty("Accept", "application/octet-stream, application/gzip, */*");

            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new IOException("Empty redirect location (HTTP " + code + ").");
                }
                if (hop == MAX_REDIRECTS) {
                    throw new IOException("Too many HTTP redirects.");
                }
                URL next = new URL(cur, loc.trim());
                if (!"https".equalsIgnoreCase(next.getProtocol())) {
                    throw new IOException("Redirect to insecure protocol blocked.");
                }
                cur = next;
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("Download failed with HTTP " + code);
            }
            return conn;
        }
        throw new IOException("Too many redirects.");
    }

    static final class PinnedSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String expectedHost;
        private final InetAddress pinnedAddr;

        PinnedSSLSocketFactory(SSLSocketFactory delegate, String expectedHost, InetAddress pinnedAddr) {
            this.delegate = delegate != null ? delegate : (SSLSocketFactory) SSLSocketFactory.getDefault();
            this.expectedHost = expectedHost;
            this.pinnedAddr = pinnedAddr;
        }

        private Socket connectPinned(int port, InetAddress localAddr, int localPort) throws IOException {
            Socket plain = new Socket(Proxy.NO_PROXY);
            if (localAddr != null) {
                plain.bind(new InetSocketAddress(localAddr, localPort));
            }
            plain.connect(new InetSocketAddress(pinnedAddr, port), CONNECT_TIMEOUT_MS);
            return delegate.createSocket(plain, expectedHost, port, true);
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() {
            return new Socket(Proxy.NO_PROXY) {
                @Override
                public void connect(SocketAddress endpoint, int timeout) throws IOException {
                    int port = 443;
                    if (endpoint instanceof InetSocketAddress) {
                        port = ((InetSocketAddress) endpoint).getPort();
                    }
                    super.connect(new InetSocketAddress(pinnedAddr, port), timeout);
                }
            };
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return delegate.createSocket(s, expectedHost, port, autoClose);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return connectPinned(port, null, 0);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return connectPinned(port, localHost, localPort);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return connectPinned(port, null, 0);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return connectPinned(port, localAddress, localPort);
        }
    }

    private static String inferFallbackTitleFromUrl(URL url) {
        if (url == null || url.getPath() == null) return "";
        String p = url.getPath();
        int slash = p.lastIndexOf('/');
        String seg = slash >= 0 ? p.substring(slash + 1) : p;
        seg = seg.replaceAll("\\.rplus$", "").replace('_', ' ').trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < seg.length() && sb.length() < 64; i++) {
            char c = seg.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == ' ' || c == '-' || c == '.') {
                sb.append(c);
            }
        }
        String res = sb.toString().trim();
        return res.isEmpty() || "uc".equalsIgnoreCase(res) ? "" : res;
    }

    private static String sanitizeSafeFileName(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String leaf = new File(raw).getName();
        StringBuilder sb = new StringBuilder(leaf.length());
        for (int i = 0; i < leaf.length() && sb.length() < 96; i++) {
            char c = leaf.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        String out = sb.toString();
        if (out.isEmpty() || ".".equals(out) || "..".equals(out)) return "";
        return out.endsWith(".rplus") ? out : (out + ".rplus");
    }

    private static String shortSha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return String.format(Locale.US, "%02x%02x%02x", d[0] & 0xFF, d[1] & 0xFF, d[2] & 0xFF);
        } catch (Throwable t) {
            return Long.toHexString(System.nanoTime() & 0xFFFFFFL);
        }
    }

    private static final class FileListTransferable implements Transferable {
        private final List<File> files;

        FileListTransferable(List<File> files) {
            this.files = files;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[]{ DataFlavor.javaFileListFlavor };
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor) {
            return DataFlavor.javaFileListFlavor.equals(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) {
                throw new UnsupportedFlavorException(flavor);
            }
            return files;
        }
    }
}
