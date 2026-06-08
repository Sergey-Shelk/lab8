package com.lab8.network;

import java.io.*;
import java.net.Socket;
import java.util.function.Consumer;

/**
 * TCP-клиент для сигнального канала.
 * Подключается к хосту конференции.
 */
public class TCPSignalingClient {

    private Socket       socket;
    private PrintWriter  out;
    private Thread       readerThread;
    private volatile boolean connected = false;

    private Consumer<String> onMessage;

    public void connect(String ip, int port, Consumer<String> onMessage) throws IOException {
        this.onMessage = onMessage;
        socket    = new Socket(ip, port);
        out       = new PrintWriter(socket.getOutputStream(), true);
        connected = true;

        readerThread = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
                String line;
                while ((line = in.readLine()) != null && connected) {
                    if (this.onMessage != null) this.onMessage.accept(line);
                }
            } catch (IOException e) {
                if (connected) System.out.println("[TCPClient] disconnected from server");
            } finally {
                connected = false;
            }
        }, "tcp-client-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    public void send(String message) {
        if (out != null && connected) { out.println(message); out.flush(); }
    }

    public void disconnect() {
        connected = false;
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    public boolean isConnected() { return connected; }
}
