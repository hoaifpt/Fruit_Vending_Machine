package com.fruitmachine.backend.realtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** A client by hand on a socket with a small receive buffer: after READY it reads nothing any more and answers no ping. */
final class SilentClient implements AutoCloseable {
    private final Socket socket = new Socket();

    SilentClient(int port, String token) throws IOException {
        socket.setReceiveBufferSize(4096);
        socket.setSoTimeout(10_000);
        socket.connect(new InetSocketAddress("127.0.0.1", port));
        var out = socket.getOutputStream();
        out.write(("GET /ws/v1/realtime HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nOrigin: " + RealtimeClient.ORIGIN
                + "\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        String head = readUntil("\r\n\r\n");
        if (!head.startsWith("HTTP/1.1 101")) throw new IOException(head);
        byte[] text = ("{\"type\":\"AUTH\",\"accessToken\":\"" + token + "\"}").getBytes(StandardCharsets.UTF_8);
        // A text frame with a 16-bit length and an all-zero mask.
        out.write(new byte[] {(byte) 0x81, (byte) (0x80 | 126), (byte) (text.length >> 8), (byte) text.length, 0, 0, 0, 0});
        out.write(text);
        out.flush();
        readUntil("}");
    }

    private String readUntil(String end) throws IOException {
        InputStream in = socket.getInputStream();
        var read = new StringBuilder();
        while (read.indexOf(end) < 0) {
            int b = in.read();
            if (b < 0) throw new IOException("closed after: " + read);
            read.append((char) b);
        }
        return read.toString();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
