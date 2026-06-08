package com.lab8.conference;

import javax.sound.sampled.*;
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Центральный аудио-микшер конференции (запускается у хоста).
 *
 * Схема работы:
 *   1. Каждый участник шлёт свои PCM-пакеты на mixerUdpPort хоста.
 *   2. Для каждого источника хранится последний буфер (sourceBuffers).
 *   3. Поток mixer периодически берёт все буферы,
 *      суммирует PCM с насыщением, и рассылает результат
 *      каждому участнику — исключая его собственный вклад
 *      (чтобы не слышать себя обратно).
 *
 * Формат аудио: 16 кГц, 16 бит, моно, little-endian.
 */
public class ConferenceMixer {

    // ─── аудио-параметры ───────────────────────────────────────────────
    public  static final int    SAMPLE_RATE  = 16000;
    public  static final int    SAMPLE_BITS  = 16;
    private static final int    CHANNELS     = 1;
    private static final int    CHUNK        = 1280;   // ~40 мс @ 16kHz/16bit/mono
    private static final int    MIX_PERIOD_MS = 40;

    // ─── состояние ─────────────────────────────────────────────────────
    /** key = "ip:udpPort" участника */
    private final ConcurrentHashMap<String, ParticipantInfo> participants = new ConcurrentHashMap<>();
    /** последний аудио-буфер от каждого участника */
    private final ConcurrentHashMap<String, byte[]> sourceBuffers        = new ConcurrentHashMap<>();

    private DatagramSocket       udpSocket;
    private SourceDataLine        localSpeaker;
    private TargetDataLine        localMic;
    private final int             mixerUdpPort;
    private final AtomicBoolean   running  = new AtomicBoolean(false);
    private final AtomicBoolean   pttActive = new AtomicBoolean(false);

    private Thread receiverThread, mixerThread, micThread;
    private Consumer<String> logCallback;

    // ─── вспомогательный класс ─────────────────────────────────────────
    public static class ParticipantInfo {
        public final String nickname;
        public final String ip;
        public final int    udpPort;
        public ParticipantInfo(String nickname, String ip, int udpPort) {
            this.nickname = nickname;
            this.ip       = ip;
            this.udpPort  = udpPort;
        }
        public String key() { return ip + ":" + udpPort; }
    }

    // ──────────────────────────────────────────────────────────────────
    public ConferenceMixer(int mixerUdpPort) throws LineUnavailableException, SocketException {
        this.mixerUdpPort = mixerUdpPort;
        initAudio();
        udpSocket = new DatagramSocket(mixerUdpPort);
        udpSocket.setSoTimeout(200);
    }

    private void initAudio() throws LineUnavailableException {
        AudioFormat fmt = getFormat();

        DataLine.Info srcInfo = new DataLine.Info(SourceDataLine.class, fmt);
        localSpeaker = (SourceDataLine) AudioSystem.getLine(srcInfo);
        localSpeaker.open(fmt, CHUNK * 4);
        localSpeaker.start();

        DataLine.Info tgtInfo = new DataLine.Info(TargetDataLine.class, fmt);
        localMic = (TargetDataLine) AudioSystem.getLine(tgtInfo);
        localMic.open(fmt, CHUNK * 4);
    }

    public static AudioFormat getFormat() {
        return new AudioFormat(SAMPLE_RATE, SAMPLE_BITS, CHANNELS, true, false);
    }

    // ──────────────────────────────────────────────────────────────────
    public void start(String hostNickname, String hostIp) {
        running.set(true);

        // Хост тоже является участником (id = LOCAL)
        ParticipantInfo hostInfo = new ParticipantInfo(hostNickname, hostIp, mixerUdpPort);
        participants.put("LOCAL", hostInfo);

        receiverThread = new Thread(this::receiveLoop, "mixer-receiver");
        receiverThread.setDaemon(true);
        receiverThread.start();

        mixerThread = new Thread(this::mixAndDistributeLoop, "mixer-mixer");
        mixerThread.setDaemon(true);
        mixerThread.start();

        micThread = new Thread(this::micCaptureLoop, "mixer-mic");
        micThread.setDaemon(true);
        micThread.start();
    }

    /** Регистрируем нового участника (вызывается из UI при JOIN) */
    public void addParticipant(String nickname, String ip, int udpPort) {
        String key = ip + ":" + udpPort;
        participants.put(key, new ParticipantInfo(nickname, ip, udpPort));
        log("➕ Участник добавлен в микшер: " + nickname + " [" + key + "]");
    }

    public void removeParticipant(String ip, int udpPort) {
        String key = ip + ":" + udpPort;
        ParticipantInfo p = participants.remove(key);
        sourceBuffers.remove(key);
        if (p != null) log("➖ Участник удалён из микшера: " + p.nickname);
    }

    // ──────────────────────────────────────────────────────────────────
    /** Принимаем пакеты и кладём в sourceBuffers */
    private void receiveLoop() {
        byte[]         buf    = new byte[CHUNK + 32];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);

        while (running.get()) {
            try {
                udpSocket.receive(packet);
                String senderKey = packet.getAddress().getHostAddress() + ":" + packet.getPort();

                // Ищем участника по IP (порт источника может отличаться — матчим только по IP)
                String matchKey = findParticipantKeyByIp(packet.getAddress().getHostAddress());
                if (matchKey == null) matchKey = senderKey;

                byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());
                sourceBuffers.put(matchKey, data);

            } catch (SocketTimeoutException ignored) {
                // нормально — просто нет данных прямо сейчас
            } catch (IOException e) {
                if (running.get()) e.printStackTrace();
            }
        }
    }

    private String findParticipantKeyByIp(String ip) {
        for (Map.Entry<String, ParticipantInfo> e : participants.entrySet()) {
            if (e.getValue().ip.equals(ip) && !e.getKey().equals("LOCAL"))
                return e.getKey();
        }
        return null;
    }

    /** Захват микрофона хоста → кладём как "LOCAL" в sourceBuffers */
    private void micCaptureLoop() {
        byte[] buf = new byte[CHUNK];
        localMic.start();
        while (running.get()) {
            if (pttActive.get()) {
                int n = localMic.read(buf, 0, buf.length);
                if (n > 0) sourceBuffers.put("LOCAL", Arrays.copyOf(buf, n));
            } else {
                localMic.flush();
                try { Thread.sleep(10); } catch (InterruptedException ignored) {}
            }
        }
    }

    /**
     * Основной цикл: каждые MIX_PERIOD_MS:
     *  1. Смешиваем все буферы
     *  2. Воспроизводим микс минус LOCAL у хоста
     *  3. Рассылаем каждому участнику: микс без его собственного вклада
     */
    private void mixAndDistributeLoop() {
        while (running.get()) {
            long t0 = System.currentTimeMillis();

            // Снимаем снимок буферов
            Map<String, byte[]> snapshot = new HashMap<>(sourceBuffers);

            if (!snapshot.isEmpty()) {
                // Полный микс
                byte[] fullMix = mixBuffers(snapshot.values());

                // Хосту — воспроизвести микс без себя
                byte[] localBuf = snapshot.get("LOCAL");
                byte[] forHost  = (localBuf != null)
                        ? subtractAndMix(fullMix, localBuf)
                        : fullMix;
                localSpeaker.write(forHost, 0, forHost.length);

                // Рассылаем участникам (не LOCAL)
                for (Map.Entry<String, ParticipantInfo> entry : participants.entrySet()) {
                    String key = entry.getKey();
                    if ("LOCAL".equals(key)) continue;
                    ParticipantInfo p = entry.getValue();

                    byte[] contrib = snapshot.get(key);
                    byte[] forPeer = (contrib != null)
                            ? subtractAndMix(fullMix, contrib)
                            : fullMix;

                    sendUdp(forPeer, p.ip, p.udpPort);
                }
            }

            long elapsed = System.currentTimeMillis() - t0;
            long sleep   = MIX_PERIOD_MS - elapsed;
            if (sleep > 0) {
                try { Thread.sleep(sleep); } catch (InterruptedException ignored) {}
            }
        }
    }

    // ──────────────────────────────────────────────────────────────────
    /**
     * Суммирование PCM-буферов (16-бит, LE) с насыщением.
     */
    private byte[] mixBuffers(Collection<byte[]> buffers) {
        int maxLen = 0;
        for (byte[] b : buffers) if (b != null && b.length > maxLen) maxLen = b.length;
        if (maxLen == 0) return new byte[CHUNK];

        int[]  mixed  = new int[maxLen / 2];
        for (byte[] b : buffers) {
            if (b == null) continue;
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; bb.remaining() >= 2 && i < mixed.length; i++) {
                mixed[i] += bb.getShort();
            }
        }

        ByteBuffer out = ByteBuffer.allocate(maxLen).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : mixed) {
            short s = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
            out.putShort(s);
        }
        return out.array();
    }

    /**
     * Вычитаем вклад одного участника из полного микса (чтобы не давать эхо).
     */
    private byte[] subtractAndMix(byte[] fullMix, byte[] contrib) {
        int len = Math.min(fullMix.length, contrib.length);
        ByteBuffer fm  = ByteBuffer.wrap(fullMix).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer cb  = ByteBuffer.wrap(contrib).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(fullMix.length).order(ByteOrder.LITTLE_ENDIAN);

        for (int i = 0; i < fullMix.length / 2; i++) {
            int fmVal  = (i < len / 2) ? fm.getShort() : 0;
            int cbVal  = (i < len / 2) ? cb.getShort() : 0;
            int result = fmVal - cbVal;
            out.putShort((short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, result)));
        }
        return out.array();
    }

    private void sendUdp(byte[] data, String ip, int port) {
        try {
            InetAddress    addr   = InetAddress.getByName(ip);
            DatagramPacket packet = new DatagramPacket(data, data.length, addr, port);
            udpSocket.send(packet);
        } catch (IOException e) {
            // тихо игнорируем разовые сбои
        }
    }

    // ──────────────────────────────────────────────────────────────────
    public void setPushToTalk(boolean active) { pttActive.set(active); }
    public boolean isPttActive()              { return pttActive.get(); }
    public int getParticipantCount()          { return participants.size(); }
    public Collection<ParticipantInfo> getParticipants() { return participants.values(); }

    public void setLogCallback(Consumer<String> cb) { this.logCallback = cb; }
    private void log(String msg) {
        if (logCallback != null) logCallback.accept(msg);
    }

    public void stop() {
        running.set(false);
        pttActive.set(false);
        if (localMic.isRunning())   localMic.stop();
        localMic.close();
        localSpeaker.flush();
        localSpeaker.close();
        if (udpSocket != null && !udpSocket.isClosed()) udpSocket.close();
    }
}
