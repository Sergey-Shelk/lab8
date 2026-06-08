package com.lab8.network;

import javax.sound.sampled.*;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicBoolean;

public class AudioStreamManager {
    private static final int SAMPLE_RATE = 16000;
    private static final int SAMPLE_SIZE_IN_BITS = 16;
    private static final int CHANNELS = 1;
    private static final boolean SIGNED = true;
    private static final boolean BIG_ENDIAN = false;
    private static final int BUFFER_SIZE = 4096;

    private TargetDataLine microphone;
    private SourceDataLine speaker;
    private DatagramSocket udpSocket;
    private Thread sendThread;
    private Thread receiveThread;
    private AtomicBoolean isTransmitting = new AtomicBoolean(false);
    private AtomicBoolean isReceiving = new AtomicBoolean(false);
    private volatile boolean pushToTalkActive = false;
    private String remoteIp;
    private int remoteUdpPort;
    private int localUdpPort;

    public AudioStreamManager(int localUdpPort) throws LineUnavailableException, SocketException {
        this.localUdpPort = localUdpPort;
        initAudio();
        udpSocket = new DatagramSocket(localUdpPort);
    }

    private void initAudio() throws LineUnavailableException {
        AudioFormat format = new AudioFormat(SAMPLE_RATE, SAMPLE_SIZE_IN_BITS, CHANNELS, SIGNED, BIG_ENDIAN);

        DataLine.Info targetInfo = new DataLine.Info(TargetDataLine.class, format);
        microphone = (TargetDataLine) AudioSystem.getLine(targetInfo);
        microphone.open(format);

        DataLine.Info sourceInfo = new DataLine.Info(SourceDataLine.class, format);
        speaker = (SourceDataLine) AudioSystem.getLine(sourceInfo);
        speaker.open(format);
        speaker.start();
    }

    public void startCall(String remoteIp, int remoteUdpPort) {
        this.remoteIp = remoteIp;
        this.remoteUdpPort = remoteUdpPort;
        isReceiving.set(true);

        receiveThread = new Thread(this::receiveAudio);
        receiveThread.setDaemon(true);
        receiveThread.start();
    }

    public void setPushToTalk(boolean active) {
        if (active && !pushToTalkActive) {
            pushToTalkActive = true;
            isTransmitting.set(true);
            microphone.start();

            sendThread = new Thread(this::sendAudio);
            sendThread.setDaemon(true);
            sendThread.start();
        } else if (!active && pushToTalkActive) {
            pushToTalkActive = false;
            isTransmitting.set(false);
            microphone.stop();
            microphone.flush();

            if (sendThread != null) {
                sendThread.interrupt();
            }
        }
    }

    private void sendAudio() {
        byte[] buffer = new byte[BUFFER_SIZE];

        try {
            InetAddress address = InetAddress.getByName(remoteIp);

            while (isTransmitting.get()) {
                int bytesRead = microphone.read(buffer, 0, buffer.length);
                if (bytesRead > 0) {
                    DatagramPacket packet = new DatagramPacket(buffer, bytesRead, address, remoteUdpPort);
                    udpSocket.send(packet);
                }
            }
        } catch (Exception e) {
            if (isTransmitting.get()) {
                e.printStackTrace();
            }
        }
    }

    private void receiveAudio() {
        byte[] buffer = new byte[BUFFER_SIZE];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

        while (isReceiving.get()) {
            try {
                udpSocket.receive(packet);
                if (packet.getLength() > 0) {
                    speaker.write(packet.getData(), 0, packet.getLength());
                }
            } catch (IOException e) {
                if (isReceiving.get()) {
                    e.printStackTrace();
                }
            }
        }
    }

    public void endCall() {
        isTransmitting.set(false);
        isReceiving.set(false);
        pushToTalkActive = false;

        if (microphone.isRunning()) {
            microphone.stop();
        }

        speaker.flush();

        if (sendThread != null) {
            sendThread.interrupt();
        }
        if (receiveThread != null) {
            receiveThread.interrupt();
        }
    }

    public void shutdown() {
        endCall();
        microphone.close();
        speaker.close();
        if (udpSocket != null && !udpSocket.isClosed()) {
            udpSocket.close();
        }
    }

    public int getLocalUdpPort() {
        return localUdpPort;
    }

    public boolean isPushToTalkActive() {
        return pushToTalkActive;
    }
}
