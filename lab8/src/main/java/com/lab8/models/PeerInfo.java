package com.lab8.models;

import java.time.Instant;

/**
 * Информация об участнике конференции, обнаруженном через Multicast.
 */
public class PeerInfo {
    private String nickname;
    private String ipAddress;
    private int tcpPort;
    private int udpPort;
    private transient Instant lastSeen;

    public PeerInfo() {
        this.lastSeen = Instant.now();
    }

    public PeerInfo(String nickname, String ipAddress, int tcpPort, int udpPort) {
        this.nickname = nickname;
        this.ipAddress = ipAddress;
        this.tcpPort = tcpPort;
        this.udpPort = udpPort;
        this.lastSeen = Instant.now();
    }

    public String getNickname()               { return nickname; }
    public void   setNickname(String v)       { this.nickname = v; }

    public String getIpAddress()              { return ipAddress; }
    public void   setIpAddress(String v)      { this.ipAddress = v; }

    public int  getTcpPort()                  { return tcpPort; }
    public void setTcpPort(int v)             { this.tcpPort = v; }

    public int  getUdpPort()                  { return udpPort; }
    public void setUdpPort(int v)             { this.udpPort = v; }

    public Instant getLastSeen()              { return lastSeen; }
    public void    setLastSeen(Instant v)     { this.lastSeen = v; }

    public boolean isAlive() {
        return lastSeen != null && Instant.now().minusSeconds(15).isBefore(lastSeen);
    }

    public void updateLastSeen() {
        this.lastSeen = Instant.now();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;
        PeerInfo p = (PeerInfo) obj;
        return nickname.equals(p.nickname) && ipAddress.equals(p.ipAddress);
    }

    @Override
    public int hashCode() {
        return nickname.hashCode() * 31 + ipAddress.hashCode();
    }

    @Override
    public String toString() {
        return String.format("%s (%s:%d)", nickname, ipAddress, tcpPort);
    }
}
