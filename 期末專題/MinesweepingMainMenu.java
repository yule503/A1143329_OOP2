import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.*;

/**
 * 踩地雷好朋友 - 主選單與連線大廳控制器
 * 整合：輸入 #ID 或 IP 直接加好友 (免同 Wi-Fi)、微軟正黑體放大字體引擎、輪到玩家黃色加粗外框高亮、LV.1 經驗值升級系統、設定頁進度條
 */
public class MinesweepingMainMenu extends JFrame {
    private static final String CONFIG_FILE = "player_profile.properties";
    private static final int TCP_SERVER_PORT = 2525;
    private static final int UDP_DISCOVERY_PORT = 2526;
    private static final String CLOUD_LOBBY_TOPIC = "minesweeping_friends/global_lobby_v3";

    // 玩家本地資料與歷史累積戰績（含經驗值與等級）
    String playerId;
    String nickname;
    private String connectedHostIp = "搜尋中...";
    private int bgmVolume = 80;
    private int sfxVolume = 100;
    int totalScore = 0;
    private int totalWins = 0;
    int playerLevel = 1;
    int currentExp = 0;
    private final List<String> friendIds = new ArrayList<>();

    // 計算升至下一級所需經驗值：LV1->2 需 100，之後每級 +50
    public static int getExpRequiredForLevel(int level) {
        return 100 + Math.max(0, level - 1) * 50;
    }

    // 計算本局可獲得的經驗值
    public int calculateEarnedExp(int matchScore, boolean won, GameModeType mode) {
        int baseExp = Math.max(15, matchScore / 2);
        int winBonus = won ? 60 : 0;
        int modeBonus = (mode != null && mode != GameModeType.SINGLE_1P) ? 25 : 0;
        return baseExp + winBonus + modeBonus;
    }

    private final Map<String, PlayerRecord> leaderboardMap = new ConcurrentHashMap<>();

    // 網路連線元件（區網 TCP/UDP + 跨網雲端中繼雙軌同步）
    private Socket socket;
    private PrintWriter out;
    private volatile boolean isConnected = false;
    private volatile boolean isCloudConnected = false;
    private volatile boolean pendingAutoAddHostFromIp = false;
    private CloudRelayBridge cloudBridge;
    private Runnable friendsRefreshCallback = null;

    final List<String> realChatHistory = new ArrayList<>();
    private final Map<String, String> onlinePlayersMap = new ConcurrentHashMap<>();
    private final Map<String, Long> playerLastSeenMap = new ConcurrentHashMap<>();
    private JTextArea activeChatArea;

    // 多人房間與即時對戰同步狀態
    volatile ActiveRoomInfo currentOpenRoom = null;
    volatile boolean isRoomHost = false;
    private Runnable roomLobbyRefreshCallback = null;
    private JDialog activeRoomLobbyDialog = null;
    MinesweepingGameFrame activeGameFrame = null;

    final PetInfo[] pets = {
        new PetInfo("NYAN", "NYAN MASTER", 0),
        new PetInfo("BATTY", "NIGHT WING", 1),
        new PetInfo("BOO", "SPOOKY PAL", 2),
        new PetInfo("SPIDEY", "WEB WEAVER", 3),
        new PetInfo("HOOT", "WISE OWL", 4)
    };
    private int currentPetIndex = 0;

    private PixelTextLabel titleBannerLabel;
    private PixelTextLabel onlineLabel;
    private PixelTextLabel welcomeLabel;
    private PixelTextLabel statusBannerLabel;
    private MainStagePanel stagePanel;

    public MinesweepingMainMenu() {
        loadOrCreatePlayerProfile();
        PixelSoundEngine.setBgmVolume(bgmVolume);
        PixelSoundEngine.setSfxVolume(sfxVolume);
        PixelSoundEngine.switchBgmTrack(PixelSoundEngine.BgmTrack.LOBBY);
        PixelSoundEngine.startHalloweenBgm();

        setTitle("MINESWEEPING");
        setSize(1280, 800);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLocationRelativeTo(null);
        setResizable(true);
        setExtendedState(JFrame.MAXIMIZED_BOTH);

        PixelBackgroundPanel rootPanel = new PixelBackgroundPanel();
        rootPanel.setLayout(new BorderLayout(12, 10));
        rootPanel.setBorder(BorderFactory.createEmptyBorder(12, 18, 14, 18));

        rootPanel.add(createTopBar(), BorderLayout.NORTH);
        rootPanel.add(createCenterArea(), BorderLayout.CENTER);
        rootPanel.add(createBottomMenu(), BorderLayout.SOUTH);

        setContentPane(rootPanel);
        autoDiscoverAndConnect();
        startCloudRelayBridge();
    }

    // ==================== 玩家資料與歷史累積積分/等級永久記憶機制 ====================
    private void loadOrCreatePlayerProfile() {
        Properties props = new Properties();
        File file = new File(CONFIG_FILE);
        if (file.exists()) {
            try (FileInputStream in = new FileInputStream(file)) {
                props.load(in);
                playerId = props.getProperty("playerId");
                nickname = props.getProperty("nickname", "Player");
                bgmVolume = Integer.parseInt(props.getProperty("bgmVolume", "80"));
                sfxVolume = Integer.parseInt(props.getProperty("sfxVolume", "100"));
                totalScore = Integer.parseInt(props.getProperty("totalScore", "0"));
                totalWins = Integer.parseInt(props.getProperty("totalWins", "0"));
                playerLevel = Math.max(1, Integer.parseInt(props.getProperty("playerLevel", "1")));
                currentExp = Math.max(0, Integer.parseInt(props.getProperty("currentExp", "0")));

                String savedFriends = props.getProperty("friends", "");
                if (!savedFriends.isEmpty()) {
                    for (String id : savedFriends.split(",")) {
                        if (!id.trim().isEmpty()) friendIds.add(id.trim());
                    }
                }

                String cachedBoard = props.getProperty("cachedLeaderboard", "");
                if (!cachedBoard.isEmpty()) {
                    for (String entry : cachedBoard.split(";")) {
                        String[] parts = entry.split(":");
                        if (parts.length == 4) {
                            String cid = parts[0].trim();
                            String cname = parts[1].trim();
                            int cscore = Integer.parseInt(parts[2].trim());
                            int cwins = Integer.parseInt(parts[3].trim());
                            leaderboardMap.put(cid, new PlayerRecord(cid, cname, cscore, cwins, false));
                        }
                    }
                }
                leaderboardMap.put(playerId, new PlayerRecord(playerId, nickname, totalScore, totalWins, true));
                onlinePlayersMap.put(playerId, nickname);
                playerLastSeenMap.put(playerId, System.currentTimeMillis());
                return;
            } catch (Exception ignored) {}
        }

        int randomNum = 1000 + new Random().nextInt(9000);
        playerId = "#" + randomNum;
        nickname = "Player" + randomNum;
        totalScore = 0;
        totalWins = 0;
        playerLevel = 1;
        currentExp = 0;
        leaderboardMap.put(playerId, new PlayerRecord(playerId, nickname, totalScore, totalWins, true));
        onlinePlayersMap.put(playerId, nickname);
        playerLastSeenMap.put(playerId, System.currentTimeMillis());
        savePlayerProfile();
    }

    private void savePlayerProfile() {
        leaderboardMap.put(playerId, new PlayerRecord(playerId, nickname, totalScore, totalWins, true));
        List<String> cachedEntries = new ArrayList<>();
        for (PlayerRecord rec : leaderboardMap.values()) {
            String safeName = rec.name.replace(":", "_").replace(";", "_");
            cachedEntries.add(rec.id + ":" + safeName + ":" + rec.totalScore + ":" + rec.totalWins);
        }

        Properties props = new Properties();
        props.setProperty("playerId", playerId);
        props.setProperty("nickname", nickname);
        props.setProperty("bgmVolume", String.valueOf(bgmVolume));
        props.setProperty("sfxVolume", String.valueOf(sfxVolume));
        props.setProperty("totalScore", String.valueOf(totalScore));
        props.setProperty("totalWins", String.valueOf(totalWins));
        props.setProperty("playerLevel", String.valueOf(playerLevel));
        props.setProperty("currentExp", String.valueOf(currentExp));
        props.setProperty("friends", String.join(",", friendIds));
        props.setProperty("cachedLeaderboard", String.join(";", cachedEntries));
        try (FileOutputStream out = new FileOutputStream(CONFIG_FILE)) {
            props.store(out, "Minesweeping Friends Player Profile");
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    boolean recordMatchResultAndSync(int matchScore, boolean won, int earnedExp) {
        totalScore += Math.max(0, matchScore);
        if (won) totalWins += 1;

        int oldLevel = playerLevel;
        currentExp += Math.max(0, earnedExp);
        while (currentExp >= getExpRequiredForLevel(playerLevel)) {
            currentExp -= getExpRequiredForLevel(playerLevel);
            playerLevel++;
        }

        savePlayerProfile();
        broadcastMyStats();
        if (titleBannerLabel != null) {
            updatePetDisplay();
        }
        return playerLevel > oldLevel;
    }

    private void broadcastMyStats() {
        sendNetworkMessage("HELLO|" + playerId + "|" + nickname);
        sendNetworkMessage("STATS|" + playerId + "|" + nickname + "|" + totalScore + "|" + totalWins);
    }

    private static String getLocalLanIp() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp()) continue;
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }

    // ==================== 跨網雲端中繼啟動與心跳 ====================
    private void startCloudRelayBridge() {
        String cid = "MSF_" + playerId.replace("#", "") + "_" + (1000 + new Random().nextInt(9000));
        cloudBridge = new CloudRelayBridge(
            cid,
            CLOUD_LOBBY_TOPIC,
            payload -> {
                if (payload.startsWith("CLOUD|")) {
                    String[] seg = payload.split("\\|", 3);
                    if (seg.length == 3 && !seg[1].equals(playerId)) {
                        handleServerMessage(seg[2], true);
                    }
                }
            },
            () -> SwingUtilities.invokeLater(() -> {
                isCloudConnected = true;
                updateOnlineCounterLabel();
                broadcastMyStats();
            })
        );
        cloudBridge.start();

        // 定期發送在線心跳並清理逾時離線狀態
        javax.swing.Timer heartbeatTimer = new javax.swing.Timer(7000, e -> {
            long now = System.currentTimeMillis();
            onlinePlayersMap.put(playerId, nickname);
            playerLastSeenMap.put(playerId, now);

            playerLastSeenMap.entrySet().removeIf(entry -> {
                if (!entry.getKey().equals(playerId) && now - entry.getValue() > 22000) {
                    onlinePlayersMap.remove(entry.getKey());
                    return true;
                }
                return false;
            });
            for (PlayerRecord rec : leaderboardMap.values()) {
                rec.online = onlinePlayersMap.containsKey(rec.id);
            }
            updateOnlineCounterLabel();
            broadcastMyStats();
            if (friendsRefreshCallback != null) {
                friendsRefreshCallback.run();
            }
        });
        heartbeatTimer.start();
    }

    private void updateOnlineCounterLabel() {
        int onlineFriends = 0;
        for (String fid : friendIds) {
            if (!fid.equals(playerId) && onlinePlayersMap.containsKey(fid)) {
                onlineFriends++;
            }
        }
        if (onlineLabel != null) {
            onlineLabel.setText("FRIENDS ONLINE: " + onlineFriends);
            onlineLabel.setForeground(onlineFriends > 0 ? PixelTheme.COL_ACCENT_CYAN : PixelTheme.COL_ACCENT_GOLD);
        }
    }

    // ==================== UDP 自動探索區網主機 + 手動 IP 連線支援 ====================
    private volatile boolean manualConnectMode = false;

    private void autoDiscoverAndConnect() {
        manualConnectMode = false;
        new Thread(() -> {
            SwingUtilities.invokeLater(() -> {
                onlineLabel.setText("SCANNING LAN...");
                onlineLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
            });
            String foundServerIp = discoverServerViaUdp(1200);
            if (foundServerIp != null) {
                connectedHostIp = foundServerIp;
                connectToTcpServer(foundServerIp);
            } else {
                startEmbeddedServer();
                startUdpDiscoveryResponder();
                connectedHostIp = getLocalLanIp() + " (本機為主機)";
                connectToTcpServer("127.0.0.1");
            }
        }).start();
    }

    private void connectManualIp(String targetIp) {
        manualConnectMode = true;
        new Thread(() -> {
            SwingUtilities.invokeLater(() -> {
                onlineLabel.setText("CONNECTING...");
                onlineLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
            });
            connectedHostIp = targetIp;
            connectToTcpServer(targetIp);
        }).start();
    }

    void sendNetworkMessage(String raw) {
        // 單人模式不對外廣播對局操作封包，避免干擾其他玩家或被誤同步
        if (activeGameFrame != null && activeGameFrame.mode == GameModeType.SINGLE_1P) {
            if (raw.startsWith("INIT_BOARD|") || raw.startsWith("ACT_") || raw.startsWith("TURN_NEXT|")) {
                return;
            }
        }
        if (isConnected && out != null) {
            out.println(raw);
        }
        if (cloudBridge != null) {
            cloudBridge.publishAsync("CLOUD|" + playerId + "|" + raw);
        }
    }

    private String discoverServerViaUdp(int timeoutMs) {
        try (DatagramSocket udpSocket = new DatagramSocket()) {
            udpSocket.setBroadcast(true);
            udpSocket.setSoTimeout(timeoutMs);
            byte[] sendData = "DISCOVER_MINESWEEP_SERVER".getBytes("UTF-8");

            try {
                DatagramPacket sendPacket = new DatagramPacket(sendData, sendData.length,
                    InetAddress.getByName("255.255.255.255"), UDP_DISCOVERY_PORT);
                udpSocket.send(sendPacket);
            } catch (Exception ignored) {}

            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (networkInterface.isLoopback() || !networkInterface.isUp()) continue;
                for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                    InetAddress broadcast = interfaceAddress.getBroadcast();
                    if (broadcast != null) {
                        try {
                            DatagramPacket packet = new DatagramPacket(sendData, sendData.length,
                                broadcast, UDP_DISCOVERY_PORT);
                            udpSocket.send(packet);
                        } catch (Exception ignored) {}
                    }
                }
            }

            byte[] recvBuf = new byte[256];
            DatagramPacket receivePacket = new DatagramPacket(recvBuf, recvBuf.length);
            udpSocket.receive(receivePacket);
            String response = new String(receivePacket.getData(), 0, receivePacket.getLength(), "UTF-8").trim();
            if ("MINESWEEP_SERVER_HERE".equals(response)) {
                return receivePacket.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static volatile boolean udpResponderRunning = false;

    private static void startUdpDiscoveryResponder() {
        if (udpResponderRunning) return;
        udpResponderRunning = true;
        new Thread(() -> {
            try (DatagramSocket socket = new DatagramSocket(UDP_DISCOVERY_PORT, InetAddress.getByName("0.0.0.0"))) {
                socket.setBroadcast(true);
                byte[] recvBuf = new byte[256];
                while (true) {
                    DatagramPacket packet = new DatagramPacket(recvBuf, recvBuf.length);
                    socket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength(), "UTF-8").trim();
                    if ("DISCOVER_MINESWEEP_SERVER".equals(msg)) {
                        byte[] reply = "MINESWEEP_SERVER_HERE".getBytes("UTF-8");
                        DatagramPacket replyPacket = new DatagramPacket(reply, reply.length,
                            packet.getAddress(), packet.getPort());
                        socket.send(replyPacket);
                    }
                }
            } catch (Exception ignored) {}
        }).start();
    }

    private void connectToTcpServer(String ip) {
        new Thread(() -> {
            try {
                if (socket != null && !socket.isClosed()) socket.close();
                socket = new Socket();
                socket.connect(new InetSocketAddress(ip, TCP_SERVER_PORT), 2500);
                out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), "UTF-8"), true);
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
                isConnected = true;
                out.println("HELLO|" + playerId + "|" + nickname);
                broadcastMyStats();

                SwingUtilities.invokeLater(this::updateOnlineCounterLabel);

                String line;
                while ((line = in.readLine()) != null) {
                    handleServerMessage(line);
                }
            } catch (Exception e) {
                isConnected = false;
                if (manualConnectMode) {
                    pendingAutoAddHostFromIp = false;
                    SwingUtilities.invokeLater(() ->
                        showPixelAlert("連線失敗", "無法連線至主機 IP：" + ip + "\n請確認房主已開啟遊戲，或改用對方的 4 位數 #ID 直接加入好友！")
                    );
                    manualConnectMode = false;
                }
                try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
                autoDiscoverAndConnect();
            }
        }).start();
    }

    private void handleServerMessage(String msg) {
        handleServerMessage(msg, false);
    }

    private void handleServerMessage(String msg, boolean fromCloud) {
        String[] parts = msg.split("\\|", 8);
        SwingUtilities.invokeLater(() -> {
            switch (parts[0]) {
                case "HELLO":
                    if (parts.length >= 3) {
                        String hid = parts[1];
                        String hname = parts[2];
                        boolean newlyDiscovered = !onlinePlayersMap.containsKey(hid);
                        onlinePlayersMap.put(hid, hname);
                        playerLastSeenMap.put(hid, System.currentTimeMillis());

                        PlayerRecord existing = leaderboardMap.get(hid);
                        if (existing == null) {
                            leaderboardMap.put(hid, new PlayerRecord(hid, hname, 0, 0, true));
                        } else {
                            existing.name = hname;
                            existing.online = true;
                        }
                        updateOnlineCounterLabel();

                        // 只有「手動輸入 IP 建立 TCP 直連」時才自動加入該主機，不接受雲端廣播誤加
                        if (pendingAutoAddHostFromIp && !fromCloud && !hid.equals(playerId)) {
                            pendingAutoAddHostFromIp = false;
                            if (!friendIds.contains(hid)) {
                                friendIds.add(hid);
                            }
                            savePlayerProfile();
                            updateOnlineCounterLabel();
                            PixelSoundEngine.playSuccessSfx();
                            showPixelAlert("IP 連線並加好友成功！", "已連上主機並加入好友：\n" + hname + " (" + hid + ")");
                        }

                        if (friendsRefreshCallback != null) {
                            friendsRefreshCallback.run();
                        }
                        if (newlyDiscovered && !hid.equals(playerId)) {
                            broadcastMyStats();
                        }
                    }
                    break;
                case "FRIEND_NOTIFY":
                    // 不再自動把對方加進 friendIds，僅更新對方資訊並在橫幅提示
                    if (parts.length >= 4 && parts[3].equals(playerId)) {
                        String fromId = parts[1];
                        String fromName = parts[2];
                        onlinePlayersMap.put(fromId, fromName);
                        playerLastSeenMap.put(fromId, System.currentTimeMillis());
                        PlayerRecord rec = leaderboardMap.get(fromId);
                        if (rec == null) {
                            leaderboardMap.put(fromId, new PlayerRecord(fromId, fromName, 0, 0, true));
                        } else {
                            rec.name = fromName;
                            rec.online = true;
                        }
                        if (!friendIds.contains(fromId)) {
                            statusBannerLabel.setText(fromName + " (" + fromId + ") ADDED YOU! ENTER ID TO ADD BACK.");
                            statusBannerLabel.setForeground(PixelTheme.COL_ACCENT_CYAN);
                        }
                        if (friendsRefreshCallback != null) {
                            friendsRefreshCallback.run();
                        }
                    }
                    break;
                case "PLAYERS":
                    if (parts.length > 1 && !parts[1].isEmpty()) {
                        for (String entry : parts[1].split(",")) {
                            String[] kv = entry.split(":");
                            if (kv.length == 2) {
                                onlinePlayersMap.put(kv[0], kv[1]);
                                playerLastSeenMap.put(kv[0], System.currentTimeMillis());
                                PlayerRecord existing = leaderboardMap.get(kv[0]);
                                if (existing == null) {
                                    leaderboardMap.put(kv[0], new PlayerRecord(kv[0], kv[1], 0, 0, true));
                                } else {
                                    existing.name = kv[1];
                                    existing.online = true;
                                }
                                if (pendingAutoAddHostFromIp && !fromCloud && !kv[0].equals(playerId)) {
                                    pendingAutoAddHostFromIp = false;
                                    if (!friendIds.contains(kv[0])) {
                                        friendIds.add(kv[0]);
                                    }
                                    savePlayerProfile();
                                    PixelSoundEngine.playSuccessSfx();
                                    showPixelAlert("IP 連線並加好友成功！", "已連上主機並加入好友：\n" + kv[1] + " (" + kv[0] + ")");
                                }
                            }
                        }
                    }
                    for (PlayerRecord rec : leaderboardMap.values()) {
                        rec.online = onlinePlayersMap.containsKey(rec.id) || rec.id.equals(playerId);
                    }
                    updateOnlineCounterLabel();
                    if (friendsRefreshCallback != null) {
                        friendsRefreshCallback.run();
                    }
                    break;
                case "STATS":
                    if (parts.length >= 5) {
                        String sid = parts[1];
                        String sname = parts[2];
                        int sscore = Integer.parseInt(parts[3]);
                        int swins = Integer.parseInt(parts[4]);
                        onlinePlayersMap.put(sid, sname);
                        playerLastSeenMap.put(sid, System.currentTimeMillis());
                        PlayerRecord prev = leaderboardMap.get(sid);
                        if (prev != null) {
                            sscore = Math.max(sscore, prev.totalScore);
                            swins = Math.max(swins, prev.totalWins);
                        }
                        leaderboardMap.put(sid, new PlayerRecord(sid, sname, sscore, swins, true));
                        updateOnlineCounterLabel();
                        if (friendsRefreshCallback != null) {
                            friendsRefreshCallback.run();
                        }
                        if (!sid.equals(playerId)) {
                            savePlayerProfile();
                        }
                    }
                    break;
                case "CHAT":
                    if (parts.length >= 3) {
                        String formatted = "[" + parts[1] + "]: " + parts[2];
                        realChatHistory.add(formatted);
                        if (activeChatArea != null) {
                            activeChatArea.append(formatted + "\n");
                        }
                        if (activeGameFrame != null) {
                            activeGameFrame.onRemoteChatMessage(formatted);
                        }
                    }
                    break;
                case "ROOM_OPEN":
                    if (parts.length >= 7) {
                        ActiveRoomInfo info = new ActiveRoomInfo();
                        info.hostId = parts[1];
                        info.hostName = parts[2];
                        info.mode = GameModeType.valueOf(parts[3]);
                        info.rows = Integer.parseInt(parts[4]);
                        info.cols = Integer.parseInt(parts[5]);
                        info.mines = Integer.parseInt(parts[6]);
                        info.members.add(new RoomMember(info.hostId, info.hostName, 0));
                        currentOpenRoom = info;
                        if (!info.hostId.equals(playerId)) {
                            statusBannerLabel.setText("ROOM OPEN BY " + info.hostName + "! CLICK PLAY MODES TO JOIN!");
                            statusBannerLabel.setForeground(PixelTheme.COL_ACCENT_CYAN);
                            PixelSoundEngine.playSuccessSfx();
                        }
                    }
                    break;
                case "ROOM_JOIN":
                    if (parts.length >= 4 && isRoomHost && currentOpenRoom != null) {
                        String jId = parts[1];
                        String jName = parts[2];
                        int jPet = Integer.parseInt(parts[3]);
                        boolean exists = false;
                        for (RoomMember m : currentOpenRoom.members) {
                            if (m.id.equals(jId)) { exists = true; break; }
                        }
                        if (!exists && currentOpenRoom.members.size() < currentOpenRoom.mode.maxPlayers) {
                            currentOpenRoom.members.add(new RoomMember(jId, jName, jPet));
                            PixelSoundEngine.playSuccessSfx();
                        }
                        broadcastRoomSync();
                    }
                    break;
                case "ROOM_SYNC":
                    if (parts.length >= 6) {
                        ActiveRoomInfo info = new ActiveRoomInfo();
                        info.mode = GameModeType.valueOf(parts[1]);
                        info.rows = Integer.parseInt(parts[2]);
                        info.cols = Integer.parseInt(parts[3]);
                        info.mines = Integer.parseInt(parts[4]);
                        for (String item : parts[5].split(",")) {
                            String[] seg = item.split(":");
                            if (seg.length == 3) {
                                info.members.add(new RoomMember(seg[0], seg[1], Integer.parseInt(seg[2])));
                            }
                        }
                        if (!info.members.isEmpty()) {
                            info.hostId = info.members.get(0).id;
                            info.hostName = info.members.get(0).name;
                        }
                        currentOpenRoom = info;
                        if (roomLobbyRefreshCallback != null) {
                            roomLobbyRefreshCallback.run();
                        }
                    }
                    break;
                case "ROOM_CLOSE":
                    currentOpenRoom = null;
                    isRoomHost = false;
                    statusBannerLabel.setText("CROSS-NETWORK & LAN READY | ADD FRIENDS BY #ID OR IP!");
                    statusBannerLabel.setForeground(Color.WHITE);
                    if (activeRoomLobbyDialog != null && activeRoomLobbyDialog.isShowing()) {
                        activeRoomLobbyDialog.dispose();
                        showPixelAlert("房間已關閉", "房主已解散多人遊戲房間。");
                    }
                    break;
                case "GAME_START":
                    if (parts.length >= 8) {
                        GameModeType m = GameModeType.valueOf(parts[1]);
                        int r = Integer.parseInt(parts[2]);
                        int c = Integer.parseInt(parts[3]);
                        int mineCnt = Integer.parseInt(parts[4]);
                        long seed = Long.parseLong(parts[5]);
                        boolean fillBots = Boolean.parseBoolean(parts[6]);
                        List<RoomMember> roster = new ArrayList<>();
                        for (String item : parts[7].split(",")) {
                            String[] seg = item.split(":");
                            if (seg.length == 3) {
                                roster.add(new RoomMember(seg[0], seg[1], Integer.parseInt(seg[2])));
                            }
                        }
                        boolean amIInRoom = false;
                        for (RoomMember rm : roster) {
                            if (rm.id.equals(playerId)) { amIInRoom = true; break; }
                        }
                        if (amIInRoom) {
                            if (activeRoomLobbyDialog != null && activeRoomLobbyDialog.isShowing()) {
                                activeRoomLobbyDialog.dispose();
                            }
                            startSynchronizedGameFrame(m, r, c, mineCnt, seed, fillBots, roster);
                        }
                    }
                    break;
                case "INIT_BOARD":
                    if (activeGameFrame != null && parts.length >= 3) {
                        activeGameFrame.onRemoteInitBoard(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                    }
                    break;
                case "ACT_REVEAL":
                    if (activeGameFrame != null && parts.length >= 4) {
                        activeGameFrame.onRemoteReveal(parts[1], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                    }
                    break;
                case "ACT_FLAG":
                    if (activeGameFrame != null && parts.length >= 5) {
                        activeGameFrame.onRemoteFlag(parts[1], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]), Boolean.parseBoolean(parts[4]));
                    }
                    break;
                case "ACT_CHORD":
                    if (activeGameFrame != null && parts.length >= 4) {
                        activeGameFrame.onRemoteChord(parts[1], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                    }
                    break;
                case "ACT_ITEM":
                    if (activeGameFrame != null && parts.length >= 6) {
                        activeGameFrame.onRemoteItem(parts[1], GameItemType.valueOf(parts[2]), parts[3], Integer.parseInt(parts[4]), Integer.parseInt(parts[5]));
                    }
                    break;
                case "ACT_DROP":
                    if (activeGameFrame != null && parts.length >= 3) {
                        activeGameFrame.onRemoteItemDrop(parts[1], GameItemType.valueOf(parts[2]));
                    }
                    break;
                case "TURN_NEXT":
                    if (activeGameFrame != null && parts.length >= 2) {
                        activeGameFrame.onRemoteTurnNext(Integer.parseInt(parts[1]));
                    }
                    break;
            }
        });
    }

    private void broadcastRoomSync() {
        if (currentOpenRoom == null) return;
        List<String> serialized = new ArrayList<>();
        for (RoomMember m : currentOpenRoom.members) {
            serialized.add(m.id + ":" + m.name + ":" + m.petType);
        }
        sendNetworkMessage("ROOM_SYNC|" + currentOpenRoom.mode.name() + "|" +
            currentOpenRoom.rows + "|" + currentOpenRoom.cols + "|" +
            currentOpenRoom.mines + "|" + String.join(",", serialized));
    }

    // ==================== 1. 頂部連續跑馬燈標題列 ====================
    private JPanel createTopBar() {
        JPanel topBar = new JPanel(new BorderLayout(10, 0));
        topBar.setOpaque(false);
        topBar.setPreferredSize(new Dimension(1100, 56));

        PixelMarqueeLabel gameTitleMarquee = new PixelMarqueeLabel(
            "MINESWEEPING - GAME LOBBY", PixelTheme.COL_ACCENT_ORANGE, PixelTheme.COL_PANEL_BG, 4);
        gameTitleMarquee.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 4));

        onlineLabel = new PixelTextLabel("SCANNING LAN...", PixelTheme.COL_ACCENT_GOLD, PixelTheme.COL_BG_DARK, 3);
        onlineLabel.setPreferredSize(new Dimension(340, 56));
        onlineLabel.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 4));

        topBar.add(gameTitleMarquee, BorderLayout.CENTER);
        topBar.add(onlineLabel, BorderLayout.EAST);
        return topBar;
    }

    // ==================== 2. 中央互動舞台 ====================
    private JPanel createCenterArea() {
        JPanel centerContainer = new JPanel(new BorderLayout(10, 8));
        centerContainer.setOpaque(false);

        JPanel splitPanel = new JPanel(new GridLayout(1, 2, 20, 0));
        splitPanel.setOpaque(false);

        stagePanel = new MainStagePanel();
        splitPanel.add(stagePanel);

        JPanel rightControl = new JPanel();
        rightControl.setLayout(new BoxLayout(rightControl, BoxLayout.Y_AXIS));
        rightControl.setOpaque(false);
        rightControl.setBorder(BorderFactory.createEmptyBorder(15, 10, 10, 10));

        titleBannerLabel = new PixelTextLabel(pets[currentPetIndex].title + " (LV. " + playerLevel + ")", PixelTheme.COL_ACCENT_GOLD, PixelTheme.COL_PANEL_BG, 3);
        titleBannerLabel.setMaximumSize(new Dimension(520, 62));
        titleBannerLabel.setPreferredSize(new Dimension(520, 62));
        titleBannerLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        titleBannerLabel.setBorder(PixelTheme.createPixelBorder(new Color(0xB5838D), 5));

        JPanel charViewBox = createCharacterSelectorBox();
        charViewBox.setMaximumSize(new Dimension(520, 230));
        charViewBox.setPreferredSize(new Dimension(520, 230));
        charViewBox.setAlignmentX(Component.CENTER_ALIGNMENT);

        rightControl.add(Box.createVerticalGlue());
        rightControl.add(titleBannerLabel);
        rightControl.add(Box.createVerticalStrut(20));
        rightControl.add(charViewBox);
        rightControl.add(Box.createVerticalGlue());
        splitPanel.add(rightControl);

        JPanel bannerBox = new JPanel(new GridLayout(2, 1));
        bannerBox.setBackground(PixelTheme.COL_PANEL_BG);
        bannerBox.setBorder(PixelTheme.createPixelBorder(new Color(0xB5838D), 4));

        welcomeLabel = new PixelTextLabel("WELCOME BACK, " + nickname + " (" + playerId + ")!", PixelTheme.COL_ACCENT_GOLD, null, 3);
        statusBannerLabel = new PixelTextLabel("CROSS-NETWORK & LAN READY | ADD FRIENDS BY #ID OR IP!", Color.WHITE, null, 2);
        bannerBox.add(welcomeLabel);
        bannerBox.add(statusBannerLabel);

        JPanel bannerWrap = new JPanel(new FlowLayout(FlowLayout.CENTER));
        bannerWrap.setOpaque(false);
        bannerBox.setPreferredSize(new Dimension(860, 74));
        bannerWrap.add(bannerBox);

        centerContainer.add(splitPanel, BorderLayout.CENTER);
        centerContainer.add(bannerWrap, BorderLayout.SOUTH);
        return centerContainer;
    }

    private JPanel createCharacterSelectorBox() {
        JPanel box = new JPanel(new BorderLayout(5, 5));
        box.setBackground(PixelTheme.COL_BG_DARK);
        box.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 6));

        PixelTextLabel header = new PixelTextLabel("CHARACTER VIEW", Color.WHITE, null, 3);
        header.setPreferredSize(new Dimension(400, 30));
        box.add(header, BorderLayout.NORTH);

        JButton prevBtn = createPixelArrowButton("<<");
        JButton nextBtn = createPixelArrowButton(">>");
        prevBtn.addActionListener(e -> switchPet(-1));
        nextBtn.addActionListener(e -> switchPet(1));

        JPanel miniIconsPanel = new JPanel(new GridLayout(1, 4, 4, 0));
        miniIconsPanel.setOpaque(false);
        for (int i = 1; i <= 4; i++) {
            final int petIdx = i;
            PetMiniIcon icon = new PetMiniIcon(i);
            icon.setCursor(new Cursor(Cursor.HAND_CURSOR));
            icon.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    PixelSoundEngine.playClickSfx();
                    currentPetIndex = petIdx;
                    updatePetDisplay();
                }
            });
            miniIconsPanel.add(icon);
        }

        box.add(prevBtn, BorderLayout.WEST);
        box.add(miniIconsPanel, BorderLayout.CENTER);
        box.add(nextBtn, BorderLayout.EAST);
        return box;
    }

    private JButton createPixelArrowButton(final String arrowText) {
        JButton btn = new JButton() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g;
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                int tw = PixelBitmapFont.getTextWidth(arrowText, 3);
                int th = 5 * 3;
                PixelBitmapFont.drawPixelText(g2, arrowText, (getWidth() - tw) / 2, (getHeight() - th) / 2, 3, PixelTheme.COL_ACCENT_GOLD, PixelTheme.COL_BORDER_OUTER);
            }
        };
        btn.setPreferredSize(new Dimension(48, 80));
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setCursor(new Cursor(Cursor.HAND_CURSOR));
        return btn;
    }

    private void switchPet(int delta) {
        PixelSoundEngine.playClickSfx();
        currentPetIndex = (currentPetIndex + delta + pets.length) % pets.length;
        updatePetDisplay();
    }

    private void updatePetDisplay() {
        PetInfo p = pets[currentPetIndex];
        titleBannerLabel.setText(p.title + " (LV. " + playerLevel + ")");
        stagePanel.setPetType(p.type);
        stagePanel.repaint();
    }

    // ==================== 3. 底部五大放大版黑框像素功能選單 ====================
    private JPanel createBottomMenu() {
        JPanel menuPanel = new JPanel(new GridLayout(1, 5, 16, 0));
        menuPanel.setOpaque(false);
        menuPanel.setPreferredSize(new Dimension(1100, 165));

        String[] labels = {"FRIENDS", "CHAT", "PLAY MODES", "RANKINGS", "SETTINGS"};
        for (int i = 0; i < labels.length; i++) {
            PixelMenuButton btn = new PixelMenuButton(labels[i], i);
            final String actionName = labels[i];
            btn.addActionListener(e -> {
                PixelSoundEngine.playClickSfx();
                handleMenuClick(actionName);
            });
            menuPanel.add(btn);
        }
        return menuPanel;
    }

    private void handleMenuClick(String menuName) {
        switch (menuName) {
            case "FRIENDS": openFriendsPixelDialog(); break;
            case "SETTINGS": openSettingsPixelDialog(); break;
            case "PLAY MODES": openPlayModesPixelDialog(); break;
            case "RANKINGS": openRankingsPixelDialog(); break;
            case "CHAT": openChatPixelDialog(); break;
        }
    }

    private JDialog createBasePixelDialog(String title, int w, int h) {
        JDialog dialog = new JDialog(this, title, true);
        dialog.setSize(w, h);
        dialog.setLocationRelativeTo(this);
        JPanel content = new JPanel(new BorderLayout(10, 10));
        content.setBackground(PixelTheme.COL_BG_DARK);
        content.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_ACCENT_GOLD, 10));
        dialog.setContentPane(content);
        return dialog;
    }

    private void showPixelAlert(String title, String message) {
        JDialog alert = createBasePixelDialog(title, 460, 220);
        JLabel msgLabel = new JLabel("<html><center>" + message.replace("\n", "<br>") + "</center></html>", SwingConstants.CENTER);
        msgLabel.setFont(PixelTheme.getCuteCjkFont(15));
        msgLabel.setForeground(Color.WHITE);

        JButton okBtn = PixelTheme.createCutePixelButton("確定 (OK)", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
        okBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            alert.dispose();
        });

        JPanel btnWrap = new JPanel();
        btnWrap.setOpaque(false);
        btnWrap.add(okBtn);
        alert.add(msgLabel, BorderLayout.CENTER);
        alert.add(btnWrap, BorderLayout.SOUTH);
        alert.setVisible(true);
    }

    // ==================== 1. FRIENDS 跨網好友系統（輸入 #ID 或 IP 加好友 + 刪除好友） ====================
    private void openFriendsPixelDialog() {
        JDialog dialog = createBasePixelDialog("FRIENDS LIST - 輸入 #ID 或 IP 加好友", 600, 510);
        JPanel topInfo = new JPanel(new GridLayout(2, 1, 0, 3));
        topInfo.setOpaque(false);

        JLabel myIdLabel = new JLabel("我的專屬 ID：" + playerId + " (" + nickname + " | LV." + playerLevel + ")", SwingConstants.CENTER);
        myIdLabel.setFont(PixelTheme.getCuteCjkFont(17));
        myIdLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);

        String cloudTag = isCloudConnected ? " [跨網雲端已連線]" : "";
        JLabel ipLabel = new JLabel("本機 IP：" + getLocalLanIp() + cloudTag + "（僅在手動輸入 #ID 或 IP 時加入）", SwingConstants.CENTER);
        ipLabel.setFont(PixelTheme.getCuteCjkFont(13));
        ipLabel.setForeground(PixelTheme.COL_ACCENT_CYAN);

        topInfo.add(myIdLabel);
        topInfo.add(ipLabel);
        dialog.add(topInfo, BorderLayout.NORTH);

        DefaultListModel<String> listModel = new DefaultListModel<>();
        List<String> displayedFriendIds = new ArrayList<>();
        JList<String> jList = new JList<>(listModel);
        jList.setBackground(PixelTheme.COL_PANEL_BG);
        jList.setForeground(PixelTheme.COL_ACCENT_CYAN);
        jList.setFont(PixelTheme.getCuteCjkFont(15));

        Runnable refreshList = () -> {
            int prevIdx = jList.getSelectedIndex();
            String prevSelectedId = (prevIdx >= 0 && prevIdx < displayedFriendIds.size())
                ? displayedFriendIds.get(prevIdx) : null;

            listModel.clear();
            displayedFriendIds.clear();
            if (friendIds.isEmpty()) {
                listModel.addElement("尚無好友，請在下方輸入朋友的 #ID（如 #4821）或對方 IP 直接加入！");
            } else {
                for (String fid : friendIds) {
                    displayedFriendIds.add(fid);
                    String knownName = onlinePlayersMap.getOrDefault(fid,
                        leaderboardMap.containsKey(fid) ? leaderboardMap.get(fid).name : null);
                    String nameDisplay = (knownName != null && !knownName.equals(fid)) ? knownName + " (" + fid + ")" : fid;
                    if (onlinePlayersMap.containsKey(fid)) {
                        listModel.addElement("● " + nameDisplay + " [線上中]");
                    } else {
                        listModel.addElement("○ " + nameDisplay + " [已加入名單]");
                    }
                }
            }

            // 刷新時保留原本選取的好友
            if (prevSelectedId != null) {
                int restoreIdx = displayedFriendIds.indexOf(prevSelectedId);
                if (restoreIdx >= 0) {
                    jList.setSelectedIndex(restoreIdx);
                }
            }
        };
        refreshList.run();
        friendsRefreshCallback = refreshList;

        JScrollPane scrollPane = new JScrollPane(jList);
        scrollPane.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 2));

        // 刪除好友工具列
        JPanel deleteBar = new JPanel(new BorderLayout(8, 0));
        deleteBar.setOpaque(false);
        JLabel deleteHint = new JLabel("點選上方名單中的好友後，可按右側按鈕刪除");
        deleteHint.setFont(PixelTheme.getCuteCjkFont(13));
        deleteHint.setForeground(new Color(0xCCCCCC));

        JButton deleteBtn = PixelTheme.createCutePixelButton("刪除選取好友", new Color(0xFF595E), Color.WHITE);
        deleteBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            int idx = jList.getSelectedIndex();
            if (idx < 0 || idx >= displayedFriendIds.size()) {
                showPixelAlert("提示", "請先在上方名單中點選一位要刪除的好友！");
                return;
            }
            String targetId = displayedFriendIds.get(idx);
            String knownName = onlinePlayersMap.getOrDefault(targetId,
                leaderboardMap.containsKey(targetId) ? leaderboardMap.get(targetId).name : null);
            String displayName = (knownName != null && !knownName.equals(targetId))
                ? knownName + " (" + targetId + ")" : targetId;
            showDeleteFriendConfirmDialog(dialog, targetId, displayName, refreshList);
        });

        deleteBar.add(deleteHint, BorderLayout.WEST);
        deleteBar.add(deleteBtn, BorderLayout.EAST);

        JPanel centerPanel = new JPanel(new BorderLayout(0, 8));
        centerPanel.setOpaque(false);
        centerPanel.add(scrollPane, BorderLayout.CENTER);
        centerPanel.add(deleteBar, BorderLayout.SOUTH);
        dialog.add(centerPanel, BorderLayout.CENTER);

        JPanel addPanel = new JPanel(new BorderLayout(8, 0));
        addPanel.setOpaque(false);

        JTextField idOrIpInput = new JTextField();
        idOrIpInput.setToolTipText("輸入 4 位數編號（如 #4821）或對方 IP（如 26.12.34.56）");
        idOrIpInput.setFont(PixelTheme.getCuteCjkFont(16));
        idOrIpInput.setBackground(PixelTheme.COL_PANEL_BG);
        idOrIpInput.setForeground(Color.WHITE);
        idOrIpInput.setCaretColor(PixelTheme.COL_ACCENT_GOLD);
        idOrIpInput.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 3));

        Runnable handleAddAction = () -> {
            PixelSoundEngine.playClickSfx();
            String raw = idOrIpInput.getText().trim();
            if (raw.isEmpty()) {
                showPixelAlert("提示", "請輸入好友的 4 位數 #ID（例如：#4821）\n或直接輸入對方的 IP 位址（例如：26.12.34.56）！");
                return;
            }

            // 情況 1：輸入為 IP 位址（支援純 IP 或 IP:#ID 格式）
            String ipPart = raw;
            String attachedId = null;
            if (raw.contains(":#")) {
                String[] split = raw.split(":#", 2);
                ipPart = split[0].trim();
                attachedId = "#" + split[1].trim();
            }

            boolean isIpFormat = "localhost".equalsIgnoreCase(ipPart)
                || ipPart.matches("^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$");

            if (isIpFormat) {
                if ("127.0.0.1".equals(ipPart) || "localhost".equalsIgnoreCase(ipPart) || ipPart.equals(getLocalLanIp())) {
                    showPixelAlert("提示", "這是你自己的本機 IP 喔！\n請輸入好友電腦的 IP 或對方的 #ID。");
                    return;
                }
                if (attachedId != null && attachedId.matches("#\\d{4}") && !attachedId.equals(playerId)) {
                    if (!friendIds.contains(attachedId)) {
                        friendIds.add(attachedId);
                        savePlayerProfile();
                        updateOnlineCounterLabel();
                        refreshList.run();
                    }
                }
                pendingAutoAddHostFromIp = true;
                idOrIpInput.setText("");
                connectManualIp(ipPart);
                showPixelAlert("正在連線好友 IP", "正在連線至 " + ipPart + " ...\n連線成功後將自動把對方加入你的好友名單！");
                return;
            }

            // 情況 2：輸入為 4 位數編號（#4821 或 4821）
            String targetId = raw.startsWith("#") ? raw : "#" + raw;
            if (!targetId.matches("#\\d{4}")) {
                showPixelAlert("格式錯誤", "請輸入 4 位數編號（例如：#4821）\n或有效的 IPv4 位址（例如：26.12.34.56）！");
                return;
            }
            if (targetId.equals(playerId)) {
                showPixelAlert("提示", "不能加自己為好友喔！");
                return;
            }
            if (friendIds.contains(targetId)) {
                showPixelAlert("提示", targetId + " 已經在你的好友名單裡了！");
                return;
            }

            friendIds.add(targetId);
            savePlayerProfile();
            updateOnlineCounterLabel();
            refreshList.run();
            idOrIpInput.setText("");
            PixelSoundEngine.playSuccessSfx();

            // 只通知對方「你加了他」，對方不會被自動加入名單
            sendNetworkMessage("FRIEND_NOTIFY|" + playerId + "|" + nickname + "|" + targetId);

            String friendName = onlinePlayersMap.get(targetId);
            if (friendName != null) {
                showPixelAlert("新增好友成功！", "已直接加入線上好友：\n" + friendName + " (" + targetId + ")");
            } else {
                showPixelAlert("已直接加入好友！", "已將 " + targetId + " 加入好友名單！\n（免同 Wi-Fi，待對方上線後將自動顯示暱稱與在線狀態）");
            }
        };

        JButton addBtn = PixelTheme.createCutePixelButton("+ 直接加好友", PixelTheme.COL_ACCENT_ORANGE, Color.BLACK);
        addBtn.addActionListener(e -> handleAddAction.run());
        idOrIpInput.addActionListener(e -> handleAddAction.run());

        JLabel idTag = new JLabel("輸入 #ID 或 IP:");
        idTag.setFont(PixelTheme.getCuteCjkFont(15));
        idTag.setForeground(Color.WHITE);

        addPanel.add(idTag, BorderLayout.WEST);
        addPanel.add(idOrIpInput, BorderLayout.CENTER);
        addPanel.add(addBtn, BorderLayout.EAST);
        dialog.add(addPanel, BorderLayout.SOUTH);

        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                friendsRefreshCallback = null;
            }
        });
        dialog.setVisible(true);
    }

    private void showDeleteFriendConfirmDialog(JDialog parentDialog, String targetId, String displayName, Runnable refreshList) {
        JDialog confirm = new JDialog(parentDialog, "確認刪除好友", true);
        confirm.setSize(440, 210);
        confirm.setLocationRelativeTo(parentDialog);

        JPanel content = new JPanel(new BorderLayout(10, 10));
        content.setBackground(PixelTheme.COL_BG_DARK);
        content.setBorder(PixelTheme.createPixelBorder(new Color(0xFF595E), 10));

        JLabel msg = new JLabel("<html><center>確定要將 <b>" + displayName + "</b><br>從好友名單中刪除嗎？</center></html>", SwingConstants.CENTER);
        msg.setFont(PixelTheme.getCuteCjkFont(15));
        msg.setForeground(Color.WHITE);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 4));
        btnRow.setOpaque(false);

        JButton confirmBtn = PixelTheme.createCutePixelButton("確認刪除", new Color(0xFF595E), Color.WHITE);
        confirmBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            friendIds.remove(targetId);
            leaderboardMap.remove(targetId);
            savePlayerProfile();
            updateOnlineCounterLabel();
            refreshList.run();
            confirm.dispose();
            showPixelAlert("已刪除", "已將 " + displayName + " 從好友名單移除。");
        });

        JButton cancelBtn = PixelTheme.createCutePixelButton("取消", PixelTheme.COL_PANEL_BG, Color.WHITE);
        cancelBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            confirm.dispose();
        });

        btnRow.add(confirmBtn);
        btnRow.add(cancelBtn);
        content.add(msg, BorderLayout.CENTER);
        content.add(btnRow, BorderLayout.SOUTH);
        confirm.setContentPane(content);
        confirm.setVisible(true);
    }

    // ==================== 2. SETTINGS 設定選單（含個人等級與經驗值進度條） ====================
    private void openSettingsPixelDialog() {
        JDialog dialog = createBasePixelDialog("SETTINGS MENU", 540, 470);
        JPanel tabBar = new JPanel(new GridLayout(1, 2, 10, 0));
        tabBar.setOpaque(false);
        JButton generalTabBtn = PixelTheme.createCutePixelButton("一般與連線設定", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
        JButton audioTabBtn = PixelTheme.createCutePixelButton("音量調整", PixelTheme.COL_PANEL_BG, Color.WHITE);
        tabBar.add(generalTabBtn);
        tabBar.add(audioTabBtn);
        dialog.add(tabBar, BorderLayout.NORTH);

        CardLayout cardLayout = new CardLayout();
        JPanel cardsPanel = new JPanel(cardLayout);
        cardsPanel.setOpaque(false);

        JPanel generalCard = new JPanel(new GridLayout(6, 1, 8, 6));
        generalCard.setOpaque(false);
        generalCard.setBorder(BorderFactory.createEmptyBorder(8, 5, 8, 5));

        JLabel idInfo = new JLabel("我的專屬 ID：" + playerId + "  |  本機 IP：" + getLocalLanIp());
        idInfo.setFont(PixelTheme.getCuteCjkFont(15));
        idInfo.setForeground(PixelTheme.COL_ACCENT_CYAN);

        JPanel levelExpRow = new JPanel(new BorderLayout(10, 0));
        levelExpRow.setOpaque(false);
        JLabel lvBadge = new JLabel("目前等級：LV. " + playerLevel);
        lvBadge.setFont(PixelTheme.getCuteCjkFont(15));
        lvBadge.setForeground(PixelTheme.COL_ACCENT_GOLD);

        int reqExp = getExpRequiredForLevel(playerLevel);
        JProgressBar expBar = new JProgressBar(0, reqExp);
        expBar.setValue(Math.min(currentExp, reqExp));
        expBar.setStringPainted(true);
        expBar.setFont(PixelTheme.getCuteCjkFont(13));
        expBar.setForeground(new Color(0xFF9F1C));
        expBar.setBackground(PixelTheme.COL_PANEL_BG);
        expBar.setBorder(BorderFactory.createLineBorder(PixelTheme.COL_BORDER_LIGHT, 2));
        int percent = (int) Math.round((currentExp * 100.0) / reqExp);
        expBar.setString("EXP: " + currentExp + " / " + reqExp + " (" + percent + "%)");

        levelExpRow.add(lvBadge, BorderLayout.WEST);
        levelExpRow.add(expBar, BorderLayout.CENTER);

        JPanel nameRow = new JPanel(new BorderLayout(8, 0));
        nameRow.setOpaque(false);
        JLabel nameLbl = new JLabel("玩家暱稱：");
        nameLbl.setFont(PixelTheme.getCuteCjkFont(15));
        nameLbl.setForeground(Color.WHITE);

        JTextField nameField = new JTextField(nickname);
        nameField.setFont(PixelTheme.getCuteCjkFont(15));
        nameField.setBackground(PixelTheme.COL_PANEL_BG);
        nameField.setForeground(PixelTheme.COL_ACCENT_GOLD);
        nameField.setCaretColor(Color.WHITE);
        nameField.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 2));
        nameRow.add(nameLbl, BorderLayout.WEST);
        nameRow.add(nameField, BorderLayout.CENTER);

        String netText = (isConnected ? connectedHostIp : "搜尋中...") + (isCloudConnected ? " + 跨網雲端已連線" : "");
        JLabel netStatusLbl = new JLabel("連線狀態：" + netText);
        netStatusLbl.setFont(PixelTheme.getCuteCjkFont(14));
        netStatusLbl.setForeground(PixelTheme.COL_ACCENT_GOLD);

        generalCard.add(idInfo);
        generalCard.add(levelExpRow);
        generalCard.add(nameRow);
        generalCard.add(netStatusLbl);

        JPanel audioCard = new JPanel(new GridLayout(3, 1, 10, 10));
        audioCard.setOpaque(false);
        audioCard.setBorder(BorderFactory.createEmptyBorder(15, 10, 15, 10));

        JLabel bgmLabel = new JLabel("背景音樂音量：" + bgmVolume + "%");
        bgmLabel.setFont(PixelTheme.getCuteCjkFont(16));
        bgmLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
        JSlider bgmSlider = new JSlider(0, 100, bgmVolume);
        bgmSlider.setOpaque(false);
        bgmSlider.addChangeListener(e -> {
            int val = bgmSlider.getValue();
            bgmLabel.setText("背景音樂音量：" + val + "%");
            PixelSoundEngine.setBgmVolume(val);
        });

        JLabel sfxLabel = new JLabel("遊戲按鈕音效音量：" + sfxVolume + "%");
        sfxLabel.setFont(PixelTheme.getCuteCjkFont(16));
        sfxLabel.setForeground(PixelTheme.COL_ACCENT_CYAN);
        JSlider sfxSlider = new JSlider(0, 100, sfxVolume);
        sfxSlider.setOpaque(false);
        sfxSlider.addChangeListener(e -> {
            int val = sfxSlider.getValue();
            sfxLabel.setText("遊戲按鈕音效音量：" + val + "%");
            PixelSoundEngine.setSfxVolume(val);
            if (!sfxSlider.getValueIsAdjusting()) {
                PixelSoundEngine.playClickSfx();
            }
        });

        JPanel bgmBox = new JPanel(new BorderLayout());
        bgmBox.setOpaque(false);
        bgmBox.add(bgmLabel, BorderLayout.NORTH);
        bgmBox.add(bgmSlider, BorderLayout.CENTER);

        JPanel sfxBox = new JPanel(new BorderLayout());
        sfxBox.setOpaque(false);
        sfxBox.add(sfxLabel, BorderLayout.NORTH);
        sfxBox.add(sfxSlider, BorderLayout.CENTER);

        JButton muteBtn = PixelTheme.createCutePixelButton("一鍵靜音 / 恢復音量", PixelTheme.COL_PANEL_BG, PixelTheme.COL_ACCENT_ORANGE);
        muteBtn.addActionListener(e -> {
            if (bgmSlider.getValue() > 0 || sfxSlider.getValue() > 0) {
                bgmSlider.setValue(0);
                sfxSlider.setValue(0);
            } else {
                bgmSlider.setValue(80);
                sfxSlider.setValue(100);
                PixelSoundEngine.playClickSfx();
            }
        });

        audioCard.add(bgmBox);
        audioCard.add(sfxBox);
        audioCard.add(muteBtn);

        cardsPanel.add(generalCard, "GENERAL");
        cardsPanel.add(audioCard, "AUDIO");
        dialog.add(cardsPanel, BorderLayout.CENTER);

        generalTabBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            cardLayout.show(cardsPanel, "GENERAL");
            generalTabBtn.setBackground(PixelTheme.COL_ACCENT_GOLD);
            generalTabBtn.setForeground(Color.BLACK);
            audioTabBtn.setBackground(PixelTheme.COL_PANEL_BG);
            audioTabBtn.setForeground(Color.WHITE);
        });

        audioTabBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            cardLayout.show(cardsPanel, "AUDIO");
            audioTabBtn.setBackground(PixelTheme.COL_ACCENT_GOLD);
            audioTabBtn.setForeground(Color.BLACK);
            generalTabBtn.setBackground(PixelTheme.COL_PANEL_BG);
            generalTabBtn.setForeground(Color.WHITE);
        });

        JButton saveBtn = PixelTheme.createCutePixelButton("儲存並套用設定", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
        saveBtn.addActionListener(e -> {
            PixelSoundEngine.playSuccessSfx();
            String newName = nameField.getText().trim();
            if (!newName.isEmpty()) nickname = newName;
            bgmVolume = bgmSlider.getValue();
            sfxVolume = sfxSlider.getValue();
            PixelSoundEngine.setBgmVolume(bgmVolume);
            PixelSoundEngine.setSfxVolume(sfxVolume);
            savePlayerProfile();
            welcomeLabel.setText("WELCOME BACK, " + nickname + " (" + playerId + ")!");
            broadcastMyStats();
            dialog.dispose();
            showPixelAlert("儲存成功", "設定已儲存並即時同步！");
        });

        dialog.add(saveBtn, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    // ==================== 3. CHAT 真實即時聊天室 ====================
    private void openChatPixelDialog() {
        JDialog dialog = createBasePixelDialog("LIVE CHAT ROOM", 500, 360);
        activeChatArea = new JTextArea();
        activeChatArea.setEditable(false);
        activeChatArea.setBackground(PixelTheme.COL_PANEL_BG);
        activeChatArea.setForeground(Color.WHITE);
        activeChatArea.setFont(PixelTheme.getCuteCjkFont(15));
        activeChatArea.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 4));
        activeChatArea.append("[系統] 已連線至多人即時聊天頻道 (" + connectedHostIp + ")\n");
        for (String h : realChatHistory) {
            activeChatArea.append(h + "\n");
        }

        JPanel bottom = new JPanel(new BorderLayout(5, 0));
        bottom.setOpaque(false);
        JTextField msgInput = new JTextField();
        msgInput.setBackground(PixelTheme.COL_PANEL_BG);
        msgInput.setForeground(PixelTheme.COL_ACCENT_CYAN);
        msgInput.setCaretColor(PixelTheme.COL_ACCENT_GOLD);
        msgInput.setFont(PixelTheme.getCuteCjkFont(15));
        msgInput.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 2));

        Runnable sendAction = () -> {
            String text = msgInput.getText().trim();
            if (text.isEmpty()) return;
            PixelSoundEngine.playClickSfx();
            sendNetworkMessage("CHAT|" + nickname + playerId + "|" + text);
            msgInput.setText("");
        };

        JButton sendBtn = PixelTheme.createCutePixelButton("發送", PixelTheme.COL_ACCENT_CYAN, Color.BLACK);
        sendBtn.addActionListener(e -> sendAction.run());
        msgInput.addActionListener(e -> sendAction.run());

        bottom.add(msgInput, BorderLayout.CENTER);
        bottom.add(sendBtn, BorderLayout.EAST);

        dialog.add(new JScrollPane(activeChatArea), BorderLayout.CENTER);
        dialog.add(bottom, BorderLayout.SOUTH);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) { activeChatArea = null; }
        });
        dialog.setVisible(true);
    }

    // ==================== 4. PLAY MODES (建立多人房間 & 加入好友房間) ====================
    void openPlayModesPixelDialog() {
        boolean hasJoinableRoom = (currentOpenRoom != null && !playerId.equals(currentOpenRoom.hostId));
        JDialog dialog = createBasePixelDialog("SELECT PLAY MODE", 520, hasJoinableRoom ? 420 : 350);

        PixelTextLabel subTitle = new PixelTextLabel("WHICH MODE WOULD YOU LIKE TO PLAY IN?", PixelTheme.COL_ACCENT_CYAN, null, 2);
        subTitle.setPreferredSize(new Dimension(480, 26));
        dialog.add(subTitle, BorderLayout.NORTH);

        JPanel list = new JPanel(new GridLayout(hasJoinableRoom ? 4 : 3, 1, 10, 10));
        list.setOpaque(false);

        if (hasJoinableRoom) {
            ActiveRoomInfo room = currentOpenRoom;
            JButton joinBtn = PixelTheme.createCutePixelButton(
                "★ 加入好友房間：" + room.hostName + " (" + room.mode.zhName + " " + room.rows + "x" + room.cols + ")",
                PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
            joinBtn.addActionListener(e -> {
                PixelSoundEngine.playSuccessSfx();
                dialog.dispose();
                joinFriendRoom(room);
            });
            list.add(joinBtn);
        }

        String[] modes = {
            "單人經典模式 (1P CLASSIC)",
            "雙人回合對戰 (2P TURN BATTLE)",
            "多人大亂鬥 (6P MULTIPLAYER BRAWL)"
        };
        GameModeType[] modeTypes = {
            GameModeType.SINGLE_1P,
            GameModeType.BATTLE_2P,
            GameModeType.COOP_6P
        };

        for (int i = 0; i < modes.length; i++) {
            final String modeLabel = modes[i];
            final GameModeType selectedMode = modeTypes[i];
            JButton btn = PixelTheme.createCutePixelButton(modeLabel, PixelTheme.COL_PANEL_BG, PixelTheme.COL_ACCENT_GOLD);
            btn.addActionListener(e -> {
                PixelSoundEngine.playClickSfx();
                statusBannerLabel.setText("SELECTED: " + modeLabel);
                dialog.dispose();
                openDifficultyPixelDialog(selectedMode);
            });
            list.add(btn);
        }

        dialog.add(list, BorderLayout.CENTER);
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void openDifficultyPixelDialog(GameModeType mode) {
        JDialog dialog = createBasePixelDialog("SELECT DIFFICULTY", 500, 390);
        PixelTextLabel header = new PixelTextLabel("DIFFICULTY - " + mode.shortEn, PixelTheme.COL_ACCENT_CYAN, null, 2);
        header.setPreferredSize(new Dimension(460, 26));
        dialog.add(header, BorderLayout.NORTH);

        JPanel list = new JPanel(new GridLayout(5, 1, 8, 8));
        list.setOpaque(false);

        Object[][] presets = {
            {"簡單 EASY (9x9 | 10地雷)", 9, 9, 10, PixelTheme.COL_ACCENT_CYAN},
            {"普通 NORMAL (12x12 | 22地雷)", 12, 12, 22, PixelTheme.COL_ACCENT_GOLD},
            {"困難 HARD (16x16 | 40地雷)", 16, 16, 40, PixelTheme.COL_ACCENT_ORANGE},
            {"超級困難 SUPER HARD (16x24 | 75地雷)", 16, 24, 75, new Color(0xFF595E)},
            {"自訂邊界 CUSTOM BOARD...", -1, -1, -1, Color.WHITE}
        };

        for (Object[] p : presets) {
            String label = (String) p[0];
            int r = (Integer) p[1];
            int c = (Integer) p[2];
            int m = (Integer) p[3];
            Color fg = (Color) p[4];

            JButton btn = PixelTheme.createCutePixelButton(label, PixelTheme.COL_PANEL_BG, fg);
            btn.addActionListener(e -> {
                PixelSoundEngine.playSuccessSfx();
                dialog.dispose();
                if (r == -1) {
                    openCustomBoardDialog(mode);
                } else {
                    proceedAfterDifficultySelected(mode, r, c, m);
                }
            });
            list.add(btn);
        }

        dialog.add(list, BorderLayout.CENTER);
        dialog.setVisible(true);
    }

    private void openCustomBoardDialog(GameModeType mode) {
        JDialog dialog = createBasePixelDialog("CUSTOM BOARD SIZE", 560, 340);
        JPanel form = new JPanel(new GridLayout(3, 2, 10, 10));
        form.setOpaque(false);
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JTextField rowsField = new JTextField("12");
        JTextField colsField = new JTextField("14");
        JTextField minesField = new JTextField("25");
        for (JTextField tf : new JTextField[]{rowsField, colsField, minesField}) {
            tf.setFont(PixelTheme.getCuteCjkFont(16));
            tf.setBackground(PixelTheme.COL_PANEL_BG);
            tf.setForeground(PixelTheme.COL_ACCENT_GOLD);
            tf.setCaretColor(Color.WHITE);
            tf.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 2));
        }

        JLabel l1 = new JLabel("棋盤列數 Rows (6~20): ");
        JLabel l2 = new JLabel("棋盤行數 Cols (6~28): ");
        JLabel l3 = new JLabel("地雷數量 Mines:");
        for (JLabel l : new JLabel[]{l1, l2, l3}) {
            l.setFont(PixelTheme.getCuteCjkFont(15));
            l.setForeground(Color.WHITE);
        }

        form.add(l1); form.add(rowsField);
        form.add(l2); form.add(colsField);
        form.add(l3); form.add(minesField);

        JButton startBtn = PixelTheme.createCutePixelButton("建立房間 / 開始對局", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
        startBtn.addActionListener(e -> {
            try {
                int r = Math.max(6, Math.min(20, Integer.parseInt(rowsField.getText().trim())));
                int c = Math.max(6, Math.min(28, Integer.parseInt(colsField.getText().trim())));
                int maxMines = r * c - 9;
                int m = Math.max(3, Math.min(maxMines, Integer.parseInt(minesField.getText().trim())));
                PixelSoundEngine.playSuccessSfx();
                dialog.dispose();
                proceedAfterDifficultySelected(mode, r, c, m);
            } catch (NumberFormatException ex) {
                showPixelAlert("輸入錯誤", "請輸入有效的整數數字！");
            }
        });

        dialog.add(form, BorderLayout.CENTER);
        dialog.add(startBtn, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    private void proceedAfterDifficultySelected(GameModeType mode, int rows, int cols, int mines) {
        if (mode == GameModeType.SINGLE_1P) {
            List<RoomMember> solo = new ArrayList<>();
            solo.add(new RoomMember(playerId, nickname, currentPetIndex));
            startSynchronizedGameFrame(mode, rows, cols, mines, System.currentTimeMillis(), false, solo);
        } else {
            openHostRoomLobbyDialog(mode, rows, cols, mines);
        }
    }

    // ==================== 多人房間等待室 ====================
    private void openHostRoomLobbyDialog(GameModeType mode, int rows, int cols, int mines) {
        isRoomHost = true;
        ActiveRoomInfo info = new ActiveRoomInfo();
        info.hostId = playerId;
        info.hostName = nickname;
        info.mode = mode;
        info.rows = rows;
        info.cols = cols;
        info.mines = mines;
        info.members.add(new RoomMember(playerId, nickname, currentPetIndex));
        currentOpenRoom = info;

        sendNetworkMessage("ROOM_OPEN|" + playerId + "|" + nickname + "|" + mode.name() + "|" + rows + "|" + cols + "|" + mines);
        showRoomLobbyDialog(true);
    }

    private void joinFriendRoom(ActiveRoomInfo room) {
        isRoomHost = false;
        boolean alreadyIn = false;
        for (RoomMember m : room.members) {
            if (m.id.equals(playerId)) { alreadyIn = true; break; }
        }
        if (!alreadyIn) {
            room.members.add(new RoomMember(playerId, nickname, currentPetIndex));
            sendNetworkMessage("ROOM_JOIN|" + playerId + "|" + nickname + "|" + currentPetIndex);
        }
        showRoomLobbyDialog(false);
    }

    private void showRoomLobbyDialog(boolean asHost) {
        ActiveRoomInfo room = currentOpenRoom;
        if (room == null) return;

        JDialog dialog = createBasePixelDialog("MULTIPLAYER ROOM LOBBY", 540, 430);
        activeRoomLobbyDialog = dialog;

        JPanel topInfo = new JPanel(new GridLayout(3, 1, 0, 2));
        topInfo.setOpaque(false);

        JLabel modeLbl = new JLabel("模式：" + room.mode.zhName + " (" + room.rows + "x" + room.cols + " / " + room.mines + "地雷)", SwingConstants.CENTER);
        modeLbl.setFont(PixelTheme.getCuteCjkFont(16));
        modeLbl.setForeground(PixelTheme.COL_ACCENT_GOLD);

        JLabel ipLbl = new JLabel("房主本機 IP：" + getLocalLanIp() + "（好友點 PLAY MODES 即可跨網加入）", SwingConstants.CENTER);
        ipLbl.setFont(PixelTheme.getCuteCjkFont(13));
        ipLbl.setForeground(PixelTheme.COL_ACCENT_CYAN);

        JLabel countLbl = new JLabel("", SwingConstants.CENTER);
        countLbl.setFont(PixelTheme.getCuteCjkFont(14));
        countLbl.setForeground(Color.WHITE);

        topInfo.add(modeLbl);
        topInfo.add(ipLbl);
        topInfo.add(countLbl);
        dialog.add(topInfo, BorderLayout.NORTH);

        DefaultListModel<String> memberListModel = new DefaultListModel<>();
        JList<String> memberJList = new JList<>(memberListModel);
        memberJList.setBackground(PixelTheme.COL_PANEL_BG);
        memberJList.setForeground(PixelTheme.COL_ACCENT_CYAN);
        memberJList.setFont(PixelTheme.getCuteCjkFont(16));

        JScrollPane scrollPane = new JScrollPane(memberJList);
        scrollPane.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 4));
        dialog.add(scrollPane, BorderLayout.CENTER);

        roomLobbyRefreshCallback = () -> {
            ActiveRoomInfo r = currentOpenRoom;
            if (r == null) return;
            memberListModel.clear();
            for (int i = 0; i < r.members.size(); i++) {
                RoomMember m = r.members.get(i);
                String role = (i == 0) ? " [房主 HOST]" : " [已準備 READY]";
                memberListModel.addElement("  P" + (i + 1) + "  " + m.name + " (" + m.id + ")" + role);
            }
            countLbl.setText("目前房間人數：" + r.members.size() + " / " + r.mode.maxPlayers + " 人");
        };
        roomLobbyRefreshCallback.run();

        JPanel bottomBar = new JPanel(new BorderLayout(8, 0));
        bottomBar.setOpaque(false);

        JCheckBox fillBotsCheck = new JCheckBox("空位由 AI 機器人補齊", true);
        fillBotsCheck.setOpaque(false);
        fillBotsCheck.setForeground(Color.WHITE);
        fillBotsCheck.setFont(PixelTheme.getCuteCjkFont(14));

        JButton cancelBtn = PixelTheme.createCutePixelButton(asHost ? "解散房間" : "離開房間", PixelTheme.COL_PANEL_BG, new Color(0xFF595E));
        cancelBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            if (asHost) {
                sendNetworkMessage("ROOM_CLOSE|" + playerId);
            }
            currentOpenRoom = null;
            isRoomHost = false;
            dialog.dispose();
        });

        if (asHost) {
            JButton startBtn = PixelTheme.createCutePixelButton("開始對戰 (START GAME)", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
            startBtn.addActionListener(e -> {
                ActiveRoomInfo r = currentOpenRoom;
                if (r == null) return;
                PixelSoundEngine.playSuccessSfx();
                long sharedSeed = System.currentTimeMillis();
                boolean fillBots = fillBotsCheck.isSelected();
                List<String> serialized = new ArrayList<>();
                for (RoomMember m : r.members) {
                    serialized.add(m.id + ":" + m.name + ":" + m.petType);
                }
                String startPacket = "GAME_START|" + r.mode.name() + "|" + r.rows + "|" + r.cols + "|" +
                    r.mines + "|" + sharedSeed + "|" + fillBots + "|" + String.join(",", serialized);
                sendNetworkMessage(startPacket);
                dialog.dispose();
                startSynchronizedGameFrame(r.mode, r.rows, r.cols, r.mines, sharedSeed, fillBots, new ArrayList<>(r.members));
            });
            bottomBar.add(fillBotsCheck, BorderLayout.NORTH);
            bottomBar.add(cancelBtn, BorderLayout.WEST);
            bottomBar.add(startBtn, BorderLayout.CENTER);
        } else {
            JLabel waitLbl = new JLabel("正在等待房主按下「開始對戰」...", SwingConstants.CENTER);
            waitLbl.setFont(PixelTheme.getCuteCjkFont(15));
            waitLbl.setForeground(PixelTheme.COL_ACCENT_GOLD);
            bottomBar.add(cancelBtn, BorderLayout.WEST);
            bottomBar.add(waitLbl, BorderLayout.CENTER);
        }

        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                roomLobbyRefreshCallback = null;
                activeRoomLobbyDialog = null;
            }
        });

        dialog.add(bottomBar, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    private void startSynchronizedGameFrame(GameModeType mode, int rows, int cols, int mines,
                                            long boardSeed, boolean fillBots, List<RoomMember> roster) {
        if (activeGameFrame != null && activeGameFrame.isShowing()) {
            return;
        }
        statusBannerLabel.setText("IN GAME: " + mode.shortEn + " (" + rows + "x" + cols + ")");
        MinesweepingGameFrame gameFrame = new MinesweepingGameFrame(
            this, mode, rows, cols, mines, boardSeed, fillBots, roster);
        activeGameFrame = gameFrame;
        gameFrame.setVisible(true);
        this.setVisible(false);
    }

    // ==================== 5. RANKINGS 大型無水平捲動歷史累積總積分 & 勝場排行榜 ====================
    private void openRankingsPixelDialog() {
        leaderboardMap.put(playerId, new PlayerRecord(playerId, nickname, totalScore, totalWins, true));
        List<PlayerRecord> sortedList = new ArrayList<>();
        Set<String> addedIds = new HashSet<>();
        addedIds.add(playerId);
        sortedList.add(leaderboardMap.get(playerId));
        for (String fid : friendIds) {
            if (addedIds.add(fid)) {
                PlayerRecord rec = leaderboardMap.get(fid);
                if (rec != null) {
                    sortedList.add(rec);
                } else {
                    String fallbackName = onlinePlayersMap.getOrDefault(fid, fid);
                    boolean isOnline = onlinePlayersMap.containsKey(fid);
                    sortedList.add(new PlayerRecord(fid, fallbackName, 0, 0, isOnline));
                }
            }
        }
        sortedList.sort((a, b) -> {
            int cmpScore = Integer.compare(b.totalScore, a.totalScore);
            if (cmpScore != 0) return cmpScore;
            int cmpWins = Integer.compare(b.totalWins, a.totalWins);
            if (cmpWins != 0) return cmpWins;
            return a.id.compareTo(b.id);
        });

        int myRank = 1;
        for (int i = 0; i < sortedList.size(); i++) {
            if (sortedList.get(i).id.equals(playerId)) {
                myRank = i + 1;
                break;
            }
        }

        JDialog dialog = createBasePixelDialog("GLOBAL LEADERBOARD - 歷史累積總積分榜", 920, 650);
        JPanel topHeader = new JPanel(new GridLayout(2, 1, 0, 6));
        topHeader.setOpaque(false);
        topHeader.setBorder(BorderFactory.createEmptyBorder(4, 0, 6, 0));

        PixelTextLabel titlePx = new PixelTextLabel("HALL OF FAME (TOTAL SCORE & WINS)", PixelTheme.COL_ACCENT_GOLD, null, 3);
        titlePx.setPreferredSize(new Dimension(860, 32));

        JLabel myStatsLbl = new JLabel(
            "我的目前排名：#" + myRank + "   |   目前等級：LV." + playerLevel + "   |   累積總積分：" + totalScore + " 分   |   總勝場：" + totalWins + " 勝",
            SwingConstants.CENTER);
        myStatsLbl.setFont(PixelTheme.getCuteCjkFont(16));
        myStatsLbl.setForeground(PixelTheme.COL_ACCENT_CYAN);

        topHeader.add(titlePx);
        topHeader.add(myStatsLbl);
        dialog.add(topHeader, BorderLayout.NORTH);

        JPanel listContainer = new JPanel();
        listContainer.setLayout(new BoxLayout(listContainer, BoxLayout.Y_AXIS));
        listContainer.setBackground(PixelTheme.COL_PANEL_BG);
        listContainer.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        for (int i = 0; i < sortedList.size(); i++) {
            PlayerRecord rec = sortedList.get(i);
            boolean isFirst = (i == 0);
            boolean isMe = rec.id.equals(playerId);

            JPanel row = new JPanel(new BorderLayout(20, 0));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58));
            row.setPreferredSize(new Dimension(820, 58));
            row.setBackground(isFirst ? new Color(0x322D4D) : PixelTheme.COL_BG_DARK);
            row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(isFirst ? PixelTheme.COL_ACCENT_GOLD : (isMe ? PixelTheme.COL_ACCENT_CYAN : new Color(0x4A4E69)), 2),
                BorderFactory.createEmptyBorder(8, 18, 8, 18)
            ));

            String crown = isFirst ? "★ " : "";
            String meMark = isMe ? " (你)" : "";
            String onlineBadge = rec.online ? " [線上]" : " [離線]";

            String nameDisplay = (rec.name != null && !rec.name.equals(rec.id))
                ? rec.name + " (" + rec.id + ")" : rec.id;
            JLabel leftInfo = new JLabel(crown + "#" + (i + 1) + "  " + nameDisplay + meMark + onlineBadge);
            leftInfo.setFont(PixelTheme.getCuteCjkFont(17));
            leftInfo.setForeground(isFirst ? PixelTheme.COL_ACCENT_GOLD : (isMe ? PixelTheme.COL_ACCENT_CYAN : Color.WHITE));

            JLabel rightStats = new JLabel("總積分：" + rec.totalScore + " 分   |   勝場：" + rec.totalWins + " 勝", SwingConstants.RIGHT);
            rightStats.setFont(PixelTheme.getCuteCjkFont(17));
            rightStats.setForeground(isFirst ? PixelTheme.COL_ACCENT_GOLD : PixelTheme.COL_ACCENT_ORANGE);

            row.add(leftInfo, BorderLayout.WEST);
            row.add(rightStats, BorderLayout.EAST);
            listContainer.add(row);
            listContainer.add(Box.createVerticalStrut(8));
        }

        JScrollPane scrollPane = new JScrollPane(listContainer);
        scrollPane.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 2));
        scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getVerticalScrollBar().setUnitIncrement(18);
        dialog.add(scrollPane, BorderLayout.CENTER);

        JButton closeBtn = PixelTheme.createCutePixelButton("關閉排行榜", PixelTheme.COL_ACCENT_ORANGE, Color.BLACK);
        closeBtn.setPreferredSize(new Dimension(200, 44));
        closeBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            dialog.dispose();
        });

        dialog.add(closeBtn, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    // ==================== 內建輕量級多人 TCP 伺服器 ====================
    private static volatile boolean serverRunning = false;

    private static void startEmbeddedServer() {
        if (serverRunning) return;
        serverRunning = true;
        new Thread(() -> {
            Map<PrintWriter, String> clientInfoMap = new ConcurrentHashMap<>();
            Map<String, String> serverStatsMap = new ConcurrentHashMap<>();
            try (ServerSocket serverSocket = new ServerSocket(TCP_SERVER_PORT)) {
                while (true) {
                    Socket client = serverSocket.accept();
                    new Thread(() -> {
                        PrintWriter clientOut = null;
                        try {
                            clientOut = new PrintWriter(new OutputStreamWriter(client.getOutputStream(), "UTF-8"), true);
                            BufferedReader clientIn = new BufferedReader(new InputStreamReader(client.getInputStream(), "UTF-8"));
                            String line;
                            while ((line = clientIn.readLine()) != null) {
                                String[] p = line.split("\\|", 5);
                                if ("HELLO".equals(p[0]) && p.length >= 3) {
                                    clientInfoMap.put(clientOut, p[1] + ":" + p[2]);
                                    broadcastPlayers(clientInfoMap);
                                    for (String cachedStat : serverStatsMap.values()) {
                                        clientOut.println(cachedStat);
                                    }
                                } else if ("STATS".equals(p[0]) && p.length >= 5) {
                                    serverStatsMap.put(p[1], line);
                                    for (PrintWriter w : clientInfoMap.keySet()) {
                                        w.println(line);
                                    }
                                } else {
                                    for (PrintWriter w : clientInfoMap.keySet()) {
                                        w.println(line);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        } finally {
                            if (clientOut != null) {
                                clientInfoMap.remove(clientOut);
                                broadcastPlayers(clientInfoMap);
                            }
                        }
                    }).start();
                }
            } catch (IOException ignored) {}
        }).start();
    }

    private static void broadcastPlayers(Map<PrintWriter, String> clientInfoMap) {
        String joined = String.join(",", clientInfoMap.values());
        for (PrintWriter w : clientInfoMap.values() != null ? clientInfoMap.keySet() : Collections.<PrintWriter>emptySet()) {
            w.println("PLAYERS|" + joined);
        }
    }

    public static void main(String[] args) {
        PixelTheme.enableGlobalPixelTextRendering();
        SwingUtilities.invokeLater(() -> new MinesweepingMainMenu().setVisible(true));
    }
}