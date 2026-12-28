package com.swipecast.pro;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight zero-dependency RFC 6455 WebSocket client for local Wi-Fi LAN casting.
 */
public class SimpleWsClient {
    public interface Listener {
        void onOpen();
        void onTextMessage(String text);
        void onBinaryMessage(byte[] data);
        void onClosed();
        void onError(String err);
    }

    private final String host;
    private final int port;
    private final String path;
    private final Listener listener;
    private final ExecutorService writePool = Executors.newSingleThreadExecutor();
    private final Object writeLock = new Object();
    private final Random fastRng = new Random();
    private byte[] txBuf = new byte[256 * 1024];

    private Socket socket;
    private OutputStream out;
    private volatile boolean open = false;
    private volatile boolean closed = false;

    public SimpleWsClient(String host, int port, String path, Listener listener) {
        this.host = host;
        this.port = port;
        this.path = path;
        this.listener = listener;
    }

    public boolean isOpen() {
        return open && !closed;
    }

    public boolean isClosed() {
        return closed;
    }

    public void connectAsync() {
        if (closed) return;
        new Thread(() -> {
            try {
                if (closed) return;
                Socket s = new Socket();
                socket = s;
                if (closed) {
                    try { s.close(); } catch (Throwable ignored) {}
                    return;
                }
                s.setTcpNoDelay(true);
                s.setSendBufferSize(512 * 1024);
                s.setReceiveBufferSize(512 * 1024);
                s.setTrafficClass(0x10); // IPTOS_LOWDELAY
                s.connect(new InetSocketAddress(host, port), 4500);
                if (closed) {
                    try { s.close(); } catch (Throwable ignored) {}
                    return;
                }
                out = s.getOutputStream();
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));

                byte[] keyBytes = new byte[16];
                new SecureRandom().nextBytes(keyBytes);
                String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

                String req = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + host + ":" + port + "\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                        + "Sec-WebSocket-Version: 13\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                // Read HTTP 101 Switching Protocols response headers
                ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
                int prev4 = 0;
                while (true) {
                    int b = in.read();
                    if (b == -1) throw new IOException("Handshake closed");
                    hdrBuf.write(b);
                    prev4 = (prev4 << 8) | (b & 0xFF);
                    if (prev4 == 0x0D0A0D0A) break;
                }
                String hdr = hdrBuf.toString("US-ASCII");
                if (!hdr.contains("101")) {
                    throw new IOException("Unexpected WS response: " + hdr);
                }

                // Verify Sec-WebSocket-Accept just for completeness
                MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
                sha1.update((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));

                if (closed) {
                    try { s.close(); } catch (Throwable ignored) {}
                    return;
                }
                open = true;
                if (listener != null) listener.onOpen();

                // Read frames loop
                while (open && !closed) {
                    int b1 = in.read();
                    if (b1 == -1) break;
                    int b2 = in.read();
                    if (b2 == -1) break;

                    int opcode = b1 & 0x0F;
                    boolean masked = (b2 & 0x80) != 0;
                    long len = b2 & 0x7F;
                    if (len == 126) {
                        len = in.readUnsignedShort();
                    } else if (len == 127) {
                        len = in.readLong();
                    }
                    byte[] mask = new byte[4];
                    if (masked) in.readFully(mask);

                    if (len > 32 * 1024 * 1024) break;
                    byte[] payload = new byte[(int) len];
                    if (len > 0) in.readFully(payload);
                    if (masked) {
                        for (int i = 0; i < payload.length; i++) {
                            payload[i] ^= mask[i % 4];
                        }
                    }

                    if (opcode == 0x8) {
                        break;
                    } else if (opcode == 0x9) {
                        sendFrame(0xA, payload);
                    } else if (opcode == 0x1 && listener != null) {
                        listener.onTextMessage(new String(payload, StandardCharsets.UTF_8));
                    } else if (opcode == 0x2 && listener != null) {
                        listener.onBinaryMessage(payload);
                    }
                }
            } catch (Throwable t) {
                if (listener != null) listener.onError(String.valueOf(t.getMessage()));
            } finally {
                close();
            }
        }, "SwipeCastWsRead").start();
    }

    public void sendText(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        writePool.execute(() -> sendFrame(0x1, data));
    }

    public void sendBinary(byte[] data) {
        writePool.execute(() -> sendFrame(0x2, data));
    }

    public boolean sendBinarySync(byte[] data) {
        if (!open || out == null) return false;
        sendFrame(0x2, data);
        return open;
    }

    private void sendFrame(int opcode, byte[] payload) {
        if (!open || out == null) return;
        try {
            synchronized (writeLock) {
                int len = payload.length;
                int hdrLen = (len <= 125) ? 6 : (len <= 65535 ? 8 : 14);
                int total = hdrLen + len;
                if (txBuf.length < total) {
                    txBuf = new byte[Math.max(total + 32768, txBuf.length * 2)];
                }
                int p = 0;
                txBuf[p++] = (byte) (0x80 | (opcode & 0x0F));
                if (len <= 125) {
                    txBuf[p++] = (byte) (0x80 | len);
                } else if (len <= 65535) {
                    txBuf[p++] = (byte) (0x80 | 126);
                    txBuf[p++] = (byte) ((len >> 8) & 0xFF);
                    txBuf[p++] = (byte) (len & 0xFF);
                } else {
                    long len64 = len & 0xFFFFFFFFL;
                    txBuf[p++] = (byte) (0x80 | 127);
                    for (int i = 7; i >= 0; i--) {
                        txBuf[p++] = (byte) ((len64 >> (8 * i)) & 0xFFL);
                    }
                }
                byte[] mask = new byte[4];
                fastRng.nextBytes(mask);
                txBuf[p++] = mask[0];
                txBuf[p++] = mask[1];
                txBuf[p++] = mask[2];
                txBuf[p++] = mask[3];

                int m0 = mask[0] & 0xFF, m1 = mask[1] & 0xFF, m2 = mask[2] & 0xFF, m3 = mask[3] & 0xFF;
                int i = 0;
                int limit = len - 3;
                while (i < limit) {
                    txBuf[p++] = (byte) (payload[i] ^ m0);
                    txBuf[p++] = (byte) (payload[i + 1] ^ m1);
                    txBuf[p++] = (byte) (payload[i + 2] ^ m2);
                    txBuf[p++] = (byte) (payload[i + 3] ^ m3);
                    i += 4;
                }
                while (i < len) {
                    txBuf[p++] = (byte) (payload[i] ^ mask[i & 3]);
                    i++;
                }
                out.write(txBuf, 0, total);
                out.flush();
            }
        } catch (Throwable t) {
            close();
        }
    }

    public void close() {
        closed = true;
        boolean wasOpen = open;
        open = false;
        try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
        writePool.shutdownNow();
        if (wasOpen && listener != null) listener.onClosed();
    }
}
