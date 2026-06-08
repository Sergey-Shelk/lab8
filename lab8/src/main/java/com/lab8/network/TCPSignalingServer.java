package com.lab8.network;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * TCP-сигнальный сервер для конференции.
 * Принимает несколько подключений (от каждого участника).
 * Сообщения передаются в BiConsumer(clientId, message).
 */
public class TCPSignalingServer {

    private ServerSocket serverSocket;
    private Thread       acceptThread;
    private volatile boolean running = false;

    /** clientId -> writer */
    private final Map<String, PrintWriter> clients = new ConcurrentHashMap<>();

    private BiConsumer<String, String> onMessage;   // (clientId, msg)
    private BiConsumer<String, String> onConnect;   // (clientId, remoteAddr)
    private BiConsumer<String, String> onDisconnect;// (clientId, remoteAddr)

    public void start(int port,
                      BiConsumer<String, String> onMessage,
                      BiConsumer<String, String> onConnect,
                      BiConsumer<String, String> onDisconnect) throws IOException {
        this.onMessage    = onMessage;
        this.onConnect    = onConnect;
        this.onDisconnect = onDisconnect;

        serverSocket = new ServerSocket(port);
        running = true;

        acceptThread = new Thread(this::acceptLoop, "tcp-server-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket     = serverSocket.accept();
                String clientId   = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
                PrintWriter writer = new PrintWriter(socket.getOutputStream(), true);
                clients.put(clientId, writer);

                if (onConnect != null)
                    onConnect.accept(clientId, socket.getInetAddress().getHostAddress());

                Thread reader = new Thread(() -> readLoop(socket, clientId), "tcp-read-" + clientId);
                reader.setDaemon(true);
                reader.start();

            } catch (IOException e) {
                if (running) e.printStackTrace();
            }
        }
    }

    private void readLoop(Socket socket, String clientId) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
            String line;
            while ((line = in.readLine()) != null && running) {
                if (onMessage != null) onMessage.accept(clientId, line);
            }
        } catch (IOException e) {
            if (running) System.out.println("[TCPServer] client " + clientId + " disconnected");
        } finally {
            clients.remove(clientId);
            if (onDisconnect != null)
                onDisconnect.accept(clientId, socket.getInetAddress().getHostAddress());
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    /** Отправить сообщение конкретному клиенту */
    public void sendTo(String clientId, String message) {
        PrintWriter w = clients.get(clientId);
        if (w != null) { w.println(message); w.flush(); }
    }

    /** Отправить всем клиентам */
    public void broadcast(String message) {
        clients.values().forEach(w -> { w.println(message); w.flush(); });
    }

    /** Отправить всем, кроме одного */
    public void broadcastExcept(String excludeId, String message) {
        clients.forEach((id, w) -> {
            if (!id.equals(excludeId)) { w.println(message); w.flush(); }
        });
    }

    public Map<String, PrintWriter> getClients() { return clients; }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
    }
}
