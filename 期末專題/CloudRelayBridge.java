import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

// ==================== 跨網雲端中繼橋接 (無需同 Wi-Fi 即可用 #ID 互加好友與對戰) ====================
public class CloudRelayBridge {
    private static final String[] BROKERS = {
        "broker.emqx.io",
        "broker.hivemq.com",
        "test.mosquitto.org"
    };
    private static final int MQTT_PORT = 1883;

    private final String clientId;
    private final String topic;
    private final Consumer<String> onPayload;
    private final Runnable onOnline;
    private volatile boolean running = true;
    private volatile Socket socket;
    private volatile OutputStream outStream;

    public CloudRelayBridge(String clientId, String topic,
                            Consumer<String> onPayload,
                            Runnable onOnline) {
        this.clientId = clientId;
        this.topic = topic;
        this.onPayload = onPayload;
        this.onOnline = onOnline;
    }

    public void start() {
        Thread conn = new Thread(this::loop, "CloudRelay-Conn");
        conn.setDaemon(true);
        conn.start();

        Thread ping = new Thread(this::pingLoop, "CloudRelay-Ping");
        ping.setDaemon(true);
        ping.start();
    }

    private void loop() {
        int idx = 0;
        while (running) {
            String host = BROKERS[idx % BROKERS.length];
            idx++;
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, MQTT_PORT), 4000);
                s.setSoTimeout(45000);
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                // MQTT CONNECT
                ByteArrayOutputStream cBody = new ByteArrayOutputStream();
                writeUtf8(cBody, "MQTT");
                cBody.write(0x04);
                cBody.write(0x02);
                cBody.write(0x00);
                cBody.write(0x28);
                writeUtf8(cBody, clientId);
                synchronized (out) {
                    out.write(0x10);
                    writeVarLen(out, cBody.size());
                    out.write(cBody.toByteArray());
                    out.flush();
                }

                int h = in.read();
                if (h < 0 || ((h >> 4) & 0x0F) != 2) throw new IOException("CONNACK failed");
                int ackLen = readVarLen(in);
                byte[] ack = readBytes(in, ackLen);
                if (ack.length < 2 || ack[1] != 0) throw new IOException("Refused");

                // MQTT SUBSCRIBE
                ByteArrayOutputStream sBody = new ByteArrayOutputStream();
                sBody.write(0x00);
                sBody.write(0x01);
                writeUtf8(sBody, topic);
                sBody.write(0x00);
                synchronized (out) {
                    out.write(0x82);
                    writeVarLen(out, sBody.size());
                    out.write(sBody.toByteArray());
                    out.flush();
                }

                this.socket = s;
                this.outStream = out;
                onOnline.run();

                while (running) {
                    int pkt = in.read();
                    if (pkt < 0) throw new EOFException();
                    int type = (pkt >> 4) & 0x0F;
                    int rem = readVarLen(in);
                    byte[] body = readBytes(in, rem);
                    if (type == 3 && body.length >= 2) {
                        int tLen = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                        int pos = 2 + tLen + (((pkt >> 1) & 0x03) > 0 ? 2 : 0);
                        if (pos <= body.length) {
                            onPayload.accept(new String(body, pos, body.length - pos, StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (Exception ignored) {
                this.outStream = null;
                try { if (socket != null) socket.close(); } catch (Exception ignored2) {}
                try { Thread.sleep(2500); } catch (InterruptedException ignored2) {}
            }
        }
    }

    private void pingLoop() {
        while (running) {
            try {
                Thread.sleep(18000);
                OutputStream out = this.outStream;
                if (out != null) {
                    synchronized (out) {
                        out.write(0xC0);
                        out.write(0x00);
                        out.flush();
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    public void publishAsync(String msg) {
        Thread t = new Thread(() -> {
            OutputStream out = this.outStream;
            if (out == null) return;
            try {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                writeUtf8(body, topic);
                body.write(msg.getBytes(StandardCharsets.UTF_8));
                synchronized (out) {
                    out.write(0x30);
                    writeVarLen(out, body.size());
                    out.write(body.toByteArray());
                    out.flush();
                }
            } catch (Exception ignored) {}
        });
        t.setDaemon(true);
        t.start();
    }

    private static void writeUtf8(OutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.write(b);
    }

    private static void writeVarLen(OutputStream out, int len) throws IOException {
        do {
            int d = len % 128;
            len /= 128;
            if (len > 0) d |= 0x80;
            out.write(d);
        } while (len > 0);
    }

    private static int readVarLen(InputStream in) throws IOException {
        int mul = 1, val = 0, b;
        do {
            b = in.read();
            if (b < 0) throw new EOFException();
            val += (b & 127) * mul;
            mul *= 128;
        } while ((b & 128) != 0);
        return val;
    }

    private static byte[] readBytes(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
        return buf;
    }
}