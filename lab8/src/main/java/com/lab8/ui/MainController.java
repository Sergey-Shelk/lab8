package com.lab8.ui;

import com.google.gson.Gson;
import com.lab8.conference.ConferenceClient;
import com.lab8.conference.ConferenceMixer;
import com.lab8.models.PeerInfo;
import com.lab8.network.MulticastDiscovery;
import com.lab8.network.TCPSignalingClient;
import com.lab8.network.TCPSignalingServer;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.*;

import java.net.InetAddress;
import java.net.URL;
import java.util.Map;
import java.util.ResourceBundle;

/**
 * Контроллер главного окна — Вариант 2: Групповой звонок (конференция).
 *
 * Роли:
 *   HOST — создаёт конференцию; запускает ConferenceMixer (UDP) и TCPSignalingServer.
 *   CLIENT — присоединяется; запускает ConferenceClient и подключается по TCP к хосту.
 *
 * Протокол (TCP, текст, \n):
 *   HOST → CLIENT:  CONF_INFO:<mixerUdpPort>:<roomName>
 *   CLIENT → HOST:  JOIN:<nickname>:<udpPort>
 *   HOST → CLIENT:  MEMBER_LIST:<json-array>          (список текущих участников)
 *   HOST → ALL:     MEMBER_JOINED:<nickname>:<ip>:<udpPort>
 *   HOST → ALL:     MEMBER_LEFT:<nickname>
 *   ANY:            CONF_END                           (хост завершил)
 */
public class MainController implements Initializable {

    // ── FXML ──────────────────────────────────────────────────────────
    @FXML private TextField  nicknameField;
    @FXML private TextField  localPortField;
    @FXML private TextField  roomNameField;

    @FXML private Button startServerBtn;   // "Создать конференцию"
    @FXML private Button joinBtn;          // "Войти в конференцию"
    @FXML private Button leaveBtn;         // "Покинуть / завершить"

    @FXML private ListView<PeerInfo> peersListView;
    @FXML private ListView<String>  membersListView;
    @FXML private TextArea          statusArea;
    @FXML private Label             confStatusLabel;
    @FXML private Button            pttButton;
    @FXML private Label             pttLabel;

    // ── состояние ────────────────────────────────────────────────────
    private MulticastDiscovery discovery;
    private TCPSignalingServer  tcpServer;          // только у хоста
    private TCPSignalingClient  tcpClient;          // только у клиента
    private ConferenceMixer     mixer;              // только у хоста
    private ConferenceClient    confClient;         // только у клиента

    private final ObservableList<PeerInfo> peers   = FXCollections.observableArrayList();
    private final ObservableList<String>   members = FXCollections.observableArrayList();

    private String  myNickname;
    private String  myIp;
    private int     tcpPort;
    private int     myUdpPort;
    private boolean isHost      = false;
    private boolean inConf      = false;
    private boolean listening   = false;

    private final Gson gson = new Gson();

    // ── initialize ───────────────────────────────────────────────────
    @Override
    public void initialize(URL location, ResourceBundle resources) {
        peersListView.setItems(peers);
        peersListView.setCellFactory(lv -> new ListCell<>() {
            @Override protected void updateItem(PeerInfo item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); return; }
                setText(item.getNickname() + "  (" + item.getIpAddress() + ":" + item.getTcpPort() + ")");
                setStyle(item.isAlive() ? "" : "-fx-text-fill: gray; -fx-font-style: italic;");
            }
        });
        membersListView.setItems(members);

        pttButton.setOnMousePressed(e  -> setPtt(true));
        pttButton.setOnMouseReleased(e -> setPtt(false));

        updateUI();
    }

    // ── Запуск прослушивания multicast ───────────────────────────────
    @FXML private void onStartListening() {
        myNickname = nicknameField.getText().trim();
        if (myNickname.isEmpty()) { alert("Ошибка", "Введите никнейм"); return; }

        try {
            tcpPort  = Integer.parseInt(localPortField.getText().trim());
            myUdpPort = tcpPort + 1;
        } catch (NumberFormatException e) {
            alert("Ошибка", "Некорректный порт"); return;
        }

        try {
            myIp = InetAddress.getLocalHost().getHostAddress();
            discovery = new MulticastDiscovery(myNickname, myIp, tcpPort, myUdpPort);
            discovery.setOnPeerDiscovered(this::onPeerFound);
            discovery.setOnPeerRemoved(this::onPeerLost);
            discovery.start();
            listening = true;
            log("📡 Сеть: " + myIp + " | TCP:" + tcpPort + " UDP:" + myUdpPort);
            updateUI();
        } catch (Exception e) {
            alert("Ошибка", e.getMessage());
        }
    }

    @FXML private void onStopListening() {
        if (discovery != null) discovery.stop();
        listening = false;
        log("⏹️ Multicast остановлен");
        updateUI();
    }

    // ── Создать конференцию (HOST) ────────────────────────────────────
    @FXML private void onCreateConference() {
        if (!listening) { alert("Ошибка", "Сначала запустите сеть"); return; }
        String roomName = roomNameField.getText().trim();
        if (roomName.isEmpty()) roomName = myNickname + "'s room";

        try {
            // TCP-сервер для сигнализации
            final String finalRoomName = roomName;
            tcpServer = new TCPSignalingServer();
            tcpServer.start(tcpPort,
                (clientId, msg) -> handleHostSignal(clientId, msg),
                (clientId, ip) -> Platform.runLater(() ->
                    log("🔌 Подключение от " + ip)),
                (clientId, ip) -> Platform.runLater(() -> {
                    log("🔌 Отключение: " + ip);
                    // ищем кто ушёл
                    handleClientDisconnect(clientId);
                })
            );

            // Запускаем микшер
            mixer = new ConferenceMixer(myUdpPort);
            mixer.setLogCallback(msg -> Platform.runLater(() -> log(msg)));
            mixer.start(myNickname, myIp);

            isHost = true; inConf = true;
            members.add("⭐ " + myNickname + " (вы, хост)");

            confStatusLabel.setText("🎤 Конференция «" + finalRoomName + "» | Хост | Участников: 1");
            log("✅ Конференция создана! Комната: «" + finalRoomName + "»");
            log("   Ожидание участников на " + myIp + ":" + tcpPort);
            updateUI();

        } catch (Exception e) {
            e.printStackTrace();
            alert("Ошибка", e.getMessage());
        }
    }

    // ── Войти в конференцию (CLIENT) ─────────────────────────────────
    @FXML private void onJoinConference() {
        PeerInfo host = peersListView.getSelectionModel().getSelectedItem();
        if (host == null) { alert("Ошибка", "Выберите хоста из списка"); return; }
        if (!host.isAlive()) { alert("Ошибка", "Хост не в сети"); return; }
        if (!listening) { alert("Ошибка", "Сначала запустите сеть"); return; }

        try {
            confClient = new ConferenceClient(myUdpPort);
            confClient.setLogCallback(msg -> Platform.runLater(() -> log(msg)));

            tcpClient = new TCPSignalingClient();
            tcpClient.connect(host.getIpAddress(), host.getTcpPort(),
                msg -> Platform.runLater(() -> handleClientSignal(msg)));

            // Представляемся хосту
            tcpClient.send("JOIN:" + myNickname + ":" + myUdpPort);

            isHost = false; inConf = true;
            log("📞 Запрос на вход в конференцию к " + host.getNickname() + "...");
            updateUI();

        } catch (Exception e) {
            e.printStackTrace();
            alert("Ошибка", "Не удалось подключиться: " + e.getMessage());
        }
    }

    // ── Покинуть / завершить конференцию ─────────────────────────────
    @FXML private void onLeave() {
        if (!inConf) return;

        if (isHost) {
            if (tcpServer != null) tcpServer.broadcast("CONF_END");
            stopHost();
        } else {
            if (tcpClient != null) {
                tcpClient.send("LEAVE:" + myNickname);
                tcpClient.disconnect();
            }
            stopClient();
        }

        members.clear();
        inConf = false; isHost = false;
        confStatusLabel.setText("⭕ Не в конференции");
        log("🔚 Вы покинули конференцию");
        updateUI();
    }

    // ── Сигнальный обработчик ХОСТА ──────────────────────────────────
    private void handleHostSignal(String clientId, String msg) {
        Platform.runLater(() -> {
            log("[HOST] от " + clientId + ": " + msg);

            if (msg.startsWith("JOIN:")) {
                // JOIN:<nickname>:<udpPort>
                String[] p = msg.split(":");
                if (p.length < 3) return;
                String nick    = p[1];
                int    udpPort = Integer.parseInt(p[2]);
                String ip      = clientId.split(":")[0];

                // Добавляем в микшер
                mixer.addParticipant(nick, ip, udpPort);

                // Отвечаем: сообщаем UDP-порт микшера и имя комнаты
                String room = roomNameField.getText().trim();
                if (room.isEmpty()) room = myNickname + "'s room";
                tcpServer.sendTo(clientId, "CONF_INFO:" + myUdpPort + ":" + room);

                // Шлём список текущих участников
                String memberJson = buildMemberJson();
                tcpServer.sendTo(clientId, "MEMBER_LIST:" + memberJson);

                // Оповещаем всех
                tcpServer.broadcastExcept(clientId, "MEMBER_JOINED:" + nick + ":" + ip + ":" + udpPort);

                members.add("👤 " + nick + " (" + ip + ")");
                confStatusLabel.setText("🎤 Конференция | Хост | Участников: " + mixer.getParticipantCount());
                log("✅ " + nick + " вошёл в конференцию");

            } else if (msg.startsWith("LEAVE:")) {
                String nick = msg.substring(6);
                handleMemberLeft(nick, clientId);
            }
        });
    }

    private void handleClientDisconnect(String clientId) {
        // clientId = ip:port — ищем участника по IP
        String ip = clientId.split(":")[0];
        mixer.getParticipants().stream()
            .filter(p -> p.ip.equals(ip) && !"LOCAL".equals(p.nickname))
            .findFirst()
            .ifPresent(p -> handleMemberLeft(p.nickname, clientId));
    }

    private void handleMemberLeft(String nick, String clientId) {
        String ip = clientId.split(":")[0];
        // Найти udpPort участника
        mixer.getParticipants().stream()
            .filter(p -> p.ip.equals(ip))
            .findFirst()
            .ifPresent(p -> mixer.removeParticipant(p.ip, p.udpPort));

        members.removeIf(s -> s.contains(nick));
        tcpServer.broadcastExcept(clientId, "MEMBER_LEFT:" + nick);
        confStatusLabel.setText("🎤 Конференция | Хост | Участников: " + mixer.getParticipantCount());
        log("👋 " + nick + " покинул конференцию");
    }

    // ── Сигнальный обработчик КЛИЕНТА ────────────────────────────────
    private void handleClientSignal(String msg) {
        log("[CLIENT] " + msg);

        if (msg.startsWith("CONF_INFO:")) {
            // CONF_INFO:<mixerUdpPort>:<roomName>
            String[] p = msg.split(":", 3);
            int mixerUdpPort = Integer.parseInt(p[1]);
            String roomName  = p.length > 2 ? p[2] : "конференция";
            String hostIp    = tcpClient != null ? extractHostIp() : "?";

            confClient.joinConference(hostIp, mixerUdpPort);
            members.add("👤 (Я) " + myNickname);
            confStatusLabel.setText("🎤 Конференция «" + roomName + "» | Участник");
            log("✅ Подключён к конференции «" + roomName + "»!");

        } else if (msg.startsWith("MEMBER_LIST:")) {
            // MEMBER_LIST:<json>
            String json = msg.substring(12);
            // просто показываем имена
            try {
                String[] names = gson.fromJson(json, String[].class);
                for (String n : names) if (!members.contains("👤 " + n)) members.add("👤 " + n);
            } catch (Exception ignored) {}

        } else if (msg.startsWith("MEMBER_JOINED:")) {
            String[] p = msg.split(":");
            if (p.length >= 2) {
                String nick = p[1];
                members.add("👤 " + nick);
                log("✅ " + nick + " вошёл в конференцию");
            }

        } else if (msg.startsWith("MEMBER_LEFT:")) {
            String nick = msg.substring(12);
            members.removeIf(s -> s.contains(nick));
            log("👋 " + nick + " покинул конференцию");

        } else if (msg.equals("CONF_END")) {
            log("❌ Хост завершил конференцию");
            stopClient();
            members.clear();
            inConf = false;
            confStatusLabel.setText("⭕ Конференция завершена хостом");
            updateUI();
        }
    }

    // ── PTT ──────────────────────────────────────────────────────────
    private void setPtt(boolean active) {
        if (!inConf) return;
        if (isHost && mixer != null)       mixer.setPushToTalk(active);
        if (!isHost && confClient != null) confClient.setPushToTalk(active);

        pttButton.setStyle(active ? "-fx-background-color:#e53935; -fx-text-fill:white;" : "");
        pttLabel.setText(active ? "🔴 ГОВОРЮ..." : "🎤 Push-to-Talk");
    }

    // ── остановка ────────────────────────────────────────────────────
    private void stopHost() {
        if (tcpServer != null) { tcpServer.stop(); tcpServer = null; }
        if (mixer     != null) { mixer.stop();     mixer     = null; }
    }

    private void stopClient() {
        if (tcpClient  != null) { tcpClient.disconnect();  tcpClient  = null; }
        if (confClient != null) { confClient.leave();      confClient = null; }
    }

    // ── multicast ────────────────────────────────────────────────────
    private void onPeerFound(PeerInfo p) {
        boolean exists = peers.stream()
            .anyMatch(x -> x.getNickname().equals(p.getNickname()) && x.getIpAddress().equals(p.getIpAddress()));
        if (!exists) {
            peers.add(p);
            log("👤 Найден: " + p.getNickname() + " (" + p.getIpAddress() + ")");
        } else {
            peers.stream()
                .filter(x -> x.getNickname().equals(p.getNickname()) && x.getIpAddress().equals(p.getIpAddress()))
                .forEach(PeerInfo::updateLastSeen);
            peersListView.refresh();
        }
        updateUI();
    }

    private void onPeerLost(PeerInfo p) {
        peers.remove(p);
        log("👋 Ушёл: " + p.getNickname());
        updateUI();
    }

    // ── утилиты ──────────────────────────────────────────────────────
    private String buildMemberJson() {
        StringBuilder sb = new StringBuilder("[");
        sb.append("\"").append(myNickname).append("\"");
        for (ConferenceMixer.ParticipantInfo pi : mixer.getParticipants()) {
            if (!"LOCAL".equals(pi.nickname))
                sb.append(",\"").append(pi.nickname).append("\"");
        }
        sb.append("]");
        return sb.toString();
    }

    private String extractHostIp() {
        // Определяем IP хоста из уже подключённого tcp-клиента через discovery
        return peers.stream()
            .filter(p -> !p.getNickname().equals(myNickname))
            .filter(p -> p.getTcpPort() == Integer.parseInt(localPortField.getText().trim()) || true)
            .map(PeerInfo::getIpAddress)
            .findFirst()
            .orElse("127.0.0.1");
    }

    private void updateUI() {
        boolean canListen = !listening;
        startServerBtn.setDisable(inConf || !listening);
        joinBtn.setDisable(inConf || !listening || peers.isEmpty());
        leaveBtn.setDisable(!inConf);
        pttButton.setDisable(!inConf);
        nicknameField.setDisable(listening);
        localPortField.setDisable(listening);
    }

    private void log(String msg) {
        Platform.runLater(() -> statusArea.appendText(msg + "\n"));
    }

    private void alert(String title, String content) {
        Alert a = new Alert(Alert.AlertType.WARNING);
        a.setTitle(title); a.setHeaderText(null); a.setContentText(content);
        a.showAndWait();
    }

    public void shutdown() {
        if (discovery  != null) discovery.stop();
        stopHost();
        stopClient();
    }
}
