package com.metehan.kitapseslendirici.tts;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Küçük, bağımlılıksız bir WebSocket istemcisi (RFC 6455).
 * Edge TTS sunucusu özel başlıklar (Origin vb.) istediği için kendimiz yazıyoruz.
 * Sunucudan gelen sıkıştırılmış mesajları (permessage-deflate) açabilir; biz sıkıştırmadan göndeririz.
 */
public final class MiniWebSocket implements AutoCloseable {

    /** El sıkışma 101 dışında bir kodla reddedilirse fırlatılır (ör. 403). */
    public static final class HandshakeException extends IOException {
        public final int status;
        public final Map<String, String> headers;
        HandshakeException(int status, Map<String, String> headers, String line) {
            super("WebSocket el sıkışması reddedildi: " + line);
            this.status = status;
            this.headers = headers;
        }
    }

    public static final class Message {
        public final boolean binary;
        public final byte[] data;
        Message(boolean binary, byte[] data) { this.binary = binary; this.data = data; }
        public String text() { return new String(data, StandardCharsets.UTF_8); }
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();
    private boolean deflate = false;
    private boolean serverNoContextTakeover = false;
    private Inflater inflater;
    private boolean closed = false;

    private MiniWebSocket(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new java.io.BufferedInputStream(socket.getInputStream(), 65536);
        this.out = socket.getOutputStream();
    }

    public static MiniWebSocket connect(String host, int port, boolean tls, String pathAndQuery,
                                        Map<String, String> extraHeaders, int timeoutMs,
                                        boolean offerDeflate) throws IOException {
        Socket s;
        if (tls) {
            Socket plain = new Socket();
            plain.connect(new InetSocketAddress(host, port), timeoutMs);
            plain.setSoTimeout(timeoutMs);
            // Düz soketi TLS ile sarmalıyoruz; host adı verildiği için SNI de gönderilir.
            SSLSocket wrapped = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(plain, host, port, true);
            // Sertifikadaki adın sunucu adıyla eşleştiğini TLS katmanı denetlesin (Android 7+ ve masaüstü Java)
            SSLParameters p = wrapped.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            wrapped.setSSLParameters(p);
            wrapped.startHandshake();
            // Android'de ek olarak sistemin ad doğrulayıcısıyla da kontrol et
            // (masaüstü Java'nın varsayılan doğrulayıcısı her zaman "hayır" der, orada atlanır)
            if ("Dalvik".equals(System.getProperty("java.vm.name"))
                    && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, wrapped.getSession())) {
                wrapped.close();
                throw new IOException("Sunucu sertifikası " + host + " ile eşleşmiyor");
            }
            s = wrapped;
        } else {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), timeoutMs);
        }
        s.setSoTimeout(timeoutMs);
        MiniWebSocket ws = new MiniWebSocket(s);
        try {
            ws.handshake(host, port, tls, pathAndQuery, extraHeaders, offerDeflate);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
        return ws;
    }

    private void handshake(String host, int port, boolean tls, String path, Map<String, String> extra,
                           boolean offerDeflate) throws IOException {
        byte[] keyBytes = new byte[16];
        random.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        boolean defaultPort = (tls && port == 443) || (!tls && port == 80);
        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append(defaultPort ? "" : ":" + port).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        if (offerDeflate) req.append("Sec-WebSocket-Extensions: permessage-deflate; client_max_window_bits\r\n");
        for (Map.Entry<String, String> h : extra.entrySet()) {
            if (h.getKey().equalsIgnoreCase("Sec-WebSocket-Version")) continue;
            req.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
        }
        req.append("\r\n");
        out.write(req.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();

        String statusLine = readLine();
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while (!(line = readLine()).isEmpty()) {
            int c = line.indexOf(':');
            if (c > 0) headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
        }
        String[] parts = statusLine.split(" ");
        int status = parts.length > 1 ? parseIntSafe(parts[1]) : -1;
        if (status != 101) throw new HandshakeException(status, headers, statusLine);

        String accept = headers.get("sec-websocket-accept");
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            String expected = Base64.getEncoder().encodeToString(
                    sha1.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            if (accept == null || !accept.equals(expected)) throw new IOException("Geçersiz Sec-WebSocket-Accept");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        String ext = headers.get("sec-websocket-extensions");
        if (ext != null && ext.toLowerCase(Locale.ROOT).contains("permessage-deflate")) {
            deflate = true;
            serverNoContextTakeover = ext.toLowerCase(Locale.ROOT).contains("server_no_context_takeover");
            inflater = new Inflater(true);
        }
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return -1; }
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int c = in.read();
            if (c == -1) throw new EOFException("Bağlantı el sıkışma sırasında kapandı");
            if (prev == '\r' && c == '\n') break;
            if (prev != -1) b.write(prev);
            prev = c;
            if (b.size() > 16384) throw new IOException("Çok uzun başlık satırı");
        }
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    public synchronized void sendText(String text) throws IOException {
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(payload.length + 14);
        f.write(0x80 | opcode);
        int len = payload.length;
        if (len < 126) {
            f.write(0x80 | len);
        } else if (len <= 0xFFFF) {
            f.write(0x80 | 126);
            f.write((len >>> 8) & 0xff);
            f.write(len & 0xff);
        } else {
            f.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) f.write((int) (((long) len >>> (8 * i)) & 0xff));
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        f.write(mask, 0, 4);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        f.write(masked, 0, len);
        out.write(f.toByteArray());
        out.flush();
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b == -1) throw new EOFException("Bağlantı kapandı");
        return b;
    }

    private byte[] readFully(int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r == -1) throw new EOFException("Bağlantı kapandı");
            off += r;
        }
        return buf;
    }

    /** Bir sonraki veri mesajını döndürür; sunucu bağlantıyı kapattıysa null. */
    public Message receive() throws IOException {
        ByteArrayOutputStream msg = null;
        int msgOpcode = -1;
        boolean compressed = false;
        while (true) {
            int b0 = readByte();
            int b1 = readByte();
            boolean fin = (b0 & 0x80) != 0;
            boolean rsv1 = (b0 & 0x40) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) {
                len = ((long) readByte() << 8) | readByte();
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | readByte();
            }
            if (len > 64L * 1024 * 1024) throw new IOException("Çok büyük WebSocket çerçevesi");
            byte[] mask = masked ? readFully(4) : null;
            byte[] payload = readFully((int) len);
            if (masked) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];

            if (opcode >= 0x8) {                      // kontrol çerçeveleri
                if (opcode == 0x8) {                  // close
                    closed = true;
                    try { sendFrame(0x8, payload.length >= 2 ? new byte[]{payload[0], payload[1]} : new byte[0]); }
                    catch (IOException ignored) { }
                    return null;
                } else if (opcode == 0x9) {           // ping → pong
                    sendFrame(0xA, payload);
                }
                continue;
            }
            if (opcode != 0x0) {                      // yeni mesajın ilk çerçevesi
                msg = new ByteArrayOutputStream();
                msgOpcode = opcode;
                compressed = rsv1 && deflate;
            }
            if (msg == null) throw new IOException("Beklenmeyen devam çerçevesi");
            msg.write(payload, 0, payload.length);
            if (fin) {
                byte[] data = msg.toByteArray();
                if (compressed) data = inflate(data);
                return new Message(msgOpcode == 0x2, data);
            }
        }
    }

    private byte[] inflate(byte[] data) throws IOException {
        if (serverNoContextTakeover) inflater.reset();
        byte[] in2 = new byte[data.length + 4];
        System.arraycopy(data, 0, in2, 0, data.length);
        in2[data.length] = 0; in2[data.length + 1] = 0; in2[data.length + 2] = (byte) 0xff; in2[data.length + 3] = (byte) 0xff;
        inflater.setInput(in2);
        ByteArrayOutputStream o = new ByteArrayOutputStream(data.length * 4);
        byte[] buf = new byte[32768];
        try {
            while (true) {
                int n = inflater.inflate(buf);
                if (n > 0) o.write(buf, 0, n);
                if (n == 0 && (inflater.needsInput() || inflater.finished())) break;
            }
        } catch (DataFormatException e) {
            throw new IOException("Sıkıştırılmış mesaj açılamadı", e);
        }
        return o.toByteArray();
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try { sendFrame(0x8, new byte[]{0x03, (byte) 0xE8}); } catch (IOException ignored) { }
        }
        try { socket.close(); } catch (IOException ignored) { }
        if (inflater != null) inflater.end();
    }
}
