package com.swipecast.pro;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phone-hosted Zero-Installation Bridge for controlling ANY Windows 10/11 PC
 * over Mobile Hotspot or Wi-Fi without installing any software on the PC.
 *
 * - Port 8787 (HTTP): Serves 1-click connect page, SwipeCastQuick.cmd, in-memory /ps agent, & /dl/ files
 * - Port 8788 (TCP JSON-lines): Persistent low-latency reverse link (PC connects OUT to phone -> no PC firewall block)
 */
public class ZeroInstallHost {
    public static final int HTTP_PORT = 8787;
    public static final int CTRL_PORT = 8788;

    public interface Listener {
        void onPcConnected(String pcHost);
        void onPcDisconnected();
        void onAck(String kind);
        void onPong(long sentAtMs);
        void onPcScreenFrame(byte[] jpeg);
        void onPcAnnounced(String ip, int port, String host, String mac);
    }

    private static class SharedFile {
        final Uri uri;
        final String name;
        final long size;

        SharedFile(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    private final Context ctx;
    private final Listener listener;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ExecutorService sendPool = Executors.newSingleThreadExecutor();
    private final Map<String, SharedFile> sharedFiles = new ConcurrentHashMap<>();

    private volatile boolean alive = false;
    private volatile int activeHttpPort = HTTP_PORT;
    private ServerSocket httpServer;
    private ServerSocket ctrlServer;
    private volatile Socket activePcSock;
    private volatile OutputStream activePcOut;
    private volatile String connectedPcName = "";
    private final Object moveLock = new Object();
    private int pendingMoveDx = 0, pendingMoveDy = 0;
    private boolean moveScheduled = false;

    public ZeroInstallHost(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public boolean hasClient() {
        return activePcSock != null && activePcOut != null && !activePcSock.isClosed();
    }

    public String getConnectedPcName() {
        return connectedPcName;
    }

    public int getActiveHttpPort() {
        return activeHttpPort;
    }

    public synchronized void start() {
        if (alive) {
            ensureStarted();
            return;
        }
        alive = true;
        pool.execute(this::runHttpLoop);
        pool.execute(this::runCtrlLoop);
    }

    public synchronized void ensureStarted() {
        if (!alive) {
            start();
            return;
        }
        if (httpServer == null || httpServer.isClosed()) {
            pool.execute(this::runHttpLoop);
        }
        if (ctrlServer == null || ctrlServer.isClosed()) {
            pool.execute(this::runCtrlLoop);
        }
    }

    public synchronized void stop() {
        alive = false;
        disconnectClient();
        try { if (httpServer != null) httpServer.close(); } catch (Throwable ignored) {}
        try { if (ctrlServer != null) ctrlServer.close(); } catch (Throwable ignored) {}
        pool.shutdownNow();
        sendPool.shutdownNow();
    }

    public void disconnectClient() {
        Socket s = activePcSock;
        activePcSock = null;
        activePcOut = null;
        boolean had = !connectedPcName.isEmpty();
        connectedPcName = "";
        try { if (s != null) s.close(); } catch (Throwable ignored) {}
        if (had && listener != null) listener.onPcDisconnected();
    }

    public void sendMouseMove(int dx, int dy) {
        if (!hasClient() || (dx == 0 && dy == 0)) return;
        boolean needSchedule;
        synchronized (moveLock) {
            pendingMoveDx += dx;
            pendingMoveDy += dy;
            needSchedule = !moveScheduled;
            moveScheduled = true;
        }
        if (needSchedule) {
            sendPool.execute(() -> {
                int sx, sy;
                synchronized (moveLock) {
                    sx = pendingMoveDx;
                    sy = pendingMoveDy;
                    pendingMoveDx = 0;
                    pendingMoveDy = 0;
                    moveScheduled = false;
                }
                if (sx == 0 && sy == 0) return;
                OutputStream os = activePcOut;
                if (os == null) return;
                try {
                    String s = "{\"kind\":\"mouse\",\"action\":\"move\",\"dx\":" + sx + ",\"dy\":" + sy + "}\n";
                    os.write(s.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (Throwable t) {
                    disconnectClient();
                }
            });
        }
    }

    public void sendCommand(JSONObject obj) {
        if (!hasClient()) return;
        final byte[] line = (obj.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        sendPool.execute(() -> {
            OutputStream os = activePcOut;
            if (os == null) return;
            try {
                os.write(line);
                os.flush();
            } catch (Throwable t) {
                disconnectClient();
            }
        });
    }

    public boolean sendFileUri(Uri uri, String name, long size) {
        if (!hasClient()) return false;
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        sharedFiles.put(token, new SharedFile(uri, name, size));
        String hostIp = getPreferredDisplayIp();
        if (hostIp.isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "download_file");
            obj.put("url", "http://" + hostIp + ":" + HTTP_PORT + "/dl/" + token);
            obj.put("filename", name);
            obj.put("size", size);
            sendCommand(obj);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Return local private IPv4 addresses sorted with Mobile Hotspot interfaces first,
     * excluding cellular/carrier (rmnet/ccmni) and VPN/tunnel (tun/tap/wg) interfaces.
     */
    public static List<String> getLocalIpv4Addresses() {
        List<String> hotspotFirst = new ArrayList<>();
        List<String> gatewayDotOne = new ArrayList<>();
        List<String> others = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) {
                for (NetworkInterface nif : Collections.list(ifaces)) {
                    if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint()) continue;
                    String ifName = nif.getName().toLowerCase();
                    if (ifName.contains("rmnet") || ifName.contains("ccmni") || ifName.contains("pdp")
                            || ifName.contains("wwan") || ifName.contains("v4-") || ifName.contains("clat")
                            || ifName.contains("tun") || ifName.contains("tap") || ifName.contains("ppp")
                            || ifName.contains("wg") || ifName.contains("dummy") || ifName.contains("sit")
                            || ifName.contains("ip6tnl") || ifName.equals("lo")) {
                        continue;
                    }
                    for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            String ip = addr.getHostAddress();
                            if (ip == null) continue;
                            boolean isRfc1918 = ip.startsWith("192.168.") || ip.startsWith("10.");
                            if (!isRfc1918 && ip.startsWith("172.")) {
                                try {
                                    int second = Integer.parseInt(ip.split("\\.")[1]);
                                    if (second >= 16 && second <= 31) isRfc1918 = true;
                                } catch (Throwable ignored) {}
                            }
                            if (!isRfc1918) continue;

                            if (ip.startsWith("192.168.43.") || ip.startsWith("192.168.42.")
                                    || ip.startsWith("192.168.44.") || ip.startsWith("172.20.10.")
                                    || ifName.contains("ap") || ifName.contains("swlan")
                                    || ifName.contains("softap") || ifName.contains("tether")
                                    || ifName.contains("rndis") || ifName.startsWith("wlan1")
                                    || ifName.startsWith("wlan2")) {
                                if (!hotspotFirst.contains(ip)) hotspotFirst.add(ip);
                            } else if (ip.endsWith(".1")) {
                                if (!gatewayDotOne.contains(ip)) gatewayDotOne.add(ip);
                            } else {
                                if (!others.contains(ip)) others.add(ip);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        List<String> merged = new ArrayList<>(hotspotFirst);
        for (String ip : gatewayDotOne) if (!merged.contains(ip)) merged.add(ip);
        for (String ip : others) if (!merged.contains(ip)) merged.add(ip);
        return merged;
    }

    public static String getPreferredDisplayIp() {
        List<String> ips = getLocalIpv4Addresses();
        return ips.isEmpty() ? "" : ips.get(0);
    }

    private void runCtrlLoop() {
        try {
            ServerSocket srv = new ServerSocket();
            srv.setReuseAddress(true);
            srv.bind(new InetSocketAddress(CTRL_PORT));
            ctrlServer = srv;
            while (alive) {
                final Socket client = ctrlServer.accept();
                pool.execute(() -> handlePcControlClient(client));
            }
        } catch (Throwable ignored) {}
    }

    private void handlePcControlClient(Socket client) {
        try {
            client.setTcpNoDelay(true);
            client.setKeepAlive(true);
            disconnectClient();
            activePcSock = client;
            activePcOut = new BufferedOutputStream(client.getOutputStream(), 8192);
            connectedPcName = client.getInetAddress().getHostAddress();
            if (listener != null) listener.onPcConnected(connectedPcName);

            BufferedReader br = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while (alive && (line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    JSONObject m = new JSONObject(line);
                    String type = m.optString("type");
                    if ("hello".equals(type)) {
                        String host = m.optString("host", "").trim();
                        if (!host.isEmpty()) {
                            connectedPcName = host;
                            if (listener != null) listener.onPcConnected(connectedPcName);
                        }
                    } else if ("pong".equals(type)) {
                        long t = m.optLong("t", 0L);
                        if (t > 0L && listener != null) listener.onPong(t);
                    } else if ("ack".equals(type)) {
                        if (listener != null) listener.onAck(m.optString("kind", "ok"));
                    } else if ("pc_frame".equals(type)) {
                        String b64 = m.optString("data", "");
                        if (!b64.isEmpty() && listener != null) {
                            byte[] jpg = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                            if (jpg.length > 0) listener.onPcScreenFrame(jpg);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
        } finally {
            if (activePcSock == client) {
                disconnectClient();
            } else {
                try { client.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void runHttpLoop() {
        int[] candidates = new int[]{HTTP_PORT, 8789, 8797, 8799};
        for (int port : candidates) {
            try {
                ServerSocket srv = new ServerSocket();
                srv.setReuseAddress(true);
                srv.bind(new InetSocketAddress(port));
                activeHttpPort = port;
                httpServer = srv;
                while (alive) {
                    final Socket client = httpServer.accept();
                    pool.execute(() -> handleHttpClient(client));
                }
                return;
            } catch (Throwable ignored) {}
        }
    }

    private void handleHttpClient(Socket sock) {
        try (Socket s = sock) {
            s.setTcpNoDelay(true);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
            String reqLine = br.readLine();
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            String path = parts.length >= 2 ? parts[1] : "/";

            String hostHdr = "";
            String hdr;
            while ((hdr = br.readLine()) != null && !hdr.isEmpty()) {
                int colon = hdr.indexOf(':');
                if (colon > 0 && hdr.substring(0, colon).trim().equalsIgnoreCase("Host")) {
                    hostHdr = hdr.substring(colon + 1).trim();
                }
            }

            String hostIp = hostHdr;
            int idx = hostIp.indexOf(':');
            if (idx > 0) hostIp = hostIp.substring(0, idx);
            if (hostIp.isEmpty() || "localhost".equalsIgnoreCase(hostIp)) {
                hostIp = getPreferredDisplayIp();
                if (hostIp.isEmpty()) hostIp = "192.168.43.1";
            }

            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);

            if (path.startsWith("/favicon.ico")) {
                writeHttpText(out, "204 No Content", "text/plain", "");
                return;
            }

            if (path.startsWith("/dl/")) {
                String token = path.substring(4);
                int q = token.indexOf('?');
                if (q >= 0) token = token.substring(0, q);
                SharedFile sf = sharedFiles.remove(token);
                if (sf == null) {
                    writeHttpText(out, "404 Not Found", "text/plain", "Expired or unknown file token");
                } else {
                    streamUriToSocket(out, sf);
                }
                return;
            }

            if (path.startsWith("/SwipeCastPro_Setup.exe")) {
                streamAssetToSocket(out, "SwipeCastPro_Setup.exe", "application/octet-stream");
                return;
            }

            if (path.startsWith("/pc-announce")) {
                String pcIp = sock.getInetAddress() != null ? sock.getInetAddress().getHostAddress() : "";
                int pcPort = 8899;
                String pcHost = "PC";
                String pcMac = "";
                int qIdx = path.indexOf('?');
                if (qIdx >= 0 && qIdx + 1 < path.length()) {
                    String qs = path.substring(qIdx + 1);
                    for (String kv : qs.split("&")) {
                        int eq = kv.indexOf('=');
                        if (eq <= 0) continue;
                        String k = kv.substring(0, eq);
                        String v = URLDecoder.decode(kv.substring(eq + 1), "UTF-8");
                        if ("ip".equals(k) && !v.isEmpty()) pcIp = v;
                        else if ("port".equals(k)) {
                            try { pcPort = Integer.parseInt(v); } catch (Throwable ignored) {}
                        } else if ("host".equals(k) && !v.isEmpty()) pcHost = v;
                        else if ("mac".equals(k)) pcMac = v;
                    }
                }
                if (listener != null && pcIp != null && !pcIp.isEmpty()) {
                    listener.onPcAnnounced(pcIp, pcPort, pcHost, pcMac);
                }
                writeHttpText(out, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}");
                return;
            }

            if (path.startsWith("/SwipeCastPro_PC.zip")) {
                streamAssetToSocket(out, "SwipeCastPro_PC.zip", "application/zip");
                return;
            }

            if (path.startsWith("/Install_SwipeCastPro.bat")) {
                String bat = "@echo off\r\n"
                        + "title SwipeCast Pro - 1-Click PC Installer\r\n"
                        + "color 0B\r\n"
                        + "echo Downloading SwipeCast Pro + OmniPad Pro from Phone (" + hostIp + ")...\r\n"
                        + "set \"DEST=%LOCALAPPDATA%\\SwipeCastPro\"\r\n"
                        + "if not exist \"%DEST%\" mkdir \"%DEST%\"\r\n"
                        + "powershell -NoProfile -ExecutionPolicy Bypass -Command \""
                        + "$url='http://" + hostIp + ":" + activeHttpPort + "/SwipeCastPro_PC.zip'; "
                        + "$zip=Join-Path $env:TEMP 'SwipeCastPro_PC.zip'; "
                        + "Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing; "
                        + "Expand-Archive -Path $zip -DestinationPath $env:DEST -Force\"\r\n"
                        + "if exist \"%DEST%\\Setup_Here.bat\" (\r\n"
                        + "    call \"%DEST%\\Setup_Here.bat\"\r\n"
                        + ") else (\r\n"
                        + "    echo Download/extract failed! Make sure SwipeCast Pro app is open on phone.\r\n"
                        + "    pause\r\n"
                        + ")\r\n";
                byte[] body = bat.getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/octet-stream\r\n"
                        + "Content-Disposition: attachment; filename=\"Install_SwipeCastPro.bat\"\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
                out.write(body);
                out.flush();
                return;
            }

            if (path.startsWith("/pc-install") || path.startsWith("/pc-setup")) {
                writeHttpText(out, "200 OK", "text/html; charset=utf-8", buildPcInstallHtml(hostIp));
                return;
            }

            if (path.startsWith("/ps")) {
                writeHttpText(out, "200 OK", "text/plain; charset=utf-8", buildPowerShellAgent(hostIp));
                return;
            }

            if (path.startsWith("/SwipeCastQuick.cmd")) {
                String cmd = "@echo off\r\n"
                        + "title SwipeCast Pro — Zero-Install Bridge\r\n"
                        + "color 0B\r\n"
                        + "echo.\r\n"
                        + "echo  Connecting to your Phone (" + hostIp + ") without installing anything...\r\n"
                        + "echo  Keep this small window open while controlling this PC. Close it anytime to stop.\r\n"
                        + "echo.\r\n"
                        + "powershell -NoProfile -ExecutionPolicy Bypass -Command \"try { iex (New-Object Net.WebClient).DownloadString('http://" + hostIp + ":" + activeHttpPort + "/ps') } catch { Write-Host $_; pause }\"\r\n";
                byte[] body = cmd.getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/octet-stream\r\n"
                        + "Content-Disposition: attachment; filename=\"SwipeCastQuick.cmd\"\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
                out.write(body);
                out.flush();
                return;
            }

            writeHttpText(out, "200 OK", "text/html; charset=utf-8", buildLandingHtml(hostIp, activeHttpPort));
        } catch (Throwable ignored) {}
    }

    private void streamAssetToSocket(OutputStream out, String assetName, String ctype) throws IOException {
        try (InputStream is = new BufferedInputStream(ctx.getAssets().open(assetName), 65536)) {
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            byte[] data = baos.toByteArray();
            String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: " + ctype + "\r\n"
                    + "Content-Disposition: attachment; filename=\"" + assetName + "\"\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
        }
    }

    private void streamUriToSocket(OutputStream out, SharedFile sf) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 200 OK\r\n");
        hdr.append("Content-Type: application/octet-stream\r\n");
        if (sf.size > 0) {
            hdr.append("Content-Length: ").append(sf.size).append("\r\n");
        }
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));

        try (InputStream is = new BufferedInputStream(cr.openInputStream(sf.uri), 262144)) {
            byte[] buf = new byte[262144];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private static void writeHttpText(OutputStream out, String status, String ctype, String bodyStr) throws IOException {
        byte[] body = bodyStr.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String buildPcInstallHtml(String hostIp) {
        return "<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>Install SwipeCast Pro + OmniPad Pro on PC</title>"
                + "<style>body{margin:0;min-height:100vh;background:radial-gradient(ellipse at 25% 15%,rgba(217,119,6,.24),transparent 52%),radial-gradient(ellipse at 85% 80%,rgba(56,189,248,.16),transparent 55%),#0c0d12;color:#f1f5f9;font-family:Segoe UI,system-ui,sans-serif;display:grid;place-items:center;padding:24px}"
                + ".card{max-width:540px;width:100%;background:rgba(24,26,35,.90);border:1px solid rgba(255,255,255,.16);border-radius:24px;padding:30px;box-shadow:0 24px 70px rgba(0,0,0,.68)}"
                + ".badge{display:inline-block;padding:6px 14px;border-radius:999px;background:rgba(16,185,129,.15);border:1px solid rgba(110,231,183,.35);color:#6ee7b7;font-size:.82rem;font-weight:700;margin-bottom:12px}"
                + "h1{margin:0 0 8px;font-size:1.55rem;color:#f8fafc}p{color:#94a3b8;line-height:1.55;margin:0 0 18px}"
                + ".btn{display:block;text-align:center;text-decoration:none;padding:15px 18px;border-radius:999px;font-weight:700;font-size:1rem;margin-bottom:12px;color:#fff;border:1px solid rgba(255,255,255,.26)}"
                + ".btn-g{background:linear-gradient(135deg,#f59e0b,#d97706);box-shadow:0 10px 28px rgba(245,158,11,.35)}.btn-b{background:linear-gradient(135deg,#2563eb,#06b6d4)}.btn-p{background:rgba(255,255,255,.07)}"
                + ".steps{background:rgba(12,14,20,.85);border:1px solid rgba(255,255,255,.10);border-radius:14px;padding:14px;font-size:.86rem;color:#cbd5e1;line-height:1.65;margin-top:12px}</style></head><body><div class='card'>"
                + "<div class='badge'>⚡ Auto-Downloading 1-Click Installer...</div>"
                + "<h1>💻 Install SwipeCast Pro on This PC</h1>"
                + "<p>Serving directly from your phone (<b>" + hostIp + "</b>). <b>SwipeCastPro_Setup.exe</b> is starting automatically — just click <b>Open file</b> in your browser!</p>"
                + "<a id='autoDl' class='btn btn-g' href='/SwipeCastPro_Setup.exe' download='SwipeCastPro_Setup.exe'>🚀 Download &amp; Install SwipeCast Pro (.exe)</a>"
                + "<a class='btn btn-b' href='/SwipeCastPro_PC.zip'>📦 Portable ZIP Fallback (SwipeCastPro_PC.zip)</a>"
                + "<a class='btn btn-p' href='/Install_SwipeCastPro.bat'>⚡ Script Installer (.bat Fallback)</a>"
                + "<div class='steps'><b>Super Easy (3 Steps Only):</b><br>"
                + "1. Browser mein download complete hote hi <b>Open file</b> click karein (no ZIP extract!).<br>"
                + "2. Installer automatic Desktop par <b>SwipeCast Pro</b> app &amp; shortcuts bana kar app start kar dega.<br>"
                + "3. Next time sirf Desktop par <b>SwipeCast Pro</b> double-click karein — apne aap connect ho jayega!</div>"
                + "</div><script>setTimeout(function(){try{document.getElementById('autoDl').click();}catch(e){}},350);</script></body></html>";
    }

    private static String buildLandingHtml(String hostIp, int port) {
        String oneLiner = "powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command \"iex (New-Object Net.WebClient).DownloadString('http://" + hostIp + ":" + port + "/ps')\"";
        return "<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>SwipeCast PC Install &amp; Connect</title>"
                + "<style>body{margin:0;min-height:100vh;background:radial-gradient(circle at top,#0f2347,#050811 70%);color:#e2e8f0;font-family:Segoe UI,system-ui,sans-serif;display:grid;place-items:center;padding:24px}"
                + ".card{max-width:520px;width:100%;background:rgba(13,20,38,.94);border:1px solid #2563eb;border-radius:20px;padding:28px;box-shadow:0 24px 60px rgba(0,0,0,.6)}"
                + "h1{margin:0 0 8px;font-size:1.55rem;color:#f8fafc}p{color:#94a3b8;line-height:1.5;margin:0 0 20px}"
                + ".btn{display:block;text-align:center;text-decoration:none;padding:15px 18px;border-radius:12px;font-weight:700;font-size:1rem;margin-bottom:12px;color:#fff;cursor:pointer;border:none;width:100%}"
                + ".btn-g{background:linear-gradient(135deg,#059669,#10b981)}.btn-b{background:linear-gradient(135deg,#2563eb,#06b6d4)}.btn-o{background:linear-gradient(135deg,#0ea5e9,#6366f1)}"
                + ".code{background:#060b16;border:1px solid #1e293b;border-radius:10px;padding:12px;font-family:Consolas,monospace;font-size:.8rem;color:#6ee7b7;word-break:break-all;margin-top:10px}"
                + ".note{font-size:.82rem;color:#94a3b8;margin-top:14px}</style></head><body><div class='card'>"
                + "<h1>⚡ SwipeCast Pro — PC Setup &amp; Connect</h1>"
                + "<p>Connected to Phone <b>" + hostIp + "</b>. Install full SwipeCast Pro + OmniPad Pro on this PC, or use instant Zero-Install mode.</p>"
                + "<a class='btn btn-o' href='/SwipeCastPro_Setup.exe' download='SwipeCastPro_Setup.exe'>🚀 1-Click Auto Installer (SwipeCastPro_Setup.exe)</a>"
                + "<a class='btn btn-g' href='/pc-install'>💻 Open Auto-Install Page (SwipeCast + OmniPad)</a>"
                + "<a class='btn btn-b' href='/SwipeCastQuick.cmd'>⚡ Quick Zero-Install Connect (No Setup)</a>"
                + "<div class='code' id='c'>" + oneLiner.replace("\"", "&quot;") + "</div>"
                + "<div class='note' id='st'>Tip for Instant Command: Press <b>Win + R</b> &rarr; Paste (<b>Ctrl + V</b>) &rarr; Press <b>Enter</b>!</div>"
                + "</div><script>function cp(){navigator.clipboard.writeText(" + JSONObject.quote(oneLiner) + ");document.getElementById('st').innerHTML='✅ Copied! Press <b>Win + R</b>, paste (Ctrl+V), and press Enter!';}</script></body></html>";
    }

    /**
     * Pure in-memory Windows 10/11 PowerShell 5.1 + C# receiver agent.
     * Requires zero installation, zero admin rights, and opens zero inbound ports.
     */
    public static String buildPowerShellAgent(String hostIp) {
        return "$ErrorActionPreference='SilentlyContinue'\n"
                + "$cs = @\"\n"
                + "using System;\n"
                + "using System.Runtime.InteropServices;\n"
                + "public static class SwipeNative {\n"
                + "  [StructLayout(LayoutKind.Sequential)]\n"
                + "  public struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }\n"
                + "  [StructLayout(LayoutKind.Sequential)]\n"
                + "  public struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }\n"
                + "  [StructLayout(LayoutKind.Explicit)]\n"
                + "  public struct INPUTUNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }\n"
                + "  [StructLayout(LayoutKind.Sequential)]\n"
                + "  public struct INPUT { public uint type; public INPUTUNION U; }\n"
                + "  [DllImport(\"user32.dll\")] public static extern uint SendInput(uint n, INPUT[] p, int cb);\n"
                + "  [DllImport(\"user32.dll\")] public static extern void mouse_event(uint f, int dx, int dy, int d, IntPtr e);\n"
                + "  [DllImport(\"user32.dll\")] public static extern void keybd_event(byte vk, byte s, uint f, IntPtr e);\n"
                + "  [DllImport(\"user32.dll\")] public static extern bool LockWorkStation();\n"
                + "  [DllImport(\"user32.dll\")] public static extern IntPtr SendMessageW(IntPtr h, uint m, IntPtr w, IntPtr l);\n"
                + "  [DllImport(\"kernel32.dll\")] public static extern uint SetThreadExecutionState(uint es);\n"
                + "  [DllImport(\"powrprof.dll\")] public static extern bool SetSuspendState(bool hib, bool force, bool dis);\n"
                + "  public static void Vk(byte k) { keybd_event(k,0,0,IntPtr.Zero); keybd_event(k,0,2,IntPtr.Zero); }\n"
                + "  public static void Combo(params byte[] ks) {\n"
                + "    foreach (var k in ks) keybd_event(k,0,0,IntPtr.Zero);\n"
                + "    for (int i=ks.Length-1;i>=0;i--) keybd_event(ks[i],0,2,IntPtr.Zero);\n"
                + "  }\n"
                + "  public static void TypeText(string txt) {\n"
                + "    if (string.IsNullOrEmpty(txt)) return;\n"
                + "    var list = new System.Collections.Generic.List<INPUT>();\n"
                + "    foreach (char ch in txt) {\n"
                + "      if (ch == '\\n') { Vk(0x0D); continue; }\n"
                + "      if (ch == '\\t') { Vk(0x09); continue; }\n"
                + "      if (ch == '\\r') continue;\n"
                + "      var d = new INPUT { type = 1 }; d.U.ki = new KEYBDINPUT { wScan = (ushort)ch, dwFlags = 4 };\n"
                + "      var u = new INPUT { type = 1 }; u.U.ki = new KEYBDINPUT { wScan = (ushort)ch, dwFlags = 6 };\n"
                + "      list.Add(d); list.Add(u);\n"
                + "    }\n"
                + "    if (list.Count > 0) SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(INPUT)));\n"
                + "  }\n"
                + "}\n"
                + "\"@\n"
                + "Add-Type -TypeDefinition $cs -Language CSharp\n"
                + "Add-Type -AssemblyName System.Drawing,System.Windows.Forms\n"
                + "$dlDir = Join-Path $env:USERPROFILE 'Downloads\\SwipeCast'\n"
                + "New-Item -ItemType Directory -Force -Path $dlDir | Out-Null\n"
                + "while ($true) {\n"
                + "  try {\n"
                + "    $tcp = New-Object System.Net.Sockets.TcpClient\n"
                + "    $tcp.NoDelay = $true\n"
                + "    $tcp.Connect('" + hostIp + "', " + CTRL_PORT + ")\n"
                + "    $st = $tcp.GetStream()\n"
                + "    $enc = New-Object System.Text.UTF8Encoding($false)\n"
                + "    $rd = New-Object System.IO.StreamReader($st, $enc)\n"
                + "    $wr = New-Object System.IO.StreamWriter($st, $enc)\n"
                + "    $wr.AutoFlush = $true\n"
                + "    $wr.WriteLine((@{type='hello';host=$env:COMPUTERNAME} | ConvertTo-Json -Compress))\n"
                + "    Write-Host \"Connected to phone at " + hostIp + "!\" -ForegroundColor Green\n"
                + "    $pcScreenOn = $false; $pcScreenHd = $false; $nextFrameAt = [DateTime]::UtcNow\n"
                + "    while ($tcp.Connected) {\n"
                + "      $didWork = $false\n"
                + "      while ($st.DataAvailable) {\n"
                + "        $line = $rd.ReadLine()\n"
                + "        if ($null -eq $line) { break }\n"
                + "        $didWork = $true\n"
                + "        if (-not $line) { continue }\n"
                + "        $m = $line | ConvertFrom-Json\n"
                + "        switch ($m.kind) {\n"
                + "          'ping' { $wr.WriteLine((@{type='pong';t=$m.t} | ConvertTo-Json -Compress)) }\n"
                + "          'pc_screen' { $pcScreenOn = [bool]$m.enabled; $pcScreenHd = [bool]$m.hd }\n"
                + "          'mouse' {\n"
                + "            switch ($m.action) {\n"
                + "              'move' { [SwipeNative]::mouse_event(1, [int]$m.dx, [int]$m.dy, 0, [IntPtr]::Zero) }\n"
                + "              'abs_move' {\n"
                + "                $vs = [System.Windows.Forms.SystemInformation]::VirtualScreen\n"
                + "                $ax = [int]($vs.Left + ([double]$m.nx * $vs.Width)); $ay = [int]($vs.Top + ([double]$m.ny * $vs.Height))\n"
                + "                [System.Windows.Forms.Cursor]::Position = New-Object System.Drawing.Point($ax, $ay)\n"
                + "              }\n"
                + "              'abs_click' {\n"
                + "                $vs = [System.Windows.Forms.SystemInformation]::VirtualScreen\n"
                + "                $ax = [int]($vs.Left + ([double]$m.nx * $vs.Width)); $ay = [int]($vs.Top + ([double]$m.ny * $vs.Height))\n"
                + "                [System.Windows.Forms.Cursor]::Position = New-Object System.Drawing.Point($ax, $ay)\n"
                + "                [SwipeNative]::mouse_event(6, 0, 0, 0, [IntPtr]::Zero)\n"
                + "              }\n"
                + "              'abs_right_click' {\n"
                + "                $vs = [System.Windows.Forms.SystemInformation]::VirtualScreen\n"
                + "                $ax = [int]($vs.Left + ([double]$m.nx * $vs.Width)); $ay = [int]($vs.Top + ([double]$m.ny * $vs.Height))\n"
                + "                [System.Windows.Forms.Cursor]::Position = New-Object System.Drawing.Point($ax, $ay)\n"
                + "                [SwipeNative]::mouse_event(24, 0, 0, 0, [IntPtr]::Zero)\n"
                + "              }\n"
                + "              'left_click' { [SwipeNative]::mouse_event(6, 0, 0, 0, [IntPtr]::Zero) }\n"
                + "              'left_down' { [SwipeNative]::mouse_event(2, 0, 0, 0, [IntPtr]::Zero) }\n"
                + "              'left_up' { [SwipeNative]::mouse_event(4, 0, 0, 0, [IntPtr]::Zero) }\n"
                + "              'right_click' { [SwipeNative]::mouse_event(24, 0, 0, 0, [IntPtr]::Zero) }\n"
                + "              'middle_click' { [SwipeNative]::mouse_event(96, 0, 0, 0, [IntPtr]::Zero) }\n"
                + "              'double_click' { [SwipeNative]::mouse_event(6,0,0,0,[IntPtr]::Zero); [SwipeNative]::mouse_event(6,0,0,0,[IntPtr]::Zero) }\n"
                + "              'scroll' {\n"
                + "                if ($m.delta) { [SwipeNative]::mouse_event(0x0800, 0, 0, [int]$m.delta, [IntPtr]::Zero) }\n"
                + "                if ($m.hdelta) { [SwipeNative]::mouse_event(0x1000, 0, 0, [int]$m.hdelta, [IntPtr]::Zero) }\n"
                + "              }\n"
                + "              'zoom' { [SwipeNative]::keybd_event(0x11,0,0,[IntPtr]::Zero); [SwipeNative]::mouse_event(0x0800,0,0,[int]$m.delta,[IntPtr]::Zero); [SwipeNative]::keybd_event(0x11,0,2,[IntPtr]::Zero) }\n"
                + "              'back' { [SwipeNative]::Combo(0x12, 0x25) }\n"
                + "              'forward' { [SwipeNative]::Combo(0x12, 0x27) }\n"
                + "              'task_view' { [SwipeNative]::Combo(0x5B, 0x09) }\n"
                + "              'show_desktop' { [SwipeNative]::Combo(0x5B, 0x44) }\n"
                + "              'desktop_prev' { [SwipeNative]::Combo(0x11, 0x5B, 0x25) }\n"
                + "              'desktop_next' { [SwipeNative]::Combo(0x11, 0x5B, 0x27) }\n"
                + "            }\n"
                + "          }\n"
                + "          'keyboard' {\n"
                + "            if ($m.text) { [SwipeNative]::TypeText([string]$m.text) }\n"
                + "            switch ($m.combo) {\n"
                + "              'ctrl_c' { [SwipeNative]::Combo(0x11,0x43) } 'ctrl_v' { [SwipeNative]::Combo(0x11,0x56) }\n"
                + "              'ctrl_x' { [SwipeNative]::Combo(0x11,0x58) } 'ctrl_z' { [SwipeNative]::Combo(0x11,0x5A) }\n"
                + "              'ctrl_a' { [SwipeNative]::Combo(0x11,0x41) } 'alt_tab' { [SwipeNative]::Combo(0x12,0x09) }\n"
                + "            }\n"
                + "            $vkMap = @{enter=0x0D;backspace=0x08;delete=0x2E;escape=0x1B;esc=0x1B;tab=0x09;space=0x20;up=0x26;down=0x28;left=0x25;right=0x27;win=0x5B}\n"
                + "            if ($m.key -and $vkMap.ContainsKey($m.key)) { [SwipeNative]::Vk([byte]$vkMap[$m.key]) }\n"
                + "          }\n"
                + "          'text' {\n"
                + "            Set-Clipboard -Value ([string]$m.text)\n"
                + "            $wr.WriteLine((@{type='ack';kind='text'} | ConvertTo-Json -Compress))\n"
                + "          }\n"
                + "          'download_file' {\n"
                + "            $fn = Split-Path ([string]$m.filename) -Leaf\n"
                + "            if (-not $fn) { $fn = 'file.bin' }\n"
                + "            $dst = Join-Path $dlDir ((Get-Date -Format 'HHmmss_') + $fn)\n"
                + "            (New-Object System.Net.WebClient).DownloadFile([string]$m.url, $dst)\n"
                + "            $wr.WriteLine((@{type='ack';kind='file'} | ConvertTo-Json -Compress))\n"
                + "          }\n"
                + "          'pc_control' {\n"
                + "            switch ($m.command) {\n"
                + "              'wake' { [SwipeNative]::SetThreadExecutionState(3); [SwipeNative]::mouse_event(1,2,0,0,[IntPtr]::Zero); [SwipeNative]::mouse_event(1,-2,0,0,[IntPtr]::Zero) }\n"
                + "              'screen_off' { [SwipeNative]::SendMessageW([IntPtr]0xFFFF, 0x0112, [IntPtr]0xF170, [IntPtr]2) }\n"
                + "              'lock' { [SwipeNative]::LockWorkStation() }\n"
                + "              'sleep' { [SwipeNative]::SetThreadExecutionState(0x80000000); [SwipeNative]::SetSuspendState($false,$false,$false) }\n"
                + "              'shutdown' { shutdown /s /t 5 }\n"
                + "              'restart' { shutdown /r /t 5 }\n"
                + "              'cancel_shutdown' { shutdown /a }\n"
                + "              'vol_up' { [SwipeNative]::Vk(0xAF) } 'vol_down' { [SwipeNative]::Vk(0xAE) }\n"
                + "              'vol_mute' { [SwipeNative]::Vk(0xAD) } 'media_play_pause' { [SwipeNative]::Vk(0xB3) }\n"
                + "            }\n"
                + "          }\n"
                + "        }\n"
                + "      }\n"
                + "      if ($tcp.Client.Poll(0, [System.Net.Sockets.SelectMode]::SelectRead) -and $tcp.Client.Available -eq 0 -and -not $st.DataAvailable) { break }\n"
                + "      if ($pcScreenOn -and ([DateTime]::UtcNow -ge $nextFrameAt)) {\n"
                + "        $nextFrameAt = [DateTime]::UtcNow.AddMilliseconds(50)\n"
                + "        $vs = [System.Windows.Forms.SystemInformation]::VirtualScreen\n"
                + "        $bmp = New-Object System.Drawing.Bitmap($vs.Width, $vs.Height)\n"
                + "        $g = [System.Drawing.Graphics]::FromImage($bmp)\n"
                + "        $g.CopyFromScreen($vs.Left, $vs.Top, 0, 0, $bmp.Size)\n"
                + "        $cp = [System.Windows.Forms.Cursor]::Position\n"
                + "        $cx = $cp.X - $vs.Left; $cy = $cp.Y - $vs.Top\n"
                + "        $pts = [System.Drawing.Point[]]@((New-Object System.Drawing.Point($cx,$cy)),(New-Object System.Drawing.Point($cx,($cy+20))),(New-Object System.Drawing.Point(($cx+5),($cy+15))),(New-Object System.Drawing.Point(($cx+13),($cy+14))))\n"
                + "        $g.FillPolygon([System.Drawing.Brushes]::White, $pts); $g.DrawPolygon([System.Drawing.Pens]::Black, $pts)\n"
                + "        $maxW = if ($pcScreenHd) { 1280 } else { 960 }\n"
                + "        if ($bmp.Width -gt $maxW) {\n"
                + "          $nw = $maxW; $nh = [int]($bmp.Height * ($maxW / $bmp.Width))\n"
                + "          $sb = New-Object System.Drawing.Bitmap($nw, $nh)\n"
                + "          $sg = [System.Drawing.Graphics]::FromImage($sb)\n"
                + "          $sg.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::Bilinear\n"
                + "          $sg.DrawImage($bmp, 0, 0, $nw, $nh)\n"
                + "          $sg.Dispose(); $g.Dispose(); $bmp.Dispose(); $bmp = $sb\n"
                + "        } else { $g.Dispose() }\n"
                + "        $ms = New-Object System.IO.MemoryStream\n"
                + "        $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Jpeg); $bmp.Dispose()\n"
                + "        $b64 = [Convert]::ToBase64String($ms.ToArray()); $ms.Dispose()\n"
                + "        $wr.WriteLine((@{type='pc_frame';data=$b64} | ConvertTo-Json -Compress))\n"
                + "      } elseif (-not $didWork) { Start-Sleep -Milliseconds 12 }\n"
                + "    }\n"
                + "  } catch { Start-Sleep -Milliseconds 1500 }\n"
                + "  finally { if ($tcp) { $tcp.Close() } }\n"
                + "}\n";
    }
}
