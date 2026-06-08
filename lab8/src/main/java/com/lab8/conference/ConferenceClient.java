package com.lab8.conference;

import javax.sound.sampled.*;
import java.io.IOException;
import java.net.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Аудио-клиент участника конференции (не хоста).
 *
 * Схема:
 *   - Слушает UDP на localUdpPort — получает уже смикшированный поток от хоста.
 *   - При PTT: захватывает микрофон и шлёт PCM на mixerIp:mixerUdpPort.
 */
public class ConferenceClient {

    private static final int CHUNK = 1280;   // ~40 мс

    private final int           localUdpPort;
    private DatagramSocket      udpSocket;
    private SourceDataLine      speaker;
    private TargetDataLine      mic;

    private final AtomicBoolean running   = new AtomicBoolean(false);
    private final AtomicBoolean pttActive = new AtomicBoolean(false);

    private String mixerIp;
    private int    mixerUdpPort;

    private Thread receiverThread, senderThread;
    private Consumer<String> logCallback;

    public ConferenceClient(int localUdpPort) throws LineUnavailableException, SocketException {
        this.localUdpPort = localUdpPort;
        initAudio();
        udpSocket = new DatagramSocket(localUdpPort);
        udpSocket.setSoTimeout(200);
    }

    private void initAudio() throws LineUnavailableException {
        AudioFormat fmt = ConferenceMixer.getFormat();

        DataLine.Info srcInfo = new DataLine.Info(SourceDataLine.class, fmt);
        speaker = (SourceDataLine) AudioSystem.getLine(srcInfo);
        speaker.open(fmt, CHUNK * 4);
        speaker.start();

        DataLine.Info tgtInfo = new DataLine.Info(TargetDataLine.class, fmt);
        mic = (TargetDataLine) AudioSystem.getLine(tgtInfo);
        mic.open(fmt, CHUNK * 4);
    }

    public void joinConference(String mixerIp, int mixerUdpPort) {
        this.mixerIp      = mixerIp;
        this.mixerUdpPort = mixerUdpPort;
        running.set(true);

        receiverThread = new Thread(this::receiveLoop, "conf-client-recv");
        receiverThread.setDaemon(true);
        receiverThread.start();

        senderThread = new Thread(this::sendLoop, "conf-client-send");
        senderThread.setDaemon(true);
        senderThread.start();

        log("🎙️ Подключён к конференции на " + mixerIp + ":" + mixerUdpPort);
    }

    /** Получаем смикшированный поток → воспроизводим */
    private void receiveLoop() {
        byte[]         buf    = new byte[CHUNK + 32];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);

        while (running.get()) {
            try {
                udpSocket.receive(packet);
                speaker.write(packet.getData(), 0, packet.getLength());
            } catch (SocketTimeoutException ignored) {
            } catch (IOException e) {
                if (running.get()) e.printStackTrace();
            }
        }
    }

    /** При нажатом PTT захватываем микрофон и шлём хосту */
    private void sendLoop() {
        byte[] buf = new byte[CHUNK];
        mic.start();

        while (running.get()) {
            if (pttActive.get()) {
                int n = mic.read(buf, 0, buf.length);
                if (n > 0) sendUdp(Arrays.copyOf(buf, n));
            } else {
                mic.flush();
                try { Thread.sleep(10); } catch (InterruptedException ignored) {}
            }
        }
        mic.stop();
    }

    private void sendUdp(byte[] data) {
        try {
            InetAddress    addr   = InetAddress.getByName(mixerIp);
            DatagramPacket packet = new DatagramPacket(data, data.length, addr, mixerUdpPort);
            udpSocket.send(packet);
        } catch (IOException e) {
            if (running.get()) e.printStackTrace();
        }
    }

    public void setPushToTalk(boolean active) { pttActive.set(active); }
    public boolean isPttActive()              { return pttActive.get(); }
    public int    getLocalUdpPort()           { return localUdpPort; }

    public void setLogCallback(Consumer<String> cb) { this.logCallback = cb; }
    private void log(String msg) { if (logCallback != null) logCallback.accept(msg); }

    public void leave() {
        running.set(false);
        pttActive.set(false);
        speaker.flush();
        speaker.close();
        mic.close();
        if (udpSocket != null && !udpSocket.isClosed()) udpSocket.close();
    }
}
