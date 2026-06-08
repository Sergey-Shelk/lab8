package com.lab8.network;

import com.google.gson.Gson;
import com.lab8.models.PeerInfo;
import javafx.application.Platform;

import java.io.IOException;
import java.net.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Multicast-обнаружение участников в локальной сети.
 * Группа 230.0.0.1:8888. Каждые 3 сек узел анонсирует себя.
 */
public class MulticastDiscovery {
    private static final String MULTICAST_GROUP    = "230.0.0.1";
    private static final int    MULTICAST_PORT     = 8888;
    private static final int    HELLO_INTERVAL_MS  = 3000;
    private static final int    CLEANUP_INTERVAL_MS = 5000;

    private MulticastSocket multicastSocket;
    private Thread listenerThread, announcerThread, cleanupThread;
    private volatile boolean running = true;

    private final Map<String, PeerInfo> discoveredPeers = new ConcurrentHashMap<>();
    private Consumer<PeerInfo> onPeerDiscovered;
    private Consumer<PeerInfo> onPeerRemoved;

    private final String myNickname;
    private final String myIp;
    private final int    myTcpPort;
    private final int    myUdpPort;
    private final Gson   gson = new Gson();

    public MulticastDiscovery(String myNickname, String myIp, int myTcpPort, int myUdpPort) {
        this.myNickname = myNickname;
        this.myIp       = myIp;
        this.myTcpPort  = myTcpPort;
        this.myUdpPort  = myUdpPort;
    }

    public void start() throws IOException {
        multicastSocket = new MulticastSocket(MULTICAST_PORT);
        InetAddress group = InetAddress.getByName(MULTICAST_GROUP);
        NetworkInterface netIf = NetworkInterface.getByInetAddress(InetAddress.getLocalHost());
        multicastSocket.joinGroup(new InetSocketAddress(group, MULTICAST_PORT), netIf);

        listenerThread = new Thread(this::listenForAnnouncements, "multicast-listener");
        listenerThread.setDaemon(true);
        listenerThread.start();

        announcerThread = new Thread(this::announcePresence, "multicast-announcer");
        announcerThread.setDaemon(true);
        announcerThread.start();

        cleanupThread = new Thread(this::cleanupPeers, "multicast-cleanup");
        cleanupThread.setDaemon(true);
        cleanupThread.start();
    }

    private void listenForAnnouncements() {
        byte[]         buffer = new byte[2048];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

        while (running) {
            try {
                multicastSocket.receive(packet);
                String   message = new String(packet.getData(), 0, packet.getLength());
                PeerInfo peer    = gson.fromJson(message, PeerInfo.class);

                if (peer == null) continue;
                if (peer.getNickname().equals(myNickname) && peer.getIpAddress().equals(myIp)) continue;

                peer.updateLastSeen();
                String key = peer.getNickname() + "_" + peer.getIpAddress();
                boolean isNew = !discoveredPeers.containsKey(key);
                discoveredPeers.put(key, peer);

                if (isNew && onPeerDiscovered != null) {
                    Platform.runLater(() -> onPeerDiscovered.accept(peer));
                }
            } catch (IOException e) {
                if (running) e.printStackTrace();
            }
        }
    }

    private void announcePresence() {
        PeerInfo myInfo = new PeerInfo(myNickname, myIp, myTcpPort, myUdpPort);
        byte[]   data   = gson.toJson(myInfo).getBytes();

        try {
            InetAddress    group  = InetAddress.getByName(MULTICAST_GROUP);
            DatagramPacket packet = new DatagramPacket(data, data.length, group, MULTICAST_PORT);

            while (running) {
                multicastSocket.send(packet);
                Thread.sleep(HELLO_INTERVAL_MS);
            }
        } catch (IOException | InterruptedException e) {
            if (running) e.printStackTrace();
        }
    }

    private void cleanupPeers() {
        while (running) {
            try {
                Thread.sleep(CLEANUP_INTERVAL_MS);
                discoveredPeers.values().removeIf(peer -> {
                    if (!peer.isAlive()) {
                        if (onPeerRemoved != null)
                            Platform.runLater(() -> onPeerRemoved.accept(peer));
                        return true;
                    }
                    return false;
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public Map<String, PeerInfo> getDiscoveredPeers() { return discoveredPeers; }
    public void setOnPeerDiscovered(Consumer<PeerInfo> cb) { this.onPeerDiscovered = cb; }
    public void setOnPeerRemoved(Consumer<PeerInfo> cb)    { this.onPeerRemoved    = cb; }

    public void stop() {
        running = false;
        if (multicastSocket != null && !multicastSocket.isClosed())
            multicastSocket.close();
    }
}
