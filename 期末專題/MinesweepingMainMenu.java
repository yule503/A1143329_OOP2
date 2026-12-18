import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.sound.sampled.*;
import javax.swing.*;
import javax.swing.border.Border;

/**
 * 踩地雷好朋友 - 正臉等寬帽子橘貓 × 街機跑馬燈標題 × 像素粗體字主選單 × 全螢幕跨網多人連線對戰介面
 * 整合：輸入#ID或IP直接加好友(免同Wi-Fi)、微軟正黑體放大字體引擎、輪到玩家黃色加粗外框高亮、LV.1 經驗值升級系統、設定頁進度條
 */
public class MinesweepingMainMenu extends JFrame {
    private static final String CONFIG_FILE = "player_profile.properties";
    private static final int TCP_SERVER_PORT = 2525;
    private static final int UDP_DISCOVERY_PORT = 2526;
    private static final String CLOUD_LOBBY_TOPIC = "minesweeping_friends/global_lobby_v3";

    // 玩家本地資料與歷史累積戰績（含經驗值與等級）
    private String playerId;
    private String nickname;
    private String connectedHostIp = "搜尋中...";
    private int bgmVolume = 80;
    private int sfxVolume = 100;
    private int totalScore = 0;
    private int totalWins = 0;
    private int playerLevel = 1;
    private int currentExp = 0;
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

    // 歷史累積排行榜資料結構
    static class PlayerRecord {
        String id;
        String name;
        int totalScore;
        int totalWins;
        boolean online;

        PlayerRecord(String id, String name, int totalScore, int totalWins, boolean online) {
            this.id = id;
            this.name = name;
            this.totalScore = totalScore;
            this.totalWins = totalWins;
            this.online = online;
        }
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

    private final List<String> realChatHistory = new ArrayList<>();
    private final Map<String, String> onlinePlayersMap = new ConcurrentHashMap<>();
    private final Map<String, Long> playerLastSeenMap = new ConcurrentHashMap<>();
    private JTextArea activeChatArea;

    // 多人房間與即時對戰同步狀態
    static class RoomMember {
        final String id;
        final String name;
        final int petType;

        RoomMember(String id, String name, int petType) {
            this.id = id;
            this.name = name;
            this.petType = petType;
        }
    }

    static class ActiveRoomInfo {
        String hostId;
        String hostName;
        GameModeType mode;
        int rows;
        int cols;
        int mines;
        final List<RoomMember> members = new ArrayList<>();
    }

    private volatile ActiveRoomInfo currentOpenRoom = null;
    private volatile boolean isRoomHost = false;
    private Runnable roomLobbyRefreshCallback = null;
    private JDialog activeRoomLobbyDialog = null;
    private MinesweepingGameFrame activeGameFrame = null;

    // 像素配色表
    private static final Color COL_BG_DARK = new Color(0x181B2C);
    private static final Color COL_PANEL_BG = new Color(0x232036);
    private static final Color COL_BORDER_OUTER = new Color(0x0D0D14);
    private static final Color COL_BORDER_LIGHT = new Color(0x9A8C98);
    private static final Color COL_ACCENT_GOLD = new Color(0xFFD166);
    private static final Color COL_ACCENT_ORANGE = new Color(0xFF9F1C);
    private static final Color COL_ACCENT_CYAN = new Color(0x72EFDD);

    static class PetInfo {
        String name, title;
        int type;

        PetInfo(String name, String title, int type) {
            this.name = name;
            this.title = title;
            this.type = type;
        }
    }

    private final PetInfo[] pets = {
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

    // ==================== 全遊戲微軟正黑體字體引擎（已放大字號） ====================
    private static final Font JHEI_CJK_FONT_FAMILY = new Font("微軟正黑體", Font.BOLD, 17);

    public static Font getCuteCjkFont(int size) {
        return JHEI_CJK_FONT_FAMILY.deriveFont(Font.BOLD, (float) (size + 2.5f));
    }

    public static void enableGlobalPixelTextRendering() {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");
        UIManager.put(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        Font baseFont = getCuteCjkFont(15);
        for (Object key : Collections.list(UIManager.getDefaults().keys())) {
            Object val = UIManager.get(key);
            if (val instanceof Font) {
                UIManager.put(key, baseFont);
            }
        }
    }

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

    // ==================== 內建硬派 5x5 方塊粗體像素英數字型渲染器 ====================
    static class PixelBitmapFont {
        private static final Map<Character, String[]> GLYPHS = new HashMap<>();

        static {
            GLYPHS.put('A', new String[]{"01110","10001","11111","10001","10001"});
            GLYPHS.put('B', new String[]{"11110","10001","11110","10001","11110"});
            GLYPHS.put('C', new String[]{"01111","10000","10000","10000","01111"});
            GLYPHS.put('D', new String[]{"11110","10001","10001","10001","11110"});
            GLYPHS.put('E', new String[]{"11111","10000","11110","10000","11111"});
            GLYPHS.put('F', new String[]{"11111","10000","11110","10000","10000"});
            GLYPHS.put('G', new String[]{"01111","10000","10111","10001","01111"});
            GLYPHS.put('H', new String[]{"10001","10001","11111","10001","10001"});
            GLYPHS.put('I', new String[]{"11111","00100","00100","00100","11111"});
            GLYPHS.put('J', new String[]{"00111","00010","00010","10010","01100"});
            GLYPHS.put('K', new String[]{"10001","10010","11100","10010","10001"});
            GLYPHS.put('L', new String[]{"10000","10000","10000","10000","11111"});
            GLYPHS.put('M', new String[]{"10001","11011","10101","10001","10001"});
            GLYPHS.put('N', new String[]{"10001","11001","10101","10011","10001"});
            GLYPHS.put('O', new String[]{"01110","10001","10001","10001","01110"});
            GLYPHS.put('P', new String[]{"11110","10001","11110","10000","10000"});
            GLYPHS.put('Q', new String[]{"01110","10001","10101","10010","01101"});
            GLYPHS.put('R', new String[]{"11110","10001","11110","10010","10001"});
            GLYPHS.put('S', new String[]{"01111","10000","01110","00001","11110"});
            GLYPHS.put('T', new String[]{"11111","00100","00100","00100","00100"});
            GLYPHS.put('U', new String[]{"10001","10001","10001","10001","01110"});
            GLYPHS.put('V', new String[]{"10001","10001","10001","01010","00100"});
            GLYPHS.put('W', new String[]{"10001","10001","10101","11011","10001"});
            GLYPHS.put('X', new String[]{"10001","01010","00100","01010","10001"});
            GLYPHS.put('Y', new String[]{"10001","01010","00100","00100","00100"});
            GLYPHS.put('Z', new String[]{"11111","00010","00100","01000","11111"});
            GLYPHS.put('0', new String[]{"01110","10011","10101","11001","01110"});
            GLYPHS.put('1', new String[]{"00100","01100","00100","00100","01110"});
            GLYPHS.put('2', new String[]{"01110","10001","00110","01000","11111"});
            GLYPHS.put('3', new String[]{"11110","00001","01110","00001","11110"});
            GLYPHS.put('4', new String[]{"10010","10010","11111","00010","00010"});
            GLYPHS.put('5', new String[]{"11111","10000","11110","00001","11110"});
            GLYPHS.put('6', new String[]{"01110","10000","11110","10001","01110"});
            GLYPHS.put('7', new String[]{"11111","00001","00010","00100","00100"});
            GLYPHS.put('8', new String[]{"01110","10001","01110","10001","01110"});
            GLYPHS.put('9', new String[]{"01110","10001","01111","00001","01110"});
            GLYPHS.put(' ', new String[]{"000","000","000","000","000"});
            GLYPHS.put('-', new String[]{"0000","0000","1111","0000","0000"});
            GLYPHS.put(':', new String[]{"00","01","00","01","00"});
            GLYPHS.put('.', new String[]{"00","00","00","00","11"});
            GLYPHS.put(',', new String[]{"00","00","00","01","10"});
            GLYPHS.put('!', new String[]{"11","11","11","00","11"});
            GLYPHS.put('#', new String[]{"01010","11111","01010","11111","01010"});
            GLYPHS.put('(', new String[]{"010","100","100","100","010"});
            GLYPHS.put(')', new String[]{"010","001","001","001","010"});
            GLYPHS.put('|', new String[]{"010","010","010","010","010"});
            GLYPHS.put('<', new String[]{"0010","0100","1000","0100","0010"});
            GLYPHS.put('>', new String[]{"0100","0010","0001","0010","0100"});
            GLYPHS.put('+', new String[]{"00000","00100","01110","00100","00000"});
            GLYPHS.put('/', new String[]{"0001","0010","0100","1000","0000"});
            GLYPHS.put('\'', new String[]{"01","01","00","00","00"});
            GLYPHS.put('*', new String[]{"00100","10101","01110","10101","00100"});
        }

        public static int getTextWidth(String text, int scale) {
            if (text == null || text.isEmpty()) return 0;
            String upper = text.toUpperCase();
            int width = 0;
            for (int i = 0; i < upper.length(); i++) {
                String[] g = GLYPHS.get(upper.charAt(i));
                int cols = (g != null) ? g[0].length() : 5;
                width += (cols + 1) * scale;
            }
            return Math.max(0, width - scale);
        }

        public static void drawPixelText(Graphics2D g2, String text, int x, int y, int scale, Color fg, Color shadow) {
            if (text == null || text.isEmpty()) return;
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            String upper = text.toUpperCase();
            int curX = x;
            for (int i = 0; i < upper.length(); i++) {
                char ch = upper.charAt(i);
                String[] g = GLYPHS.get(ch);
                if (g == null) {
                    g2.setFont(getCuteCjkFont(scale * 5));
                    String s = String.valueOf(text.charAt(i));
                    if (shadow != null) {
                        g2.setColor(shadow);
                        g2.drawString(s, curX + 2, y + scale * 5 + 2);
                    }
                    g2.setColor(fg);
                    g2.drawString(s, curX, y + scale * 5);
                    curX += g2.getFontMetrics().charWidth(text.charAt(i)) + 2;
                    continue;
                }
                int rows = g.length;
                int cols = g[0].length();
                if (shadow != null) {
                    g2.setColor(shadow);
                    for (int r = 0; r < rows; r++) {
                        for (int c = 0; c < cols; c++) {
                            if (g[r].charAt(c) == '1') {
                                g2.fillRect(curX + c * scale + 2, y + r * scale + 2, scale, scale);
                            }
                        }
                    }
                }
                g2.setColor(fg);
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) {
                        if (g[r].charAt(c) == '1') {
                            g2.fillRect(curX + c * scale, y + r * scale, scale, scale);
                        }
                    }
                }
                curX += (cols + 1) * scale;
            }
        }
    }

    // 專用大型粗體像素標籤元件
    static class PixelTextLabel extends JPanel {
        private String text;
        private Color fgColor;
        private final int pixelScale;

        PixelTextLabel(String text, Color fgColor, Color bgColor, int pixelScale) {
            this.text = text;
            this.fgColor = fgColor;
            this.pixelScale = pixelScale;
            setBackground(bgColor);
            setOpaque(bgColor != null);
        }

        public void setText(String text) {
            this.text = text;
            repaint();
        }

        @Override
        public void setForeground(Color fg) {
            this.fgColor = fg;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            int textW = PixelBitmapFont.getTextWidth(text, pixelScale);
            int textH = 5 * pixelScale;
            int x = (getWidth() - textW) / 2;
            int y = (getHeight() - textH) / 2;
            PixelBitmapFont.drawPixelText(g2, text, x, y, pixelScale, fgColor, COL_BORDER_OUTER);
        }
    }

    // ==================== 頂部大型街機連續跑馬燈元件（支援動態更新文字） ====================
    static class PixelMarqueeLabel extends JPanel {
        private String marqueeText;
        private final Color fgColor;
        private final int pixelScale;
        private int offsetX;

        PixelMarqueeLabel(String text, Color fgColor, Color bgColor, int pixelScale) {
            this.marqueeText = text + "     ***     ";
            this.fgColor = fgColor;
            this.pixelScale = pixelScale;
            this.offsetX = 0;
            setBackground(bgColor);
            setOpaque(true);

            javax.swing.Timer marqueeTimer = new javax.swing.Timer(16, e -> {
                int cycleWidth = PixelBitmapFont.getTextWidth(marqueeText, pixelScale);
                offsetX -= 2;
                if (cycleWidth > 0 && offsetX <= -cycleWidth) {
                    offsetX += cycleWidth;
                }
                repaint();
            });
            marqueeTimer.start();
        }

        public void setText(String newText) {
            String formatted = newText + "     ***     ";
            if (!formatted.equals(this.marqueeText)) {
                this.marqueeText = formatted;
                this.offsetX = 0;
                repaint();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            Shape oldClip = g2.getClip();
            g2.setClip(6, 6, Math.max(0, getWidth() - 12), Math.max(0, getHeight() - 12));

            int cycleWidth = PixelBitmapFont.getTextWidth(marqueeText, pixelScale);
            int textH = 5 * pixelScale;
            int y = (getHeight() - textH) / 2;
            int drawX = offsetX;
            while (drawX < getWidth()) {
                PixelBitmapFont.drawPixelText(g2, marqueeText, drawX, y, pixelScale, fgColor, COL_BORDER_OUTER);
                drawX += cycleWidth;
            }
            g2.setClip(oldClip);
        }
    }

    // ==================== 核心渲染器：高精細像素矩陣繪製（自動生成純黑外框） ====================
    private static void drawOutlinedSprite(Graphics2D g2, int centerX, int centerY, int pixelSize,
                                           String[] grid, Map<Character, Color> palette) {
        int rows = grid.length;
        int cols = grid[0].length();
        int startX = centerX - (cols * pixelSize) / 2;
        int startY = centerY - (rows * pixelSize) / 2;

        g2.setColor(COL_BORDER_OUTER);
        int[] dr = {-1, 1, 0, 0, -1, -1, 1, 1};
        int[] dc = {0, 0, -1, 1, -1, 1, -1, 1};

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                char ch = grid[r].charAt(c);
                if (ch != '.' && palette.containsKey(ch)) {
                    for (int k = 0; k < 8; k++) {
                        int nr = r + dr[k];
                        int nc = c + dc[k];
                        boolean isOutside = (nr < 0 || nr >= rows || nc < 0 || nc >= cols);
                        if (isOutside || grid[nr].charAt(nc) == '.') {
                            g2.fillRect(startX + nc * pixelSize, startY + nr * pixelSize, pixelSize, pixelSize);
                        }
                    }
                }
            }
        }

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                char ch = grid[r].charAt(c);
                if (ch != '.' && palette.containsKey(ch)) {
                    g2.setColor(palette.get(ch));
                    g2.fillRect(startX + c * pixelSize, startY + r * pixelSize, pixelSize, pixelSize);
                }
            }
        }
    }

    // ==================== 通用雙層直角像素邊框、加粗回合邊框與微軟正黑體按鈕工廠 ====================
    private static Border createPixelBorder(Color highlightColor, int padding) {
        Border outer = BorderFactory.createLineBorder(COL_BORDER_OUTER, 3);
        Border inner = BorderFactory.createLineBorder(highlightColor, 3);
        Border space = BorderFactory.createEmptyBorder(padding, padding + 4, padding, padding + 4);
        return BorderFactory.createCompoundBorder(outer, BorderFactory.createCompoundBorder(inner, space));
    }

    private static Border createTurnHighlightBorder(Color highlightColor, int padding) {
        Border outer = BorderFactory.createLineBorder(COL_BORDER_OUTER, 4);
        Border inner = BorderFactory.createLineBorder(highlightColor, 6);
        int innerPad = Math.max(1, padding - 3);
        Border space = BorderFactory.createEmptyBorder(innerPad, innerPad + 2, innerPad, innerPad + 2);
        return BorderFactory.createCompoundBorder(outer, BorderFactory.createCompoundBorder(inner, space));
    }

    private static JButton createCutePixelButton(String text, Color bgColor, Color fgColor) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                ((Graphics2D) g).setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                super.paintComponent(g);
            }
        };
        btn.setFont(getCuteCjkFont(15));
        btn.setBackground(bgColor);
        btn.setForeground(fgColor);
        btn.setFocusPainted(false);
        btn.setCursor(new Cursor(Cursor.HAND_CURSOR));
        btn.setBorder(createPixelBorder(COL_BORDER_LIGHT, 4));
        return btn;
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

    private boolean recordMatchResultAndSync(int matchScore, boolean won, int earnedExp) {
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

    // ==================== 跨網雲端中繼橋接 (無需同 Wi-Fi 即可用 #ID 互加好友與對戰) ====================
    static class CloudRelayBridge {
        private static final String[] BROKERS = {
            "broker.emqx.io",
            "broker.hivemq.com",
            "test.mosquitto.org"
        };
        private static final int MQTT_PORT = 1883;

        private final String clientId;
        private final String topic;
        private final java.util.function.Consumer<String> onPayload;
        private final Runnable onOnline;
        private volatile boolean running = true;
        private volatile Socket socket;
        private volatile OutputStream outStream;

        CloudRelayBridge(String clientId, String topic,
                         java.util.function.Consumer<String> onPayload,
                         Runnable onOnline) {
            this.clientId = clientId;
            this.topic = topic;
            this.onPayload = onPayload;
            this.onOnline = onOnline;
        }

        void start() {
            Thread conn = new Thread(this::loop, "CloudRelay-Conn");
            conn.setDaemon(true);
            conn.start();

            Thread ping = new Thread(this::pingLoop, "CloudRelay-Ping");
            ping.setDaemon(true);
            ping.start();
        }

        private void loop() {
            int idx = 0;
            while (running) {
                String host = BROKERS[idx % BROKERS.length];
                idx++;
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(host, MQTT_PORT), 4000);
                    s.setSoTimeout(45000);
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();

                    // MQTT CONNECT
                    ByteArrayOutputStream cBody = new ByteArrayOutputStream();
                    writeUtf8(cBody, "MQTT");
                    cBody.write(0x04);
                    cBody.write(0x02);
                    cBody.write(0x00);
                    cBody.write(0x28);
                    writeUtf8(cBody, clientId);
                    synchronized (out) {
                        out.write(0x10);
                        writeVarLen(out, cBody.size());
                        out.write(cBody.toByteArray());
                        out.flush();
                    }

                    int h = in.read();
                    if (h < 0 || ((h >> 4) & 0x0F) != 2) throw new IOException("CONNACK failed");
                    int ackLen = readVarLen(in);
                    byte[] ack = readBytes(in, ackLen);
                    if (ack.length < 2 || ack[1] != 0) throw new IOException("Refused");

                    // MQTT SUBSCRIBE
                    ByteArrayOutputStream sBody = new ByteArrayOutputStream();
                    sBody.write(0x00);
                    sBody.write(0x01);
                    writeUtf8(sBody, topic);
                    sBody.write(0x00);
                    synchronized (out) {
                        out.write(0x82);
                        writeVarLen(out, sBody.size());
                        out.write(sBody.toByteArray());
                        out.flush();
                    }

                    this.socket = s;
                    this.outStream = out;
                    onOnline.run();

                    while (running) {
                        int pkt = in.read();
                        if (pkt < 0) throw new EOFException();
                        int type = (pkt >> 4) & 0x0F;
                        int rem = readVarLen(in);
                        byte[] body = readBytes(in, rem);
                        if (type == 3 && body.length >= 2) {
                            int tLen = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                            int pos = 2 + tLen + (((pkt >> 1) & 0x03) > 0 ? 2 : 0);
                            if (pos <= body.length) {
                                onPayload.accept(new String(body, pos, body.length - pos, StandardCharsets.UTF_8));
                            }
                        }
                    }
                } catch (Exception ignored) {
                    this.outStream = null;
                    try { if (socket != null) socket.close(); } catch (Exception ignored2) {}
                    try { Thread.sleep(2500); } catch (InterruptedException ignored2) {}
                }
            }
        }

        private void pingLoop() {
            while (running) {
                try {
                    Thread.sleep(18000);
                    OutputStream out = this.outStream;
                    if (out != null) {
                        synchronized (out) {
                            out.write(0xC0);
                            out.write(0x00);
                            out.flush();
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        void publishAsync(String msg) {
            Thread t = new Thread(() -> {
                OutputStream out = this.outStream;
                if (out == null) return;
                try {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    writeUtf8(body, topic);
                    body.write(msg.getBytes(StandardCharsets.UTF_8));
                    synchronized (out) {
                        out.write(0x30);
                        writeVarLen(out, body.size());
                        out.write(body.toByteArray());
                        out.flush();
                    }
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();
        }

        private static void writeUtf8(OutputStream out, String s) throws IOException {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            out.write((b.length >> 8) & 0xFF);
            out.write(b.length & 0xFF);
            out.write(b);
        }

        private static void writeVarLen(OutputStream out, int len) throws IOException {
            do {
                int d = len % 128;
                len /= 128;
                if (len > 0) d |= 0x80;
                out.write(d);
            } while (len > 0);
        }

        private static int readVarLen(InputStream in) throws IOException {
            int mul = 1, val = 0, b;
            do {
                b = in.read();
                if (b < 0) throw new EOFException();
                val += (b & 127) * mul;
                mul *= 128;
            } while ((b & 128) != 0);
            return val;
        }

        private static byte[] readBytes(InputStream in, int len) throws IOException {
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(buf, off, len - off);
                if (n < 0) throw new EOFException();
                off += n;
            }
            return buf;
        }
    }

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
            onlineLabel.setForeground(onlineFriends > 0 ? COL_ACCENT_CYAN : COL_ACCENT_GOLD);
        }
    
    }

    // ==================== UDP 自動探索區網主機 + 手動 IP 連線支援 ====================
    private volatile boolean manualConnectMode = false;

    private void autoDiscoverAndConnect() {
        manualConnectMode = false;
        new Thread(() -> {
            SwingUtilities.invokeLater(() -> {
                onlineLabel.setText("SCANNING LAN...");
                onlineLabel.setForeground(COL_ACCENT_GOLD);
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
                onlineLabel.setForeground(COL_ACCENT_GOLD);
            });
            connectedHostIp = targetIp;
            connectToTcpServer(targetIp);
        }).start();
    }

    private void sendNetworkMessage(String raw) {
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
                            statusBannerLabel.setForeground(COL_ACCENT_CYAN);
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
                            statusBannerLabel.setForeground(COL_ACCENT_CYAN);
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
            "MINESWEEPING - GAME LOBBY", COL_ACCENT_ORANGE, COL_PANEL_BG, 4);
        gameTitleMarquee.setBorder(createPixelBorder(new Color(0x6D6875), 4));

        onlineLabel = new PixelTextLabel("SCANNING LAN...", COL_ACCENT_GOLD, COL_BG_DARK, 3);
        onlineLabel.setPreferredSize(new Dimension(340, 56));
        onlineLabel.setBorder(createPixelBorder(new Color(0x6D6875), 4));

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

        titleBannerLabel = new PixelTextLabel(pets[currentPetIndex].title + " (LV. " + playerLevel + ")", COL_ACCENT_GOLD, COL_PANEL_BG, 3);
        titleBannerLabel.setMaximumSize(new Dimension(520, 62));
        titleBannerLabel.setPreferredSize(new Dimension(520, 62));
        titleBannerLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        titleBannerLabel.setBorder(createPixelBorder(new Color(0xB5838D), 5));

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
        bannerBox.setBackground(COL_PANEL_BG);
        bannerBox.setBorder(createPixelBorder(new Color(0xB5838D), 4));

        welcomeLabel = new PixelTextLabel("WELCOME BACK, " + nickname + " (" + playerId + ")!", COL_ACCENT_GOLD, null, 3);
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
        box.setBackground(COL_BG_DARK);
        box.setBorder(createPixelBorder(new Color(0x6D6875), 6));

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
                PixelBitmapFont.drawPixelText(g2, arrowText, (getWidth() - tw) / 2, (getHeight() - th) / 2, 3, COL_ACCENT_GOLD, COL_BORDER_OUTER);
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
        content.setBackground(COL_BG_DARK);
        content.setBorder(createPixelBorder(COL_ACCENT_GOLD, 10));
        dialog.setContentPane(content);
        return dialog;
    }

    private void showPixelAlert(String title, String message) {
        JDialog alert = createBasePixelDialog(title, 460, 220);
        JLabel msgLabel = new JLabel("<html><center>" + message.replace("\n", "<br>") + "</center></html>", SwingConstants.CENTER);
        msgLabel.setFont(getCuteCjkFont(15));
        msgLabel.setForeground(Color.WHITE);

        JButton okBtn = createCutePixelButton("確定 (OK)", COL_ACCENT_GOLD, Color.BLACK);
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
        myIdLabel.setFont(getCuteCjkFont(17));
        myIdLabel.setForeground(COL_ACCENT_GOLD);

        String cloudTag = isCloudConnected ? " [跨網雲端已連線]" : "";
        JLabel ipLabel = new JLabel("本機 IP：" + getLocalLanIp() + cloudTag + "（僅在手動輸入 #ID 或 IP 時加入）", SwingConstants.CENTER);
        ipLabel.setFont(getCuteCjkFont(13));
        ipLabel.setForeground(COL_ACCENT_CYAN);

        topInfo.add(myIdLabel);
        topInfo.add(ipLabel);
        dialog.add(topInfo, BorderLayout.NORTH);

        DefaultListModel<String> listModel = new DefaultListModel<>();
        List<String> displayedFriendIds = new ArrayList<>();
        JList<String> jList = new JList<>(listModel);
        jList.setBackground(COL_PANEL_BG);
        jList.setForeground(COL_ACCENT_CYAN);
        jList.setFont(getCuteCjkFont(15));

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
        scrollPane.setBorder(createPixelBorder(COL_BORDER_LIGHT, 2));

        // 刪除好友工具列
        JPanel deleteBar = new JPanel(new BorderLayout(8, 0));
        deleteBar.setOpaque(false);
        JLabel deleteHint = new JLabel("點選上方名單中的好友後，可按右側按鈕刪除");
        deleteHint.setFont(getCuteCjkFont(13));
        deleteHint.setForeground(new Color(0xCCCCCC));

        JButton deleteBtn = createCutePixelButton("刪除選取好友", new Color(0xFF595E), Color.WHITE);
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
        idOrIpInput.setFont(getCuteCjkFont(16));
        idOrIpInput.setBackground(COL_PANEL_BG);
        idOrIpInput.setForeground(Color.WHITE);
        idOrIpInput.setCaretColor(COL_ACCENT_GOLD);
        idOrIpInput.setBorder(createPixelBorder(COL_BORDER_LIGHT, 3));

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

        JButton addBtn = createCutePixelButton("+ 直接加好友", COL_ACCENT_ORANGE, Color.BLACK);
        addBtn.addActionListener(e -> handleAddAction.run());
        idOrIpInput.addActionListener(e -> handleAddAction.run());

        JLabel idTag = new JLabel("輸入 #ID 或 IP:");
        idTag.setFont(getCuteCjkFont(15));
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
        content.setBackground(COL_BG_DARK);
        content.setBorder(createPixelBorder(new Color(0xFF595E), 10));

        JLabel msg = new JLabel("<html><center>確定要將 <b>" + displayName + "</b><br>從好友名單中刪除嗎？</center></html>", SwingConstants.CENTER);
        msg.setFont(getCuteCjkFont(15));
        msg.setForeground(Color.WHITE);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 4));
        btnRow.setOpaque(false);

        JButton confirmBtn = createCutePixelButton("確認刪除", new Color(0xFF595E), Color.WHITE);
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

        JButton cancelBtn = createCutePixelButton("取消", COL_PANEL_BG, Color.WHITE);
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
        JButton generalTabBtn = createCutePixelButton("一般與連線設定", COL_ACCENT_GOLD, Color.BLACK);
        JButton audioTabBtn = createCutePixelButton("音量調整", COL_PANEL_BG, Color.WHITE);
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
        idInfo.setFont(getCuteCjkFont(15));
        idInfo.setForeground(COL_ACCENT_CYAN);

        JPanel levelExpRow = new JPanel(new BorderLayout(10, 0));
        levelExpRow.setOpaque(false);
        JLabel lvBadge = new JLabel("目前等級：LV. " + playerLevel);
        lvBadge.setFont(getCuteCjkFont(15));
        lvBadge.setForeground(COL_ACCENT_GOLD);

        int reqExp = getExpRequiredForLevel(playerLevel);
        JProgressBar expBar = new JProgressBar(0, reqExp);
        expBar.setValue(Math.min(currentExp, reqExp));
        expBar.setStringPainted(true);
        expBar.setFont(getCuteCjkFont(13));
        expBar.setForeground(new Color(0xFF9F1C));
        expBar.setBackground(COL_PANEL_BG);
        expBar.setBorder(BorderFactory.createLineBorder(COL_BORDER_LIGHT, 2));
        int percent = (int) Math.round((currentExp * 100.0) / reqExp);
        expBar.setString("EXP: " + currentExp + " / " + reqExp + " (" + percent + "%)");

        levelExpRow.add(lvBadge, BorderLayout.WEST);
        levelExpRow.add(expBar, BorderLayout.CENTER);

        JPanel nameRow = new JPanel(new BorderLayout(8, 0));
        nameRow.setOpaque(false);
        JLabel nameLbl = new JLabel("玩家暱稱：");
        nameLbl.setFont(getCuteCjkFont(15));
        nameLbl.setForeground(Color.WHITE);

        JTextField nameField = new JTextField(nickname);
        nameField.setFont(getCuteCjkFont(15));
        nameField.setBackground(COL_PANEL_BG);
        nameField.setForeground(COL_ACCENT_GOLD);
        nameField.setCaretColor(Color.WHITE);
        nameField.setBorder(createPixelBorder(COL_BORDER_LIGHT, 2));
        nameRow.add(nameLbl, BorderLayout.WEST);
        nameRow.add(nameField, BorderLayout.CENTER);

        String netText = (isConnected ? connectedHostIp : "搜尋中...") + (isCloudConnected ? " + 跨網雲端已連線" : "");
        JLabel netStatusLbl = new JLabel("連線狀態：" + netText);
        netStatusLbl.setFont(getCuteCjkFont(14));
        netStatusLbl.setForeground(COL_ACCENT_GOLD);

    

        generalCard.add(idInfo);
        generalCard.add(levelExpRow);
        generalCard.add(nameRow);
        generalCard.add(netStatusLbl);
    

        JPanel audioCard = new JPanel(new GridLayout(3, 1, 10, 10));
        audioCard.setOpaque(false);
        audioCard.setBorder(BorderFactory.createEmptyBorder(15, 10, 15, 10));

        JLabel bgmLabel = new JLabel("背景音樂音量：" + bgmVolume + "%");
        bgmLabel.setFont(getCuteCjkFont(16));
        bgmLabel.setForeground(COL_ACCENT_GOLD);
        JSlider bgmSlider = new JSlider(0, 100, bgmVolume);
        bgmSlider.setOpaque(false);
        bgmSlider.addChangeListener(e -> {
            int val = bgmSlider.getValue();
            bgmLabel.setText("背景音樂音量：" + val + "%");
            PixelSoundEngine.setBgmVolume(val);
        });

        JLabel sfxLabel = new JLabel("遊戲按鈕音效音量：" + sfxVolume + "%");
        sfxLabel.setFont(getCuteCjkFont(16));
        sfxLabel.setForeground(COL_ACCENT_CYAN);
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

        JButton muteBtn = createCutePixelButton("一鍵靜音 / 恢復音量", COL_PANEL_BG, COL_ACCENT_ORANGE);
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
            generalTabBtn.setBackground(COL_ACCENT_GOLD);
            generalTabBtn.setForeground(Color.BLACK);
            audioTabBtn.setBackground(COL_PANEL_BG);
            audioTabBtn.setForeground(Color.WHITE);
        });

        audioTabBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            cardLayout.show(cardsPanel, "AUDIO");
            audioTabBtn.setBackground(COL_ACCENT_GOLD);
            audioTabBtn.setForeground(Color.BLACK);
            generalTabBtn.setBackground(COL_PANEL_BG);
            generalTabBtn.setForeground(Color.WHITE);
        });

        JButton saveBtn = createCutePixelButton("儲存並套用設定", COL_ACCENT_GOLD, Color.BLACK);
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
        activeChatArea.setBackground(COL_PANEL_BG);
        activeChatArea.setForeground(Color.WHITE);
        activeChatArea.setFont(getCuteCjkFont(15));
        activeChatArea.setBorder(createPixelBorder(COL_BORDER_LIGHT, 4));
        activeChatArea.append("[系統] 已連線至多人即時聊天頻道 (" + connectedHostIp + ")\n");
        for (String h : realChatHistory) {
            activeChatArea.append(h + "\n");
        }

        JPanel bottom = new JPanel(new BorderLayout(5, 0));
        bottom.setOpaque(false);
        JTextField msgInput = new JTextField();
        msgInput.setBackground(COL_PANEL_BG);
        msgInput.setForeground(COL_ACCENT_CYAN);
        msgInput.setCaretColor(COL_ACCENT_GOLD);
        msgInput.setFont(getCuteCjkFont(15));
        msgInput.setBorder(createPixelBorder(COL_BORDER_LIGHT, 2));

        Runnable sendAction = () -> {
            String text = msgInput.getText().trim();
            if (text.isEmpty()) return;
            PixelSoundEngine.playClickSfx();
            sendNetworkMessage("CHAT|" + nickname + playerId + "|" + text);
            msgInput.setText("");
        };

        JButton sendBtn = createCutePixelButton("發送", COL_ACCENT_CYAN, Color.BLACK);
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
    private void openPlayModesPixelDialog() {
        boolean hasJoinableRoom = (currentOpenRoom != null && !playerId.equals(currentOpenRoom.hostId));
        JDialog dialog = createBasePixelDialog("SELECT PLAY MODE", 520, hasJoinableRoom ? 420 : 350);

        PixelTextLabel subTitle = new PixelTextLabel("WHICH MODE WOULD YOU LIKE TO PLAY IN?", COL_ACCENT_CYAN, null, 2);
        subTitle.setPreferredSize(new Dimension(480, 26));
        dialog.add(subTitle, BorderLayout.NORTH);

        JPanel list = new JPanel(new GridLayout(hasJoinableRoom ? 4 : 3, 1, 10, 10));
        list.setOpaque(false);

        if (hasJoinableRoom) {
            ActiveRoomInfo room = currentOpenRoom;
            JButton joinBtn = createCutePixelButton(
                "★ 加入好友房間：" + room.hostName + " (" + room.mode.zhName + " " + room.rows + "x" + room.cols + ")",
                COL_ACCENT_GOLD, Color.BLACK);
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
            JButton btn = createCutePixelButton(modeLabel, COL_PANEL_BG, COL_ACCENT_GOLD);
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
        PixelTextLabel header = new PixelTextLabel("DIFFICULTY - " + mode.shortEn, COL_ACCENT_CYAN, null, 2);
        header.setPreferredSize(new Dimension(460, 26));
        dialog.add(header, BorderLayout.NORTH);

        JPanel list = new JPanel(new GridLayout(5, 1, 8, 8));
        list.setOpaque(false);

        Object[][] presets = {
            {"簡單 EASY (9x9 | 10地雷)", 9, 9, 10, COL_ACCENT_CYAN},
            {"普通 NORMAL (12x12 | 22地雷)", 12, 12, 22, COL_ACCENT_GOLD},
            {"困難 HARD (16x16 | 40地雷)", 16, 16, 40, COL_ACCENT_ORANGE},
            {"超級困難 SUPER HARD (16x24 | 75地雷)", 16, 24, 75, new Color(0xFF595E)},
            {"自訂邊界 CUSTOM BOARD...", -1, -1, -1, Color.WHITE}
        };

        for (Object[] p : presets) {
            String label = (String) p[0];
            int r = (Integer) p[1];
            int c = (Integer) p[2];
            int m = (Integer) p[3];
            Color fg = (Color) p[4];

            JButton btn = createCutePixelButton(label, COL_PANEL_BG, fg);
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
            tf.setFont(getCuteCjkFont(16));
            tf.setBackground(COL_PANEL_BG);
            tf.setForeground(COL_ACCENT_GOLD);
            tf.setCaretColor(Color.WHITE);
            tf.setBorder(createPixelBorder(COL_BORDER_LIGHT, 2));
        }

        JLabel l1 = new JLabel("棋盤列數 Rows (6~20): ");
        JLabel l2 = new JLabel("棋盤行數 Cols (6~28): ");
        JLabel l3 = new JLabel("地雷數量 Mines:");
        for (JLabel l : new JLabel[]{l1, l2, l3}) {
            l.setFont(getCuteCjkFont(15));
            l.setForeground(Color.WHITE);
        }

        form.add(l1); form.add(rowsField);
        form.add(l2); form.add(colsField);
        form.add(l3); form.add(minesField);

        JButton startBtn = createCutePixelButton("建立房間 / 開始對局", COL_ACCENT_GOLD, Color.BLACK);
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
        modeLbl.setFont(getCuteCjkFont(16));
        modeLbl.setForeground(COL_ACCENT_GOLD);

        JLabel ipLbl = new JLabel("房主本機 IP：" + getLocalLanIp() + "（好友點 PLAY MODES 即可跨網加入）", SwingConstants.CENTER);
        ipLbl.setFont(getCuteCjkFont(13));
        ipLbl.setForeground(COL_ACCENT_CYAN);

        JLabel countLbl = new JLabel("", SwingConstants.CENTER);
        countLbl.setFont(getCuteCjkFont(14));
        countLbl.setForeground(Color.WHITE);

        topInfo.add(modeLbl);
        topInfo.add(ipLbl);
        topInfo.add(countLbl);
        dialog.add(topInfo, BorderLayout.NORTH);

        DefaultListModel<String> memberListModel = new DefaultListModel<>();
        JList<String> memberJList = new JList<>(memberListModel);
        memberJList.setBackground(COL_PANEL_BG);
        memberJList.setForeground(COL_ACCENT_CYAN);
        memberJList.setFont(getCuteCjkFont(16));

        JScrollPane scrollPane = new JScrollPane(memberJList);
        scrollPane.setBorder(createPixelBorder(COL_BORDER_LIGHT, 4));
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
        fillBotsCheck.setFont(getCuteCjkFont(14));

        JButton cancelBtn = createCutePixelButton(asHost ? "解散房間" : "離開房間", COL_PANEL_BG, new Color(0xFF595E));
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
            JButton startBtn = createCutePixelButton("開始對戰 (START GAME)", COL_ACCENT_GOLD, Color.BLACK);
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
            waitLbl.setFont(getCuteCjkFont(15));
            waitLbl.setForeground(COL_ACCENT_GOLD);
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

        PixelTextLabel titlePx = new PixelTextLabel("HALL OF FAME (TOTAL SCORE & WINS)", COL_ACCENT_GOLD, null, 3);
        titlePx.setPreferredSize(new Dimension(860, 32));

        JLabel myStatsLbl = new JLabel(
            "我的目前排名：#" + myRank + "   |   目前等級：LV." + playerLevel + "   |   累積總積分：" + totalScore + " 分   |   總勝場：" + totalWins + " 勝",
            SwingConstants.CENTER);
        myStatsLbl.setFont(getCuteCjkFont(16));
        myStatsLbl.setForeground(COL_ACCENT_CYAN);

        topHeader.add(titlePx);
        topHeader.add(myStatsLbl);
        dialog.add(topHeader, BorderLayout.NORTH);

        JPanel listContainer = new JPanel();
        listContainer.setLayout(new BoxLayout(listContainer, BoxLayout.Y_AXIS));
        listContainer.setBackground(COL_PANEL_BG);
        listContainer.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        for (int i = 0; i < sortedList.size(); i++) {
            PlayerRecord rec = sortedList.get(i);
            boolean isFirst = (i == 0);
            boolean isMe = rec.id.equals(playerId);

            JPanel row = new JPanel(new BorderLayout(20, 0));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58));
            row.setPreferredSize(new Dimension(820, 58));
            row.setBackground(isFirst ? new Color(0x322D4D) : COL_BG_DARK);
            row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(isFirst ? COL_ACCENT_GOLD : (isMe ? COL_ACCENT_CYAN : new Color(0x4A4E69)), 2),
                BorderFactory.createEmptyBorder(8, 18, 8, 18)
            ));

            String crown = isFirst ? "★ " : "";
            String meMark = isMe ? " (你)" : "";
            String onlineBadge = rec.online ? " [線上]" : " [離線]";

            String nameDisplay = (rec.name != null && !rec.name.equals(rec.id))
                ? rec.name + " (" + rec.id + ")" : rec.id;
            JLabel leftInfo = new JLabel(crown + "#" + (i + 1) + "  " + nameDisplay + meMark + onlineBadge);
            leftInfo.setFont(getCuteCjkFont(17));
            leftInfo.setForeground(isFirst ? COL_ACCENT_GOLD : (isMe ? COL_ACCENT_CYAN : Color.WHITE));

            JLabel rightStats = new JLabel("總積分：" + rec.totalScore + " 分   |   勝場：" + rec.totalWins + " 勝", SwingConstants.RIGHT);
            rightStats.setFont(getCuteCjkFont(17));
            rightStats.setForeground(isFirst ? COL_ACCENT_GOLD : COL_ACCENT_ORANGE);

            row.add(leftInfo, BorderLayout.WEST);
            row.add(rightStats, BorderLayout.EAST);
            listContainer.add(row);
            listContainer.add(Box.createVerticalStrut(8));
        }

        JScrollPane scrollPane = new JScrollPane(listContainer);
        scrollPane.setBorder(createPixelBorder(COL_BORDER_LIGHT, 2));
        scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getVerticalScrollBar().setUnitIncrement(18);
        dialog.add(scrollPane, BorderLayout.CENTER);

        JButton closeBtn = createCutePixelButton("關閉排行榜", COL_ACCENT_ORANGE, Color.BLACK);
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

    // ==================== 8-BIT 萬聖節雙曲目音樂與最後 10 秒倒數音效引擎 ====================
    static class PixelSoundEngine {
        public enum BgmTrack { LOBBY, INGAME }

        private static volatile boolean bgmRunning = false;
        private static volatile BgmTrack currentTrack = BgmTrack.LOBBY;
        private static volatile boolean trackChanged = false;
        private static volatile int currentBgmVolume = 80;
        private static volatile int currentSfxVolume = 100;
        private static final float SAMPLE_RATE = 44100f;

        private static final int[][] LOBBY_MELODY = {
            {62, 210}, {69, 210}, {65, 210}, {69, 210},
            {64, 210}, {70, 210}, {67, 210}, {70, 210},
            {62, 210}, {69, 210}, {65, 210}, {68, 210},
            {69, 420}, {0, 210},  {61, 210},
            {62, 210}, {65, 210}, {69, 210}, {74, 210},
            {73, 210}, {70, 210}, {69, 210}, {67, 210},
            {65, 210}, {64, 210}, {62, 420},
            {62, 210}, {64, 210}, {65, 210}, {67, 210},
            {69, 315}, {72, 105}, {77, 210}, {76, 210},
            {74, 315}, {72, 105}, {69, 420},
            {70, 210}, {74, 210}, {79, 210}, {77, 210},
            {76, 420}, {72, 210}, {0, 210},
            {74, 210}, {76, 210}, {77, 210}, {81, 210},
            {79, 210}, {77, 210}, {76, 210}, {74, 210},
            {72, 315}, {69, 105}, {70, 210}, {72, 210},
            {69, 630}, {0, 210}
        };

        private static final int[][] INGAME_MELODY = {
            {62, 165}, {0, 75},   {65, 165}, {69, 165}, {72, 200}, {69, 165}, {65, 165}, {64, 200},
            {62, 165}, {0, 75},   {65, 165}, {69, 165}, {74, 200}, {72, 165}, {69, 165}, {65, 200},
            {67, 165}, {0, 75},   {70, 165}, {74, 165}, {72, 200}, {70, 165}, {69, 165}, {67, 200},
            {64, 165}, {69, 165}, {73, 165}, {76, 200}, {74, 300}, {0, 100},  {69, 200}, {0, 140},
            {65, 165}, {69, 165}, {72, 165}, {77, 200}, {76, 165}, {74, 165}, {72, 165}, {69, 200},
            {67, 165}, {70, 165}, {74, 165}, {79, 200}, {77, 165}, {76, 165}, {74, 165}, {70, 200},
            {69, 165}, {72, 165}, {74, 165}, {76, 200}, {74, 165}, {70, 165}, {69, 165}, {65, 200},
            {64, 165}, {67, 165}, {69, 165}, {73, 200}, {74, 340}, {0, 140}
        };

        public static void setBgmVolume(int vol) {
            currentBgmVolume = Math.max(0, Math.min(100, vol));
        }

        public static void setSfxVolume(int vol) {
            currentSfxVolume = Math.max(0, Math.min(100, vol));
        }

        public static void switchBgmTrack(BgmTrack track) {
            if (currentTrack != track) {
                currentTrack = track;
                trackChanged = true;
            }
        }

        public static void startHalloweenBgm() {
            if (bgmRunning) return;
            bgmRunning = true;
            Thread bgmThread = new Thread(() -> {
                AudioFormat format = new AudioFormat(SAMPLE_RATE, 8, 1, true, false);
                try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                    line.open(format);
                    line.start();
                    int idx = 0;
                    while (bgmRunning) {
                        if (trackChanged) {
                            trackChanged = false;
                            idx = 0;
                            line.flush();
                        }
                        boolean isIngame = (currentTrack == BgmTrack.INGAME);
                        int[][] melody = isIngame ? INGAME_MELODY : LOBBY_MELODY;
                        int[] note = melody[idx % melody.length];
                        writeMelodicWave(line, note[0], note[1],
                            currentBgmVolume * (isIngame ? 0.17 : 0.22), isIngame);
                        idx++;
                    }
                } catch (Exception ignored) {}
            }, "Halloween-BGM-Thread");
            bgmThread.setDaemon(true);
            bgmThread.start();
        }

        public static void playClickSfx() {
            playToneAsync(new int[][]{{76, 40}, {83, 55}}, currentSfxVolume * 0.32);
        }

        public static void playSuccessSfx() {
            playToneAsync(new int[][]{{67, 50}, {72, 50}, {79, 85}}, currentSfxVolume * 0.38);
        }

        public static void playBoomSfx() {
            playToneAsync(new int[][]{{45, 70}, {38, 90}, {31, 130}}, currentSfxVolume * 0.45);
        }

        public static void playItemSfx() {
            playToneAsync(new int[][]{{72, 45}, {76, 45}, {81, 45}, {88, 90}}, currentSfxVolume * 0.38);
        }

        public static void playCountdownTickSfx(int secLeft) {
            if (currentSfxVolume <= 0) return;
            if (secLeft <= 3) {
                playToneAsync(new int[][]{{88, 45}, {93, 45}}, currentSfxVolume * 0.42);
            } else {
                int tickNote = (secLeft % 2 == 0) ? 84 : 79;
                playToneAsync(new int[][]{{tickNote, 55}}, currentSfxVolume * 0.36);
            }
        }

        private static void playToneAsync(int[][] notes, double maxAmp) {
            Thread t = new Thread(() -> {
                if (maxAmp <= 0) return;
                AudioFormat format = new AudioFormat(SAMPLE_RATE, 8, 1, true, false);
                try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                    line.open(format);
                    line.start();
                    for (int[] n : notes) {
                        writeMelodicWave(line, n[0], n[1], maxAmp, false);
                    }
                    line.drain();
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();
        }

        private static void writeMelodicWave(SourceDataLine line, int midiNote, int durationMs, double amplitude, boolean pizzicato) {
            int totalSamples = (int) ((durationMs / 1000.0) * SAMPLE_RATE);
            byte[] buffer = new byte[totalSamples];
            if (midiNote > 0 && amplitude > 0) {
                double freq = 440.0 * Math.pow(2.0, (midiNote - 69) / 12.0);
                double period = SAMPLE_RATE / freq;
                for (int i = 0; i < totalSamples; i++) {
                    double progress = (double) i / totalSamples;
                    double envelope;
                    double wave;
                    if (pizzicato) {
                        envelope = Math.exp(-progress * 3.8) * Math.min(1.0, i / 180.0);
                        double phase = (2.0 * Math.PI * i) / period;
                        wave = Math.sin(phase) * 0.72 + Math.sin(phase * 2.0) * 0.28;
                    } else {
                        envelope = (i > totalSamples * 0.82) ? (totalSamples - i) / (totalSamples * 0.18) : 1.0;
                        wave = ((i % period) < (period / 2.0)) ? 1.0 : -1.0;
                    }
                    buffer[i] = (byte) (wave * amplitude * envelope);
                }
            }
            line.write(buffer, 0, buffer.length);
        }
    }

    // ==================== 背景星空繪圖 ====================
    static class PixelBackgroundPanel extends JPanel {
        private final Point[] stars = new Point[75];

        PixelBackgroundPanel() {
            Random rand = new Random(42);
            for (int i = 0; i < stars.length; i++) {
                stars[i] = new Point((rand.nextInt(245)) * 4, (rand.nextInt(125)) * 4);
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            int w = getWidth(), h = getHeight();

            Color[] skyBands = {
                new Color(0x16192B), new Color(0x1D2238), new Color(0x262B47),
                new Color(0x323357), new Color(0x413C66), new Color(0x524675)
            };
            int bandH = h / skyBands.length + 1;
            for (int i = 0; i < skyBands.length; i++) {
                g2.setColor(skyBands[i]);
                g2.fillRect(0, i * bandH, w, bandH);
            }

            for (int i = 0; i < stars.length; i++) {
                g2.setColor(i % 3 == 0 ? COL_ACCENT_GOLD : COL_ACCENT_CYAN);
                int x = (stars[i].x * Math.max(990, w)) / 990;
                int y = (stars[i].y * Math.max(630, h)) / 630;
                if (i % 5 == 0) {
                    g2.fillRect(x, y - 4, 4, 12);
                    g2.fillRect(x - 4, y, 12, 4);
                } else {
                    g2.fillRect(x, y, 4, 4);
                }
            }

            String[] moonGrid = {
                "...YYYY...",
                "..YYWW....",
                ".YYW......",
                "YYW.......",
                "YYW.......",
                "YYO.......",
                ".YYO......",
                "..YYOO....",
                "...YYYY..."
            };
            Map<Character, Color> moonPal = new HashMap<>();
            moonPal.put('Y', COL_ACCENT_GOLD);
            moonPal.put('W', new Color(0xFFF3B0));
            moonPal.put('O', new Color(0xF4A261));
            drawOutlinedSprite(g2, 145, 72, 5, moonGrid, moonPal);

            String[] planetGrid = {
                "...PPPPP...",
                "..PPLLLPP..",
                ".PPLLLPPPP.",
                "PPDDFPPPPPP",
                "PPDDPPPPDPP",
                "PPPPPPPPDPP",
                ".PPPPPPPPP.",
                "..PPPPDDD..",
                "...PPPPP..."
            };
            Map<Character, Color> planetPal = new HashMap<>();
            planetPal.put('P', new Color(0xD48C9E));
            planetPal.put('L', new Color(0xF2B5C4));
            planetPal.put('D', new Color(0x9E5A6C));
            planetPal.put('F', new Color(0xB56576));
            drawOutlinedSprite(g2, w - 135, 175, 5, planetGrid, planetPal);
        }
    }

    // ==================== 中央主舞台（魔法飛毯 + 正臉等寬帽子萬聖萌寵） ====================
    static class MainStagePanel extends JPanel {
        private int petType = 0;

        MainStagePanel() { setOpaque(false); }

        public void setPetType(int petType) { this.petType = petType; }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            int cx = getWidth() / 2, cy = getHeight() / 2 + 80;
            int petPixelSize = getHeight() > 480 ? 7 : 6;

            for (int row = 0; row < 11; row++) {
                int y = cy + 24 + row * 4;
                int xStart = cx - 90 - row * 5;
                int width = 252;
                g2.setColor(COL_BORDER_OUTER);
                if (row == 0 || row == 10) {
                    g2.fillRect(xStart - 8, y, width + 16, 4);
                } else {
                    g2.fillRect(xStart - 8, y, 4, 4);
                    g2.fillRect(xStart + width + 4, y, 4, 4);
                }
                g2.setColor(COL_ACCENT_GOLD);
                g2.fillRect(xStart - 4, y, width + 8, 4);
                if (row > 1 && row < 9) {
                    g2.setColor(new Color(0x4A2C6B));
                    g2.fillRect(xStart, y, width, 4);
                }
            }
            g2.setColor(COL_ACCENT_GOLD);
            g2.fillRect(cx - 76, cy + 42, 8, 8);
            g2.fillRect(cx + 84, cy + 38, 8, 8);

            drawTallHalloweenPet(g2, cx + 8, cy - (petPixelSize * 11), petType, petPixelSize);
        }
    }

    // ==================== 右側 CHARACTER VIEW 預覽寵物 ====================
    static class PetMiniIcon extends JPanel {
        private final int type;

        PetMiniIcon(int type) { this.type = type; setOpaque(false); }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            drawTallHalloweenPet(g2, getWidth() / 2, getHeight() / 2 + 2, type, 3);
        }
    }

    // ==================== 修長高挑萬聖節五萌寵 ====================
    private static void drawTallHalloweenPet(Graphics2D g2, int cx, int cy, int type, int pixelSize) {
        Map<Character, Color> pal = new HashMap<>();
        pal.put('O', new Color(0xF69436));
        pal.put('L', new Color(0xFFD082));
        pal.put('D', new Color(0xC95F1C));
        pal.put('P', new Color(0x6D4C9E));
        pal.put('V', new Color(0x9E75D0));
        pal.put('G', new Color(0xFFD166));
        pal.put('E', new Color(0x0D0D14));
        pal.put('W', Color.WHITE);
        pal.put('R', new Color(0xFF85A1));
        pal.put('S', new Color(0xB8C0C8));
        pal.put('M', new Color(0x707984));
        pal.put('B', new Color(0x5B88C7));
        pal.put('A', new Color(0x8BB5ED));
        pal.put('N', new Color(0x365585));
        pal.put('U', new Color(0xDCE1EB));
        pal.put('Q', new Color(0xB8A1D9));
        pal.put('Z', new Color(0x614385));
        pal.put('Y', new Color(0x8E6BB8));
        pal.put('H', new Color(0xFF3355));
        pal.put('K', new Color(0x8E5B3E));
        pal.put('T', new Color(0xBD895E));
        pal.put('F', new Color(0xF6EDE2));

        switch (type) {
            case 0:
                String[] frontFacingWizardCat = {
                    "..........VVV...............",
                    ".........VPPPV..............",
                    "........VPPPPPV.............",
                    ".......VPPPPPPPV............",
                    "......VPPPPGGGPP............",
                    ".....VPPPPPGGGPPP...........",
                    "....PPPPPPPPPPPPPP..........",
                    "....OO.OOOOOOOO.OO..........",
                    "....OROOOOOOOOOORO..........",
                    "...OOOOOOODDOOOOOOO.........",
                    "...OOEOOOOOOOOOEOOO.........",
                    "...OORROOOEOOOORROO.........",
                    "..DDOOOOOEOEOOOOODD.........",
                    "..OOOOOOOOOOOOOOOOO.........",
                    ".DDOOOOOLLLLLOOOOODD........",
                    ".OOOOOOOLLLLLOOOOOOO........",
                    ".DDOOOOOLLLLLOOOOODD........",
                    ".OOOOOOOLLLLLOOOOOOO....SS..",
                    ".DDOOOOOLLLLLOOOOODD...SWMS.",
                    ".OOOOOOOLLLLLOOOOOOO..SMSSS.",
                    ".DDOOOOOLLLLLOOOOODD..SSSS..",
                    "..OOOOOOOOOOOOOOOOO..OO.....",
                    "..OOEOOOOOOOOOOEOO..DO......",
                    "..OOEOOOOOOOOOOEOO.OO.......",
                    "...OO.OOOOOOOO.OO.DO........",
                    ".......OOOOOO..............."
                };
                drawOutlinedSprite(g2, cx, cy, pixelSize, frontFacingWizardCat, pal);
                break;
            case 1:
                String[] tallBat = {
                    "........BB.....BB...........",
                    ".......BRRB...BRRB..........",
                    ".......BBBBBBBBBBBB.........",
                    "......BBBBBBBBBBBBBB........",
                    ".....BBBEBBBBBBBEBB.........",
                    "..AA..BBBRRBBBBBRRBB..AA....",
                    ".AAAA.BBBBBWBBWBBBBB.AAAA...",
                    "AAANABBBBBBBBBBBBBBBBANAA...",
                    "AAN.AABBBBBBBBBBBBBBB.NAA...",
                    "AN..AAABBBBBBBBBBBBBAAA..NA.",
                    "....AA.ABBBBBBBBBBBBA.AA....",
                    "....A...BBBBBBBBBBBB...A....",
                    "........BBBBBBBBBBBB........",
                    "........BBBBBBBBBBBB........",
                    ".........BBBBBBBBBB.........",
                    ".........BBBBBBBBBB.........",
                    "..........NNBBBBNN..........",
                    "..........N......N.........."
                };
                drawOutlinedSprite(g2, cx, cy, pixelSize, tallBat, pal);
                break;
            case 2:
                String[] tallGhost = {
                    "........WWWWWWWW............",
                    "......WWWWWWWWWWWW..........",
                    ".....QQWWWWWWWWWWWW.........",
                    "....QQQWWWWWWWWWWWWWW.......",
                    "...QQQWWWWWWWWWWWWWWWW......",
                    "...QQWWWWWWWWWWWWWWWWWW.....",
                    "....WWWWEWWWWWWEWWWW........",
                    "...WWWWRRWEEEWRRWWWWW.......",
                    "..WWWWWWWWWWWWWWWWWWWW......",
                    "..WWWWWWWWWWWWWWWWWWUW......",
                    "..WWWWWWWWWWWWWWWWWWUW......",
                    "..WWWWWWWWWWWWWWWWWWUW......",
                    "..WWWWWWWWWWWWWWWWWWUW......",
                    "..WWWWWWWWWWWWWWWWWWUW......",
                    "..WWWWWWWWWWWWWWWWWUUW......",
                    "...WWWWWWWWWWWWWWWUUUW......",
                    "....WWWWU..WWWW..UWWWW......",
                    ".....UUU....UU....UUU......."
                };
                drawOutlinedSprite(g2, cx, cy, pixelSize, tallGhost, pal);
                break;
            case 3:
                String[] tallEightLegSpider = {
                    "........YYYYYYYYYY..........",
                    "......ZYYYYYYYYYYYYZ........",
                    ".....ZZZYYYYYYYYYYZZZ.......",
                    "....ZZZZZZZZZZZZZZZZZZ......",
                    "..ZZ..ZZZZZZZZZZZZZZ..ZZ....",
                    ".ZZ..ZZZZRRZEEEZRRZZZZZ..ZZ.",
                    "..ZZ..ZZZZZZZZZZZZZZZZ..ZZ..",
                    ".ZZ..ZZZZZZZZZZZZZZZZZZ..ZZ.",
                    "..ZZ..ZZZZZZZZZZZZZZZZ..ZZ..",
                    ".ZZ..ZZZZZZZZZZZZZZZZZZ..ZZ.",
                    "..ZZ..ZZZZZZZZZZZZZZZZ..ZZ..",
                    ".ZZ....ZZZZZZZZZZZZZZ....ZZ.",
                    "..ZZ....ZZZZZZZZZZZZ....ZZ..",
                    ".ZZ.......ZZZZZZZZZZ.....ZZ."
                };
                drawOutlinedSprite(g2, cx, cy, pixelSize, tallEightLegSpider, pal);
                break;
            case 4:
                String[] tallOwl = {
                    "......KK..........KK........",
                    ".....KKKKTTTTTTKKKK.........",
                    "....KKKKKKKKKKKKKKKK........",
                    "...KKKFFFFFFFFFFFFKKK.......",
                    "..KKKFFFEFFFFFFEFFFKKK......",
                    "..KKKFFRRFFGGFFRRFFKKK......",
                    "..KKKFFFFFFGGFFFFFFKKK......",
                    "..KKKTFFFFFFFFFFFFTKKK......",
                    ".KKKKTTFFTTEETTEFTTKKKK.....",
                    ".KKKKTTTTTTTTTTTTTTKKKK.....",
                    ".KKKKKTFFTTFFTTFFTTKKKK.....",
                    ".KKKKTTTTTTTTTTTTTTKKKK.....",
                    ".KKKKKTFFTTFFTTFFTTKKKK.....",
                    ".KKKKTTTTTTTTTTTTTTKKKK.....",
                    "..KKKKKTFFTTFFTTFFKKKK......",
                    "...KKKKKKTTTTTTTTKKKK.......",
                    ".....GGGGGG....GGGGGG......."
                };
                drawOutlinedSprite(g2, cx, cy, pixelSize, tallOwl, pal);
                break;
        }
    }

    // ==================== 底部五大放大版黑框像素按鈕 ====================
    static class PixelMenuButton extends JButton {
        private final String label;
        private final int iconType;
        private boolean hovered = false;

        PixelMenuButton(String label, int iconType) {
            this.label = label;
            this.iconType = iconType;
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setCursor(new Cursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            int w = getWidth(), h = getHeight();

            g2.setColor(COL_BORDER_OUTER);
            g2.fillRect(0, 0, w, h);
            g2.setColor(hovered ? COL_ACCENT_GOLD : COL_BORDER_LIGHT);
            g2.fillRect(3, 3, w - 6, h - 6);
            g2.setColor(hovered ? new Color(0x7D8597) : new Color(0x5C677D));
            g2.fillRect(6, 6, w - 12, h - 12);

            int cx = w / 2;
            int cy = h / 2 - 18;
            drawLargeOutlinedMenuIcon(g2, cx, cy, iconType);

            int fontScale = 3;
            int textW = PixelBitmapFont.getTextWidth(label, fontScale);
            int textX = (w - textW) / 2;
            int textY = h - 26;
            PixelBitmapFont.drawPixelText(g2, label, textX, textY, fontScale,
                hovered ? COL_ACCENT_GOLD : Color.WHITE, COL_BORDER_OUTER);
        }

        private void drawLargeOutlinedMenuIcon(Graphics2D g2, int cx, int cy, int type) {
            Map<Character, Color> pal = new HashMap<>();
            pal.put('G', new Color(0xADB5BD));
            pal.put('W', Color.WHITE);
            pal.put('O', new Color(0xF77F00));
            pal.put('Y', COL_ACCENT_GOLD);
            pal.put('D', new Color(0xE09F3E));
            pal.put('C', new Color(0x90E0EF));
            pal.put('B', new Color(0x00B4D8));
            pal.put('E', new Color(0x1D1E2C));
            pal.put('R', new Color(0xFF595E));
            pal.put('K', new Color(0x2B2D42));
            pal.put('L', new Color(0x5C6378));
            pal.put('H', new Color(0xCBD5E1));
            pal.put('S', new Color(0x7C8B9E));
            pal.put('M', new Color(0x526071));

            int p = 4;
            switch (type) {
                case 0:
                    String[] friendsIcon = {
                        ".G...G...O...O.",
                        ".GG.GG...OO.OO.",
                        "GGGGGGG.OOOOOOO",
                        "GGEGEGG.OOEOEOO",
                        "GGGRGGG.OOOROOO",
                        "GGGGGGG.OOOOOOO",
                        "GGGGGGG.OOOOOOO",
                        ".GGGGG...OOOOO."
                    };
                    drawOutlinedSprite(g2, cx, cy, p, friendsIcon, pal);
                    break;
                case 1:
                    String[] chatIcon = {
                        "..WWWWWWWWWWW..",
                        ".WCCCCCCCCCCCW.",
                        "WCCCCCCCCCCCCCW",
                        "WCCEECCEECCEECC",
                        "WCCEECCEECCEECC",
                        "WCCCCCCCCCCCCCB",
                        "WCCCCCCCCCCCCCB",
                        ".BCCCCCCCCCCBB.",
                        "..BBCCCBBBBBB..",
                        "...BCC.........",
                        "...BC.........."
                    };
                    drawOutlinedSprite(g2, cx, cy, p, chatIcon, pal);
                    break;
                case 2:
                    String[] bombIcon = {
                        "..........R.Y..",
                        ".........Y.O.R.",
                        "........G..Y...",
                        "......GGGG.....",
                        "....KKKKKKKK...",
                        "...KKLLKKKKKK..",
                        "..KKLLKKKKKKKK.",
                        "..KKKKKKKKKKKK.",
                        "..KKKKKKKKKKKK.",
                        "...KKKKKKKKKK..",
                        "....KKKKKKKK..."
                    };
                    drawOutlinedSprite(g2, cx, cy, p, bombIcon, pal);
                    break;
                case 3:
                    String[] trophyIcon = {
                        "...YYYYYYYYY...",
                        ".YYYYWYYYYYYYY.",
                        "YY.YYWYYYYYY.YY",
                        "YY.YYWYYYYYD.YY",
                        "YYYYYYYYYYD.YY.",
                        ".YYYYYYYYYDD...",
                        "..YYYYYYYDD....",
                        ".....YYYYD.....",
                        ".....YYD.......",
                        "....YYYYD......",
                        "..DDDDDDDDD...."
                    };
                    drawOutlinedSprite(g2, cx, cy, p, trophyIcon, pal);
                    break;
                case 4:
                    String[] singleSteelGear = {
                        "......HHH......",
                        "..HH..HHH..HH..",
                        ".HHHHSSSSSHHHH.",
                        ".HSSSSSSSSSSSH.",
                        "..SSSSSSSSSSS..",
                        "..SSSS...SSSS..",
                        "HHSSS.....SSSHH",
                        "SSSSS.....SSSSS",
                        "MMSSS.....SSSMM",
                        "..SSSS...SSSS..",
                        "..SSSSSSSSSSS..",
                        ".MSSSSSSSSSSSM.",
                        ".MMMMSSSSSMMMM.",
                        "..MM..MMM..MM..",
                        "......MMM......"
                    };
                    drawOutlinedSprite(g2, cx, cy, p, singleSteelGear, pal);
                    break;
            }
        }
    }

    // ==================== 延伸遊戲介面模組 ====================
    enum GameModeType {
        SINGLE_1P("單人經典模式", "1P CLASSIC", 1),
        BATTLE_2P("雙人回合對戰", "2P TURN BATTLE", 2),
        COOP_6P("多人大亂鬥", "MULTIPLAYER (6P BRAWL)", 6),
        FFA_6P("六人大亂鬥", "MULTIPLAYER (6P)", 6);

        final String zhName;
        final String shortEn;
        final int maxPlayers;

        GameModeType(String zhName, String shortEn, int maxPlayers) {
            this.zhName = zhName;
            this.shortEn = shortEn;
            this.maxPlayers = maxPlayers;
        }
    }

    enum GameItemType {
        SMOKE_BOMB("煙霧彈", "SMOKE", "遮蔽對手視野 2 回合，干擾對手判斷！"),
        SHIELD("防護罩", "SHIELD", "開啟護盾，抵擋一次踩到地雷的爆炸傷害！"),
        REVIVE_POTION("復活藥水", "REVIVE", "踩雷陣亡時自動觸發復活並封鎖該地雷！"),
        FLASH_INSIGHT("靈光一現", "INSIGHT", "自動尋找並安全揭開一片無雷區域！"),
        RADAR_SCAN("雷達掃描", "RADAR", "點擊棋盤任意處掃描 3x3 區域，標記地雷並開啟安全格！");

        final String zhName;
        final String enShort;
        final String desc;

        GameItemType(String zhName, String enShort, String desc) {
            this.zhName = zhName;
            this.enShort = enShort;
            this.desc = desc;
        }
    }

    static class GameParticipant {
        final String id;
        final String seatTag;
        final String name;
        final String title;
        final int level;
        final int petType;
        final boolean isHuman;
        final boolean isLocalMe;
        int score = 0;
        boolean shieldActive = false;
        int smokeTurnsRemaining = 0;
        final Map<GameItemType, Integer> inventory = new LinkedHashMap<>();

        GameParticipant(String id, String seatTag, String name, String title, int level,
                        int petType, boolean isHuman, boolean isLocalMe) {
            this.id = id;
            this.seatTag = seatTag;
            this.name = name;
            this.title = title;
            this.level = level;
            this.petType = petType;
            this.isHuman = isHuman;
            this.isLocalMe = isLocalMe;
            for (GameItemType item : GameItemType.values()) {
                inventory.put(item, 0);
            }
        }
    }

    interface GameObserver {
        void onGameUpdated(String statusBanner);
        void onLogEvent(String message);
        void onMatchEnded(boolean victory, String title, String summary);
    }

    interface BoardInteractionState {
        String getStateHint();
        void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c);
    }

    static class NormalPlayState implements BoardInteractionState {
        @Override
        public String getStateHint() {
            return "左鍵揭開格子（首開不計分，後續每格 +15 分，翻格機率掉落隨機道具） | 右鍵插旗標記";
        }

        @Override
        public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {
            ctx.performHumanReveal(r, c);
        }
    }

    static class RadarTargetingState implements BoardInteractionState {
        @Override
        public String getStateHint() {
            return "[雷達掃描瞄準中] 請點擊棋盤任意格進行 3x3 掃描！（右鍵取消）";
        }

        @Override
        public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {
            ctx.executeRadarScanAt(r, c);
        }
    }

    static class MatchEndedState implements BoardInteractionState {
        @Override
        public String getStateHint() {
            return "本局對戰已結束！可點擊上方「重新開局」或「返回主選單」";
        }

        @Override
        public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {}
    }

    private static void drawItemPixelIcon(Graphics2D g2, int cx, int cy, int pixelSize, GameItemType item) {
        Map<Character, Color> pal = new HashMap<>();
        pal.put('K', new Color(0x343A40));
        pal.put('L', new Color(0x6C757D));
        pal.put('R', new Color(0xFF4D6D));
        pal.put('Y', COL_ACCENT_GOLD);
        pal.put('G', new Color(0x4CAF50));
        pal.put('E', new Color(0x80ED99));
        pal.put('W', Color.WHITE);
        pal.put('S', new Color(0xADB5BD));
        pal.put('D', new Color(0x495057));
        pal.put('B', new Color(0x3A86FF));
        pal.put('C', new Color(0xCAF0F8));

        switch (item) {
            case SMOKE_BOMB:
                drawOutlinedSprite(g2, cx, cy, pixelSize, new String[]{
                    "......R.Y..",".....Y.R...",".....D.....","...KKKKK...","..KKLLKKK..",
                    ".KKLLKKKKK.",".KKKKKKKKK.",".KKKKKKKKK.","..KKKKKKK..","...KKKKK..."
                }, pal);
                break;
            case SHIELD:
                drawOutlinedSprite(g2, cx, cy, pixelSize, new String[]{
                    "..SSSSSSS..",".SGGGGGGGS.","SGGGGWGGGGS","SGGGGWGGGGS","SGGWWWWWGSS",
                    "SGGGGWGGGGS",".SGGGGGGGS.",".SGGGGGGGS.","..SGGGGGS..","...SGGGS...","....SSS...."
                }, pal);
                break;
            case REVIVE_POTION:
                drawOutlinedSprite(g2, cx, cy, pixelSize, new String[]{
                    "....SSS....","....CCC....","...CCCCC...","..CCWWCCC..",".CCGGGGGCC.",
                    ".CGGGGEEGC.",".CGGGGEEGC.",".CGGGGGGGC.","..CGGGGGC..","...CCCCC..."
                }, pal);
                break;
            case FLASH_INSIGHT:
                drawOutlinedSprite(g2, cx, cy, pixelSize, new String[]{
                    ".....Y.....","....YYY..Y.","...YYYYY...","..YYWWYYY..","..YYYYYYY..",
                    "..YYYYYYY..","...YYYYY...","....SSS....","....DDD....",".....D....."
                }, pal);
                break;
            case RADAR_SCAN:
                drawOutlinedSprite(g2, cx, cy, pixelSize, new String[]{
                    "...SSSSS...","..SCCCCCS..",".SCCCCRCCS.","SCCCCRRCCCS","SCCCWRWCCCS",
                    "SCCCCBBCCCS","SCCCCBCCCCS",".SCCCCCCCS.","..SCCCCCS..","...SSSSS..."
                }, pal);
                break;
        }
    }

    // ==================== 完整全螢幕遊戲對戰主視窗 ====================
    static class MinesweepingGameFrame extends JFrame implements GameObserver {
        private final MinesweepingMainMenu mainMenu;
        private final GameModeType mode;
        private final int rows;
        private final int cols;
        private final int totalMines;
        private final long boardSeed;
        private final boolean fillBots;
        private final List<RoomMember> initialRoster;

        private final boolean[][] mines;
        private final boolean[][] revealed;
        private final boolean[][] flagged;
        private final boolean[][] radarMarked;
        private final int[][] adjacent;
        private final GameItemType[][] hiddenTileDrops;
        private final GameItemType[][] revealedDropMarks;

        private boolean minesInitialized = false;
        private boolean firstRevealCompleted = false;
        private boolean statsRecordedForMatch = false;
        private int explodedR = -1, explodedC = -1;

        private final List<GameParticipant> players = new ArrayList<>();
        private GameParticipant localPlayer;
        private int activeTurnIndex = 0;
        private boolean flagToolMode = false;
        private int remainingSeconds;
        private int scoreMilestoneCount = 0;
        private Point hoverCell = null;
        private int smokeCenterR = -1, smokeCenterC = -1;

        private BoardInteractionState currentState = new NormalPlayState();

        private PixelMarqueeLabel topCenterTitle;
        private PixelTextLabel topTimerLabel;
        private PixelTextLabel topTurnOrGoalLabel;
        private PixelTextLabel bottomRuleBanner;
        private JLabel stateHintLabel;
        private BoardCanvasPanel boardCanvas;
        private LiveLeaderboardPanel liveLeaderboardPanel;
        private InGameChatPanel inGameChatPanel;
        private final List<PlayerCardPanel> playerCardPanels = new ArrayList<>();
        private JPanel bottomItemDock;
        private JButton flagToggleBtn;
        private javax.swing.Timer gameClockTimer;
        private javax.swing.Timer botActivityTimer;

        MinesweepingGameFrame(MinesweepingMainMenu mainMenu, GameModeType mode, int rows, int cols, int totalMines,
                              long boardSeed, boolean fillBots, List<RoomMember> initialRoster) {
            this.mainMenu = mainMenu;
            this.mode = mode;
            this.rows = rows;
            this.cols = cols;
            this.totalMines = totalMines;
            this.boardSeed = boardSeed;
            this.fillBots = fillBots;
            this.initialRoster = initialRoster;

            this.mines = new boolean[rows][cols];
            this.revealed = new boolean[rows][cols];
            this.flagged = new boolean[rows][cols];
            this.radarMarked = new boolean[rows][cols];
            this.adjacent = new int[rows][cols];
            this.hiddenTileDrops = new GameItemType[rows][cols];
            this.revealedDropMarks = new GameItemType[rows][cols];

            PixelSoundEngine.switchBgmTrack(PixelSoundEngine.BgmTrack.INGAME);

            initParticipants();
            initTimers();

            setTitle("MINESWEEPING");
            setSize(1280, 800);
            setLocationRelativeTo(mainMenu);
            setResizable(true);
            setExtendedState(JFrame.MAXIMIZED_BOTH);
            setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    returnToMainMenu();
                }

                @Override
                public void windowClosed(WindowEvent e) {
                    PixelSoundEngine.switchBgmTrack(PixelSoundEngine.BgmTrack.LOBBY);
                }
            });

            PixelBackgroundPanel root = new PixelBackgroundPanel();
            root.setLayout(new BorderLayout(12, 10));
            root.setBorder(BorderFactory.createEmptyBorder(10, 14, 12, 14));
            root.add(buildTopHud(), BorderLayout.NORTH);
            root.add(buildCenterArena(), BorderLayout.CENTER);
            root.add(buildBottomHud(), BorderLayout.SOUTH);
            setContentPane(root);

            onGameUpdated(currentState.getStateHint());
        }

        private void initParticipants() {
            for (int i = 0; i < initialRoster.size(); i++) {
                RoomMember rm = initialRoster.get(i);
                PetInfo pet = mainMenu.pets[Math.max(0, Math.min(mainMenu.pets.length - 1, rm.petType))];
                boolean isMe = rm.id.equals(mainMenu.playerId);
                int displayLv = isMe ? mainMenu.playerLevel : 1;
                GameParticipant gp = new GameParticipant(
                    rm.id, "P" + (i + 1), rm.name, pet.title, displayLv, rm.petType, true, isMe);
                gp.inventory.put(GameItemType.SHIELD, 1);
                gp.inventory.put(GameItemType.RADAR_SCAN, 1);
                gp.inventory.put(GameItemType.FLASH_INSIGHT, 1);
                gp.inventory.put(GameItemType.SMOKE_BOMB, 1);
                gp.inventory.put(GameItemType.REVIVE_POTION, 1);
                players.add(gp);
                if (isMe) localPlayer = gp;
            }
            if (localPlayer == null && !players.isEmpty()) {
                localPlayer = players.get(0);
            }

            String[][] botPresets = {
                {"BOT_2", "SORA-KUN", "NIGHT WING", "1"},
                {"BOT_3", "BOO-PAL", "SPOOKY PAL", "2"},
                {"BOT_4", "SPIDEY", "WEB WEAVER", "3"},
                {"BOT_5", "HOOT-OWL", "WISE OWL", "4"},
                {"BOT_6", "MOON-CAT", "NYAN APPRENTICE", "0"}
            };
            int botIdx = 0;
            while (fillBots && players.size() < mode.maxPlayers && botIdx < botPresets.length) {
                String[] bp = botPresets[botIdx++];
                GameParticipant bot = new GameParticipant(
                    bp[0], "P" + (players.size() + 1), bp[1], bp[2],
                    mainMenu.playerLevel, Integer.parseInt(bp[3]), false, false);
                bot.inventory.put(GameItemType.SMOKE_BOMB, 2);
                players.add(bot);
            }

            if (mode == GameModeType.BATTLE_2P) {
                remainingSeconds = 30;
            } else if (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P) {
                remainingSeconds = 180;
            } else {
                remainingSeconds = 0;
            }
        }

        private void initTimers() {
            gameClockTimer = new javax.swing.Timer(1000, e -> {
                if (currentState instanceof MatchEndedState) return;
                if (mode == GameModeType.SINGLE_1P) {
                    remainingSeconds++;
                    topTimerLabel.setText("TIME: " + formatSeconds(remainingSeconds));
                } else if (mode == GameModeType.BATTLE_2P) {
                    remainingSeconds--;
                    if (remainingSeconds <= 10 && remainingSeconds > 0) {
                        PixelSoundEngine.playCountdownTickSfx(remainingSeconds);
                    }
                    topTimerLabel.setText("TIME: " + formatSeconds(Math.max(0, remainingSeconds)));
                    topTimerLabel.setForeground(remainingSeconds <= 10 ? new Color(0xFF595E) : COL_ACCENT_GOLD);
                    if (remainingSeconds <= 0 && players.get(activeTurnIndex).isLocalMe) {
                        onLogEvent("回合時間到！自動交換行動權！");
                        advanceTurnIn2PAndBroadcast();
                    }
                } else {
                    remainingSeconds--;
                    if (remainingSeconds <= 10 && remainingSeconds > 0) {
                        PixelSoundEngine.playCountdownTickSfx(remainingSeconds);
                    }
                    topTimerLabel.setText("TIME: " + formatSeconds(Math.max(0, remainingSeconds)));
                    topTimerLabel.setForeground(remainingSeconds <= 10 ? new Color(0xFF595E) : COL_ACCENT_GOLD);
                    if (remainingSeconds <= 0) {
                        evaluateTimedMultiplayerEnd();
                    }
                }
            });
            gameClockTimer.start();

            boolean hasAiBots = false;
            for (GameParticipant p : players) {
                if (!p.isHuman) { hasAiBots = true; break; }
            }
            if (hasAiBots && (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P) && mainMenu.isRoomHost) {
                botActivityTimer = new javax.swing.Timer(2600, e -> {
                    if (currentState instanceof MatchEndedState || !minesInitialized) return;
                    simulateOneBotStepIn6P();
                });
                botActivityTimer.start();
            }
        }

        private String formatSeconds(int sec) {
            return String.format("%02d:%02d", sec / 60, sec % 60);
        }

        private JPanel buildTopHud() {
            JPanel topBar = new JPanel(new BorderLayout(10, 0));
            topBar.setOpaque(false);
            topBar.setPreferredSize(new Dimension(1100, 52));

            JPanel leftGroup = new JPanel(new BorderLayout(8, 0));
            leftGroup.setOpaque(false);

            JButton backBtn = createCutePixelButton("← 返回主選單", COL_PANEL_BG, COL_ACCENT_ORANGE);
            backBtn.setPreferredSize(new Dimension(150, 50));
            backBtn.addActionListener(e -> {
                PixelSoundEngine.playClickSfx();
                returnToMainMenu();
            });

            topCenterTitle = new PixelMarqueeLabel("MINESWEEPING FRIENDS - " + mode.shortEn, COL_ACCENT_ORANGE, COL_PANEL_BG, 3);
            topCenterTitle.setBorder(createPixelBorder(new Color(0x6D6875), 4));

            leftGroup.add(backBtn, BorderLayout.WEST);
            leftGroup.add(topCenterTitle, BorderLayout.CENTER);

            JPanel rightGroup = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            rightGroup.setOpaque(false);

            String initTime = (mode == GameModeType.SINGLE_1P) ? "TIME: 00:00" : "TIME: " + formatSeconds(remainingSeconds);
            topTimerLabel = new PixelTextLabel(initTime, COL_ACCENT_GOLD, COL_BG_DARK, 3);
            topTimerLabel.setPreferredSize(new Dimension(185, 50));
            topTimerLabel.setBorder(createPixelBorder(new Color(0x6D6875), 4));

            topTurnOrGoalLabel = new PixelTextLabel(getTopRightStatusText(), COL_ACCENT_GOLD, COL_PANEL_BG, 2);
            topTurnOrGoalLabel.setPreferredSize(new Dimension(245, 50));
            topTurnOrGoalLabel.setBorder(createPixelBorder(COL_ACCENT_GOLD, 4));

            JButton restartBtn = createCutePixelButton("重新開局", COL_ACCENT_GOLD, Color.BLACK);
            restartBtn.setPreferredSize(new Dimension(110, 50));
            restartBtn.addActionListener(e -> {
                PixelSoundEngine.playClickSfx();
                returnToMainMenu();
                mainMenu.openPlayModesPixelDialog();
            });

            rightGroup.add(topTimerLabel);
            rightGroup.add(topTurnOrGoalLabel);
            rightGroup.add(restartBtn);

            topBar.add(leftGroup, BorderLayout.CENTER);
            topBar.add(rightGroup, BorderLayout.EAST);
            return topBar;
        }

        private String getTopRightStatusText() {
            if (mode == GameModeType.BATTLE_2P && !players.isEmpty()) {
                return "輪到 " + players.get(activeTurnIndex).name + " 行動";
            } else if (mode == GameModeType.COOP_6P) {
                return "6P CO-OP TEAM!";
            } else if (mode == GameModeType.FFA_6P) {
                return "HIGHEST SCORE WINS!";
            }
            return "MINES LEFT: " + getRemainingMinesCount();
        }

        private JPanel buildCenterArena() {
            JPanel arena = new JPanel(new BorderLayout(14, 0));
            arena.setOpaque(false);
            playerCardPanels.clear();
            liveLeaderboardPanel = new LiveLeaderboardPanel();

            if (mode == GameModeType.SINGLE_1P) {
                JPanel leftCol = new JPanel(new BorderLayout());
                leftCol.setOpaque(false);
                leftCol.setPreferredSize(new Dimension(265, 600));
                PlayerCardPanel p1Card = new PlayerCardPanel(players.get(0), true);
                playerCardPanels.add(p1Card);
                leftCol.add(p1Card, BorderLayout.CENTER);

                JPanel rightSidebar = new JPanel(new BorderLayout(0, 10));
                rightSidebar.setOpaque(false);
                rightSidebar.setPreferredSize(new Dimension(275, 600));
                liveLeaderboardPanel.setPreferredSize(new Dimension(275, 130));
                rightSidebar.add(liveLeaderboardPanel, BorderLayout.NORTH);
                rightSidebar.add(buildSinglePlayerGuidePanel(), BorderLayout.CENTER);

                arena.add(leftCol, BorderLayout.WEST);
                arena.add(rightSidebar, BorderLayout.EAST);
            } else if (mode == GameModeType.BATTLE_2P) {
                JPanel leftSidebar = new JPanel(new BorderLayout(0, 8));
                leftSidebar.setOpaque(false);
                leftSidebar.setPreferredSize(new Dimension(280, 600));
                PlayerCardPanel p1Card = new PlayerCardPanel(players.get(0), players.get(0).isLocalMe);
                playerCardPanels.add(p1Card);
                leftSidebar.add(p1Card, BorderLayout.CENTER);
                inGameChatPanel = new InGameChatPanel();
                inGameChatPanel.setPreferredSize(new Dimension(280, 235));
                leftSidebar.add(inGameChatPanel, BorderLayout.SOUTH);

                JPanel rightSidebar = new JPanel(new BorderLayout(0, 10));
                rightSidebar.setOpaque(false);
                rightSidebar.setPreferredSize(new Dimension(280, 600));
                liveLeaderboardPanel.setPreferredSize(new Dimension(280, 145));
                rightSidebar.add(liveLeaderboardPanel, BorderLayout.NORTH);
                if (players.size() > 1) {
                    PlayerCardPanel p2Card = new PlayerCardPanel(players.get(1), players.get(1).isLocalMe);
                    playerCardPanels.add(p2Card);
                    rightSidebar.add(p2Card, BorderLayout.CENTER);
                }
                arena.add(leftSidebar, BorderLayout.WEST);
                arena.add(rightSidebar, BorderLayout.EAST);
            } else {
                JPanel leftSidebar = new JPanel(new BorderLayout(0, 8));
                leftSidebar.setOpaque(false);
                leftSidebar.setPreferredSize(new Dimension(280, 600));
                JPanel leftPlayersGrid = new JPanel(new GridLayout(3, 1, 0, 6));
                leftPlayersGrid.setOpaque(false);
                JPanel rightPlayersGrid = new JPanel(new GridLayout(3, 1, 0, 8));
                rightPlayersGrid.setOpaque(false);

                for (int i = 0; i < players.size(); i++) {
                    PlayerCardPanel card = new PlayerCardPanel(players.get(i), players.get(i).isLocalMe);
                    playerCardPanels.add(card);
                    if (i % 2 == 0) leftPlayersGrid.add(card);
                    else rightPlayersGrid.add(card);
                }

                inGameChatPanel = new InGameChatPanel();
                inGameChatPanel.setPreferredSize(new Dimension(280, 235));
                leftSidebar.add(leftPlayersGrid, BorderLayout.CENTER);
                leftSidebar.add(inGameChatPanel, BorderLayout.SOUTH);

                JPanel rightSidebar = new JPanel(new BorderLayout(0, 8));
                rightSidebar.setOpaque(false);
                rightSidebar.setPreferredSize(new Dimension(285, 600));
                liveLeaderboardPanel.setPreferredSize(new Dimension(285, 235));
                rightSidebar.add(liveLeaderboardPanel, BorderLayout.NORTH);
                rightSidebar.add(rightPlayersGrid, BorderLayout.CENTER);

                arena.add(leftSidebar, BorderLayout.WEST);
                arena.add(rightSidebar, BorderLayout.EAST);
            }

            JPanel boardWrapper = new JPanel(new BorderLayout(0, 6));
            boardWrapper.setBackground(COL_BG_DARK);
            boardWrapper.setBorder(createPixelBorder(new Color(0xB5838D), 6));
            boardCanvas = new BoardCanvasPanel();
            boardWrapper.add(boardCanvas, BorderLayout.CENTER);

            if (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P) {
                bottomItemDock = buildCompactItemBar(localPlayer);
                boardWrapper.add(bottomItemDock, BorderLayout.SOUTH);
            }

            arena.add(boardWrapper, BorderLayout.CENTER);
            return arena;
        }

        private JPanel buildSinglePlayerGuidePanel() {
            JPanel panel = new JPanel(new BorderLayout(6, 8));
            panel.setBackground(COL_PANEL_BG);
            panel.setBorder(createPixelBorder(new Color(0x6D6875), 8));

            PixelTextLabel title = new PixelTextLabel("ITEM & RULE GUIDE", COL_ACCENT_GOLD, null, 2);
            title.setPreferredSize(new Dimension(220, 26));
            panel.add(title, BorderLayout.NORTH);

            JTextArea guideText = new JTextArea();
            guideText.setEditable(false);
            guideText.setLineWrap(true);
            guideText.setWrapStyleWord(true);
            guideText.setBackground(COL_BG_DARK);
            guideText.setForeground(Color.WHITE);
            guideText.setFont(getCuteCjkFont(13));
            guideText.setBorder(createPixelBorder(COL_BORDER_LIGHT, 6));
            guideText.setText(
                "【操作與計分】\n" +
                "• 左鍵：揭開安全格（首開不計分，後續每格 +15 分）\n" +
                "• 右鍵：插上紅旗標記地雷\n" +
                "• 數字連點：周圍旗數相符時自動展開鄰格\n\n" +
                "【經驗值成長】\n" +
                "• 所有玩家從 LV.1 起步，對戰結束依據分數與勝敗獲得 EXP！\n\n" +
                "【五大特色道具】\n" +
                "1. 煙霧彈：干擾對手視野 2 回合\n" +
                "2. 防護罩：抵擋一次踩雷爆炸\n" +
                "3. 復活藥水：踩雷自動復活封雷\n" +
                "4. 靈光一現：自動開啟安全區域\n" +
                "5. 雷達掃描：3x3 區域透視掃描"
            );
            panel.add(guideText, BorderLayout.CENTER);
            return panel;
        }

        private JPanel buildBottomHud() {
            JPanel bottom = new JPanel(new BorderLayout(10, 0));
            bottom.setOpaque(false);
            bottom.setPreferredSize(new Dimension(1100, 56));

            JPanel bannerBox = new JPanel(new GridLayout(2, 1));
            bannerBox.setBackground(COL_PANEL_BG);
            bannerBox.setBorder(createPixelBorder(new Color(0xB5838D), 3));

            String bannerText = (mode == GameModeType.FFA_6P)
                ? "ALL PLAYERS - FREE-FOR-ALL! | RANDOM ITEM DROPS & LIVE CHAT!"
                : (mode == GameModeType.COOP_6P)
                ? "ALL PLAYERS - CO-OP MISSION! | RANDOM ITEM DROPS & LIVE CHAT!"
                : (mode == GameModeType.BATTLE_2P)
                ? "2P TURN BATTLE! | RANDOM ITEM DROPS & LIVE CHAT!"
                : "CLASSIC MINESWEEPER | RANDOM ITEM DROPS ACTIVE!";

            bottomRuleBanner = new PixelTextLabel(bannerText, COL_ACCENT_GOLD, null, 2);
            stateHintLabel = new JLabel(currentState.getStateHint(), SwingConstants.CENTER);
            stateHintLabel.setFont(getCuteCjkFont(14));
            stateHintLabel.setForeground(Color.WHITE);

            bannerBox.add(bottomRuleBanner);
            bannerBox.add(stateHintLabel);

            flagToggleBtn = createCutePixelButton("插旗模式：關閉 (左鍵揭開)", COL_PANEL_BG, COL_ACCENT_CYAN);
            flagToggleBtn.setPreferredSize(new Dimension(255, 52));
            flagToggleBtn.addActionListener(e -> {
                PixelSoundEngine.playClickSfx();
                flagToolMode = !flagToolMode;
                if (flagToolMode) {
                    flagToggleBtn.setText("插旗模式：開啟 (左鍵插旗)");
                    flagToggleBtn.setBackground(COL_ACCENT_ORANGE);
                    flagToggleBtn.setForeground(Color.BLACK);
                } else {
                    flagToggleBtn.setText("插旗模式：關閉 (左鍵揭開)");
                    flagToggleBtn.setBackground(COL_PANEL_BG);
                    flagToggleBtn.setForeground(COL_ACCENT_CYAN);
                }
            });

            bottom.add(bannerBox, BorderLayout.CENTER);
            bottom.add(flagToggleBtn, BorderLayout.EAST);
            return bottom;
        }

        private synchronized void initializeMinesWithSeed(int safeR, int safeC) {
            if (minesInitialized) return;
            Random rand = new Random(boardSeed);
            int placed = 0;
            while (placed < totalMines) {
                int r = rand.nextInt(rows);
                int c = rand.nextInt(cols);
                if (mines[r][c]) continue;
                if (Math.abs(r - safeR) <= 1 && Math.abs(c - safeC) <= 1) continue;
                mines[r][c] = true;
                placed++;
            }

            List<int[]> safePool = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (mines[r][c]) {
                        adjacent[r][c] = -1;
                    } else {
                        int count = 0;
                        for (int dr = -1; dr <= 1; dr++) {
                            for (int dc = -1; dc <= 1; dc++) {
                                int nr = r + dr, nc = c + dc;
                                if (nr >= 0 && nr < rows && nc >= 0 && nc < cols && mines[nr][nc]) {
                                    count++;
                                }
                            }
                        }
                        adjacent[r][c] = count;
                        if (!(r == safeR && c == safeC)) {
                            safePool.add(new int[]{r, c});
                        }
                    }
                }
            }

            Collections.shuffle(safePool, rand);
            int dropCount = Math.max(2, safePool.size() / 12);
            GameItemType[] itemTypes = GameItemType.values();
            for (int i = 0; i < Math.min(dropCount, safePool.size()); i++) {
                int[] pos = safePool.get(i);
                hiddenTileDrops[pos[0]][pos[1]] = itemTypes[rand.nextInt(itemTypes.length)];
            }
            minesInitialized = true;
        }

        private GameParticipant findParticipantById(String id) {
            if (id == null) return null;
            for (GameParticipant p : players) {
                if (p.id.equals(id)) return p;
            }
            return null;
        }

        void performHumanReveal(int r, int c) {
            if (mode == GameModeType.BATTLE_2P && !players.get(activeTurnIndex).isLocalMe) {
                onGameUpdated("現在是對手 " + players.get(activeTurnIndex).name + " 的回合，請稍候！");
                return;
            }
            if (r < 0 || r >= rows || c < 0 || c >= cols) return;
            if (flagToolMode) {
                toggleFlagAt(r, c);
                return;
            }
            if (flagged[r][c]) return;
            if (revealed[r][c]) {
                chordRevealAround(r, c, localPlayer, true);
                return;
            }

            if (!minesInitialized) {
                initializeMinesWithSeed(r, c);
                mainMenu.sendNetworkMessage("INIT_BOARD|" + r + "|" + c);
            }

            if (localPlayer.smokeTurnsRemaining > 0) {
                localPlayer.smokeTurnsRemaining--;
                if (localPlayer.smokeTurnsRemaining == 0) {
                    smokeCenterR = -1;
                    smokeCenterC = -1;
                }
            }

            mainMenu.sendNetworkMessage("ACT_REVEAL|" + localPlayer.id + "|" + r + "|" + c);
            revealCellForPlayer(r, c, localPlayer);

            if (!(currentState instanceof MatchEndedState) && mode == GameModeType.BATTLE_2P) {
                advanceTurnIn2PAndBroadcast();
            }
        }

        private void toggleFlagAt(int r, int c) {
            if (currentState instanceof MatchEndedState || revealed[r][c]) return;
            PixelSoundEngine.playClickSfx();
            flagged[r][c] = !flagged[r][c];
            mainMenu.sendNetworkMessage("ACT_FLAG|" + localPlayer.id + "|" + r + "|" + c + "|" + flagged[r][c]);
            onGameUpdated(flagged[r][c] ? "已插上紅旗標記！" : "已取消旗幟標記。");
        }

        private void chordRevealAround(int r, int c, GameParticipant actor, boolean broadcast) {
            int num = adjacent[r][c];
            if (num <= 0) return;
            int flagCount = 0;
            for (int dr = -1; dr <= 1; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    int nr = r + dr, nc = c + dc;
                    if (nr >= 0 && nr < rows && nc >= 0 && nc < cols &&
                        (flagged[nr][nc] || radarMarked[nr][nc] || (revealed[nr][nc] && mines[nr][nc]))) {
                        flagCount++;
                    }
                }
            }
            if (flagCount == num) {
                if (broadcast) {
                    mainMenu.sendNetworkMessage("ACT_CHORD|" + actor.id + "|" + r + "|" + c);
                }
                boolean openedAny = false;
                for (int dr = -1; dr <= 1; dr++) {
                    for (int dc = -1; dc <= 1; dc++) {
                        int nr = r + dr, nc = c + dc;
                        if (nr >= 0 && nr < rows && nc >= 0 && nc < cols && !revealed[nr][nc] && !flagged[nr][nc]) {
                            revealCellForPlayer(nr, nc, actor);
                            openedAny = true;
                        }
                    }
                }
                if (openedAny && broadcast && !(currentState instanceof MatchEndedState) &&
                    mode == GameModeType.BATTLE_2P && actor.isLocalMe) {
                    advanceTurnIn2PAndBroadcast();
                }
            }
        }

        private void revealCellForPlayer(int r, int c, GameParticipant actor) {
            if (revealed[r][c] || flagged[r][c]) return;

            if (mines[r][c]) {
                // 防護罩抵擋：直接揭開該格並顯示地雷圖案
                if (actor.shieldActive) {
                    actor.shieldActive = false;
                    revealed[r][c] = true;
                    radarMarked[r][c] = true;
                    PixelSoundEngine.playItemSfx();
                    onGameUpdated("【防護罩生效】" + actor.name + " 成功抵擋了一次地雷爆炸並揭露該地雷！");
                    checkVictoryCondition();
                    return;
                }
                // 復活藥水發動：直接揭開該格並顯示地雷圖案
                int potions = actor.inventory.getOrDefault(GameItemType.REVIVE_POTION, 0);
                if (potions > 0) {
                    actor.inventory.put(GameItemType.REVIVE_POTION, potions - 1);
                    revealed[r][c] = true;
                    radarMarked[r][c] = true;
                    PixelSoundEngine.playItemSfx();
                    onGameUpdated("【復活藥水發動】" + actor.name + " 喝下復活藥水死裡逃生！已揭露該地雷！");
                    checkVictoryCondition();
                    return;
                }

                PixelSoundEngine.playBoomSfx();
                if (mode == GameModeType.SINGLE_1P) {
                    explodedR = r;
                    explodedC = c;
                    revealAllMines();
                    currentState = new MatchEndedState();
                    onMatchEnded(false, "GAME OVER - 踩到地雷！",
                        "很遺憾踩到了地雷！\n最終得分：" + actor.score + " 分  |  耗時：" + formatSeconds(remainingSeconds));
                } else {
                    // 踩到的地雷直接揭開並顯示地雷圖案（不再覆蓋旗子）
                    revealed[r][c] = true;
                    radarMarked[r][c] = true;
                    explodedR = r;
                    explodedC = c;
                    actor.score = Math.max(0, actor.score - 120);
                    onGameUpdated("BOOM！ " + actor.name + " 誤觸地雷 (-120 分)！");
                    checkVictoryCondition();
                }
                return;
            }

            List<GameItemType> foundBoardDrops = new ArrayList<>();
            int openedCount = floodReveal(r, c, foundBoardDrops);
            boolean isFirstReveal = !firstRevealCompleted;
            if (isFirstReveal) {
                firstRevealCompleted = true;
            }

            int gained = isFirstReveal ? 0 : (openedCount * 15 + (openedCount >= 6 ? 40 : 0));
            actor.score += gained;
            if (actor.isLocalMe) PixelSoundEngine.playClickSfx();

            if (!foundBoardDrops.isEmpty()) {
                for (GameItemType drop : foundBoardDrops) {
                    actor.inventory.put(drop, actor.inventory.getOrDefault(drop, 0) + 1);
                }
                if (actor.isLocalMe) PixelSoundEngine.playItemSfx();
                String lastDropName = foundBoardDrops.get(foundBoardDrops.size() - 1).zhName;
                onGameUpdated("寶箱掉落！" + actor.name + " 在棋盤中發現了【" + lastDropName + "】x" + foundBoardDrops.size() + " (+" + gained + " 分)");
            } else if (isFirstReveal) {
                onGameUpdated(actor.name + " 首次破冰揭開了 " + openedCount + " 格（首開不計分 +0 分）");
            } else {
                onGameUpdated(actor.name + " 揭開了 " + openedCount + " 格安全區域 (+" + gained + " 分)");
            }

            if (!isFirstReveal && actor.isLocalMe && Math.random() < 0.15) {
                GameItemType[] allItems = GameItemType.values();
                GameItemType luckyDrop = allItems[new Random().nextInt(allItems.length)];
                actor.inventory.put(luckyDrop, actor.inventory.getOrDefault(luckyDrop, 0) + 1);
                PixelSoundEngine.playSuccessSfx();
                mainMenu.sendNetworkMessage("ACT_DROP|" + actor.id + "|" + luckyDrop.name());
                onGameUpdated("★ 幸運掉落！" + actor.name + " 翻格隨機獲得了道具：【" + luckyDrop.zhName + "】！");
            } else if (actor.isLocalMe && actor.score / 250 > scoreMilestoneCount) {
                scoreMilestoneCount = actor.score / 250;
                GameItemType[] allItems = GameItemType.values();
                GameItemType reward = allItems[new Random().nextInt(allItems.length)];
                actor.inventory.put(reward, actor.inventory.getOrDefault(reward, 0) + 1);
                PixelSoundEngine.playSuccessSfx();
                mainMenu.sendNetworkMessage("ACT_DROP|" + actor.id + "|" + reward.name());
                onGameUpdated("連擊獎勵！獲得補給道具：【" + reward.zhName + "】！(+" + gained + " 分)");
            }

            checkVictoryCondition();
        }

        private int floodReveal(int startR, int startC, List<GameItemType> collectedDrops) {
            int count = 0;
            Queue<int[]> queue = new ArrayDeque<>();
            queue.offer(new int[]{startR, startC});
            revealed[startR][startC] = true;

            while (!queue.isEmpty()) {
                int[] cur = queue.poll();
                int r = cur[0], c = cur[1];
                count++;

                if (hiddenTileDrops[r][c] != null) {
                    GameItemType drop = hiddenTileDrops[r][c];
                    hiddenTileDrops[r][c] = null;
                    revealedDropMarks[r][c] = drop;
                    if (collectedDrops != null) collectedDrops.add(drop);
                }

                if (adjacent[r][c] == 0) {
                    for (int dr = -1; dr <= 1; dr++) {
                        for (int dc = -1; dc <= 1; dc++) {
                            int nr = r + dr, nc = c + dc;
                            if (nr >= 0 && nr < rows && nc >= 0 && nc < cols && !revealed[nr][nc] && !flagged[nr][nc] && !mines[nr][nc]) {
                                revealed[nr][nc] = true;
                                queue.offer(new int[]{nr, nc});
                            }
                        }
                    }
                }
            }
            return count;
        }

        void usePlayerItem(GameItemType item) {
            if (currentState instanceof MatchEndedState) return;
            if (mode == GameModeType.BATTLE_2P && !players.get(activeTurnIndex).isLocalMe) {
                onGameUpdated("請等待輪到你的回合再使用道具！");
                return;
            }
            int count = localPlayer.inventory.getOrDefault(item, 0);
            if (count <= 0) {
                onGameUpdated("道具【" + item.zhName + "】數量不足！");
                return;
            }

            switch (item) {
                case SHIELD:
                    if (localPlayer.shieldActive) {
                        onGameUpdated("你身上已經有啟動中的防護罩了！");
                        return;
                    }
                    localPlayer.inventory.put(item, count - 1);
                    localPlayer.shieldActive = true;
                    PixelSoundEngine.playItemSfx();
                    mainMenu.sendNetworkMessage("ACT_ITEM|" + localPlayer.id + "|SHIELD|" + localPlayer.id + "|0|0");
                    onGameUpdated("已啟動【防護罩】！下次踩到地雷將自動抵擋！");
                    break;
                case REVIVE_POTION:
                    PixelSoundEngine.playClickSfx();
                    onGameUpdated("【復活藥水】為被動保命道具：踩到地雷時會自動消耗並復活！");
                    break;
                case SMOKE_BOMB:
                    localPlayer.inventory.put(item, count - 1);
                    PixelSoundEngine.playItemSfx();
                    if (players.size() > 1) {
                        GameParticipant target = null;
                        for (GameParticipant p : players) {
                            if (!p.id.equals(localPlayer.id)) { target = p; break; }
                        }
                        if (target != null) {
                            target.smokeTurnsRemaining = 2;
                            localPlayer.score += 50;
                            int fogR = Math.max(2, Math.min(rows - 3, rows / 2));
                            int fogC = Math.max(2, Math.min(cols - 3, cols / 2));
                            mainMenu.sendNetworkMessage("ACT_ITEM|" + localPlayer.id + "|SMOKE_BOMB|" + target.id + "|" + fogR + "|" + fogC);
                            onGameUpdated("投擲【煙霧彈】！對手 " + target.name + " 視野被濃霧干擾 2 回合 (+50 分)！");
                        }
                    } else {
                        flagOneUnflaggedMine();
                        onGameUpdated("【煙霧彈】煙霧顯影！自動標記了一顆隱藏地雷！");
                    }
                    break;
                case FLASH_INSIGHT:
                    if (!minesInitialized) {
                        initializeMinesWithSeed(rows / 2, cols / 2);
                        mainMenu.sendNetworkMessage("INIT_BOARD|" + (rows / 2) + "|" + (cols / 2));
                    }
                    localPlayer.inventory.put(item, count - 1);
                    PixelSoundEngine.playItemSfx();
                    int[] chosen = findBestInsightCell();
                    if (chosen != null) {
                        mainMenu.sendNetworkMessage("ACT_ITEM|" + localPlayer.id + "|FLASH_INSIGHT|" + localPlayer.id + "|" + chosen[0] + "|" + chosen[1]);
                        applyFlashInsightAt(localPlayer, chosen[0], chosen[1]);
                    }
                    break;
                case RADAR_SCAN:
                    if (!minesInitialized) {
                        initializeMinesWithSeed(rows / 2, cols / 2);
                        mainMenu.sendNetworkMessage("INIT_BOARD|" + (rows / 2) + "|" + (cols / 2));
                    }
                    currentState = new RadarTargetingState();
                    PixelSoundEngine.playClickSfx();
                    onGameUpdated(currentState.getStateHint());
                    break;
            }
        }

        private int[] findBestInsightCell() {
            List<int[]> zeroCells = new ArrayList<>();
            List<int[]> safeCells = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (!revealed[r][c] && !mines[r][c] && !flagged[r][c]) {
                        safeCells.add(new int[]{r, c});
                        if (adjacent[r][c] == 0) zeroCells.add(new int[]{r, c});
                    }
                }
            }
            List<int[]> pool = !zeroCells.isEmpty() ? zeroCells : safeCells;
            if (pool.isEmpty()) return null;
            return pool.get(new Random().nextInt(pool.size()));
        }

        private void applyFlashInsightAt(GameParticipant actor, int r, int c) {
            if (revealed[r][c] || mines[r][c]) return;
            List<GameItemType> drops = new ArrayList<>();
            int opened = floodReveal(r, c, drops);
            for (GameItemType d : drops) {
                actor.inventory.put(d, actor.inventory.getOrDefault(d, 0) + 1);
            }
            boolean isFirstReveal = !firstRevealCompleted;
            if (isFirstReveal) firstRevealCompleted = true;
            int pts = isFirstReveal ? 0 : (opened * 15 + 30);
            actor.score += pts;
            onGameUpdated("【靈光一現】閃耀！" + actor.name + " 自動揭開了 " + opened + " 格安全區域 (+" + pts + " 分)！");
            checkVictoryCondition();
        }

        void executeRadarScanAt(int centerR, int centerC) {
            int count = localPlayer.inventory.getOrDefault(GameItemType.RADAR_SCAN, 0);
            if (count > 0) {
                localPlayer.inventory.put(GameItemType.RADAR_SCAN, count - 1);
                currentState = new NormalPlayState();
                PixelSoundEngine.playItemSfx();
                mainMenu.sendNetworkMessage("ACT_ITEM|" + localPlayer.id + "|RADAR_SCAN|" + localPlayer.id + "|" + centerR + "|" + centerC);
                applyRadarScanAt(localPlayer, centerR, centerC);
            }
        }

        private void applyRadarScanAt(GameParticipant actor, int centerR, int centerC) {
            int foundMines = 0;
            int openedSafe = 0;
            List<GameItemType> drops = new ArrayList<>();
            for (int dr = -1; dr <= 1; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    int nr = centerR + dr, nc = centerC + dc;
                    if (nr >= 0 && nr < rows && nc >= 0 && nc < cols) {
                        if (mines[nr][nc]) {
                            flagged[nr][nc] = true;
                            radarMarked[nr][nc] = true;
                            foundMines++;
                        } else if (!revealed[nr][nc]) {
                            openedSafe += floodReveal(nr, nc, drops);
                        }
                    }
                }
            }
            for (GameItemType d : drops) {
                actor.inventory.put(d, actor.inventory.getOrDefault(d, 0) + 1);
            }
            boolean isFirstReveal = (!firstRevealCompleted && openedSafe > 0);
            if (isFirstReveal) firstRevealCompleted = true;
            int bonus = foundMines * 25 + (isFirstReveal ? 0 : openedSafe * 15);
            actor.score += bonus;
            onGameUpdated("【雷達掃描完成】" + actor.name + " 偵測到 " + foundMines + " 顆地雷並揭開 " + openedSafe + " 格 (+" + bonus + " 分)！");
            checkVictoryCondition();
        }

        private void flagOneUnflaggedMine() {
            if (!minesInitialized) initializeMinesWithSeed(rows / 2, cols / 2);
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (mines[r][c] && !flagged[r][c] && !revealed[r][c]) {
                        flagged[r][c] = true;
                        radarMarked[r][c] = true;
                        checkVictoryCondition();
                        return;
                    }
                }
            }
        }

        void onRemoteChatMessage(String formattedLine) {
            if (inGameChatPanel != null) {
                inGameChatPanel.appendMessage(formattedLine);
            }
        }

        void onRemoteInitBoard(int safeR, int safeC) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (safeR < 0 || safeR >= rows || safeC < 0 || safeC >= cols) return;
            initializeMinesWithSeed(safeR, safeC);
        }

        void onRemoteReveal(String actorId, int r, int c) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (localPlayer == null || actorId == null || actorId.equals(localPlayer.id)) return;
            if (r < 0 || r >= rows || c < 0 || c >= cols) return;
            GameParticipant actor = findParticipantById(actorId);
            if (actor == null) return;
            if (!minesInitialized) initializeMinesWithSeed(r, c);
            revealCellForPlayer(r, c, actor);
        }

        void onRemoteFlag(String actorId, int r, int c, boolean state) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (localPlayer == null || actorId == null || actorId.equals(localPlayer.id)) return;
            if (r < 0 || r >= rows || c < 0 || c >= cols) return;
            GameParticipant actor = findParticipantById(actorId);
            if (actor == null) return;
            if (!revealed[r][c]) {
                flagged[r][c] = state;
                onGameUpdated(actor.name + (state ? " 標記了一面紅旗" : " 取消了旗幟"));
            }
        }

        void onRemoteChord(String actorId, int r, int c) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (localPlayer == null || actorId == null || actorId.equals(localPlayer.id)) return;
            if (r < 0 || r >= rows || c < 0 || c >= cols) return;
            if (!minesInitialized || !revealed[r][c]) return;
            GameParticipant actor = findParticipantById(actorId);
            if (actor == null) return;
            chordRevealAround(r, c, actor, false);
        }

        void onRemoteItemDrop(String actorId, GameItemType item) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (localPlayer == null || actorId == null || actorId.equals(localPlayer.id)) return;
            GameParticipant actor = findParticipantById(actorId);
            if (actor == null) return;
            actor.inventory.put(item, actor.inventory.getOrDefault(item, 0) + 1);
            onGameUpdated("★ " + actor.name + " 隨機掉落獲得了道具：【" + item.zhName + "】！");
        }

        void onRemoteItem(String actorId, GameItemType item, String targetId, int p1, int p2) {
            if (mode == GameModeType.SINGLE_1P || currentState instanceof MatchEndedState) return;
            if (localPlayer == null || actorId == null || actorId.equals(localPlayer.id)) return;
            GameParticipant actor = findParticipantById(actorId);
            if (actor == null) return;
            int curQty = actor.inventory.getOrDefault(item, 0);
            if (curQty > 0) actor.inventory.put(item, curQty - 1);

            switch (item) {
                case SHIELD:
                    actor.shieldActive = true;
                    onGameUpdated(actor.name + " 開啟了【防護罩】！");
                    break;
                case SMOKE_BOMB:
                    GameParticipant target = findParticipantById(targetId);
                    if (target == null) break;
                    actor.score += 50;
                    target.smokeTurnsRemaining = 2;
                    if (target.isLocalMe) {
                        smokeCenterR = p1;
                        smokeCenterC = p2;
                        PixelSoundEngine.playBoomSfx();
                        onGameUpdated("警告！好友 " + actor.name + " 對你的棋盤投擲了【煙霧彈】！");
                    } else {
                        onGameUpdated(actor.name + " 對 " + target.name + " 投擲了【煙霧彈】！");
                    }
                    break;
                case FLASH_INSIGHT:
                    if (p1 < 0 || p1 >= rows || p2 < 0 || p2 >= cols) break;
                    if (!minesInitialized) initializeMinesWithSeed(p1, p2);
                    applyFlashInsightAt(actor, p1, p2);
                    break;
                case RADAR_SCAN:
                    if (p1 < 0 || p1 >= rows || p2 < 0 || p2 >= cols) break;
                    if (!minesInitialized) initializeMinesWithSeed(p1, p2);
                    applyRadarScanAt(actor, p1, p2);
                    break;
                default:
                    break;
            }
        }

        void onRemoteTurnNext(int nextIdx) {
            if (mode != GameModeType.BATTLE_2P || currentState instanceof MatchEndedState) return;
            if (nextIdx >= 0 && nextIdx < players.size()) {
                activeTurnIndex = nextIdx;
                remainingSeconds = 30;
                topTimerLabel.setText("TIME: 00:30");
                topTimerLabel.setForeground(COL_ACCENT_GOLD);
                onGameUpdated("輪到 " + players.get(activeTurnIndex).name + " 行動！");
            }
        }

        private void advanceTurnIn2PAndBroadcast() {
            if (currentState instanceof MatchEndedState) return;
            activeTurnIndex = (activeTurnIndex + 1) % players.size();
            remainingSeconds = 30;
            topTimerLabel.setText("TIME: 00:30");
            topTimerLabel.setForeground(COL_ACCENT_GOLD);
            mainMenu.sendNetworkMessage("TURN_NEXT|" + activeTurnIndex);
            onGameUpdated("輪到 " + players.get(activeTurnIndex).name + " 行動！");

            if (!players.get(activeTurnIndex).isHuman && mainMenu.isRoomHost) {
                javax.swing.Timer aiDelay = new javax.swing.Timer(2000, e -> {
                    ((javax.swing.Timer) e.getSource()).stop();
                    performAiMoveIn2P();
                });
                aiDelay.setRepeats(false);
                aiDelay.start();
            }
        }

        private void performAiMoveIn2P() {
            if (currentState instanceof MatchEndedState || players.get(activeTurnIndex).isHuman) return;
            GameParticipant bot = players.get(activeTurnIndex);
            Random rand = new Random();
            List<int[]> safeCandidates = new ArrayList<>();
            List<int[]> allCandidates = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (!revealed[r][c] && !flagged[r][c]) {
                        allCandidates.add(new int[]{r, c});
                        if (!mines[r][c]) safeCandidates.add(new int[]{r, c});
                    }
                }
            }
            if (!allCandidates.isEmpty()) {
                int[] choice = (!safeCandidates.isEmpty() && rand.nextDouble() < 0.85)
                    ? safeCandidates.get(rand.nextInt(safeCandidates.size()))
                    : allCandidates.get(rand.nextInt(allCandidates.size()));
                if (!minesInitialized) {
                    initializeMinesWithSeed(choice[0], choice[1]);
                    mainMenu.sendNetworkMessage("INIT_BOARD|" + choice[0] + "|" + choice[1]);
                }
                mainMenu.sendNetworkMessage("ACT_REVEAL|" + bot.id + "|" + choice[0] + "|" + choice[1]);
                revealCellForPlayer(choice[0], choice[1], bot);
            }
            if (!(currentState instanceof MatchEndedState)) {
                advanceTurnIn2PAndBroadcast();
            }
        }

        private void simulateOneBotStepIn6P() {
            List<GameParticipant> bots = new ArrayList<>();
            for (GameParticipant p : players) {
                if (!p.isHuman) bots.add(p);
            }
            if (bots.isEmpty()) return;
            Random rand = new Random();
            GameParticipant bot = bots.get(rand.nextInt(bots.size()));

            List<int[]> safeCells = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (!revealed[r][c] && !flagged[r][c] && !mines[r][c]) {
                        safeCells.add(new int[]{r, c});
                    }
                }
            }
            if (!safeCells.isEmpty()) {
                int[] pick = safeCells.get(rand.nextInt(safeCells.size()));
                mainMenu.sendNetworkMessage("ACT_REVEAL|" + bot.id + "|" + pick[0] + "|" + pick[1]);
                revealCellForPlayer(pick[0], pick[1], bot);
            }
        }

        private void checkVictoryCondition() {
            if (!minesInitialized) return;
            int unrevealedSafe = 0;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (!mines[r][c] && !revealed[r][c]) {
                        unrevealedSafe++;
                    }
                }
            }
            if (unrevealedSafe == 0) {
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) {
                        if (mines[r][c] && !revealed[r][c]) flagged[r][c] = true;
                    }
                }
                currentState = new MatchEndedState();
                PixelSoundEngine.playSuccessSfx();

                if (mode == GameModeType.SINGLE_1P) {
                    onMatchEnded(true, "VICTORY! 成功排除所有地雷！",
                        "恭喜完成單人挑戰！\n本局得分：" + localPlayer.score + " 分  |  通關時間：" + formatSeconds(remainingSeconds));
                } else if (mode == GameModeType.COOP_6P) {
                    int teamTotal = 0;
                    for (GameParticipant p : players) teamTotal += p.score;
                    onMatchEnded(true, "CO-OP VICTORY! 團隊全數排雷成功！",
                        "多人合作任務圓滿達成！團隊總積分：" + teamTotal + " 分");
                } else {
                    evaluateTimedMultiplayerEnd();
                }
            }
        }

        private void evaluateTimedMultiplayerEnd() {
            currentState = new MatchEndedState();
            GameParticipant winner = players.get(0);
            for (GameParticipant p : players) {
                if (p.score > winner.score) winner = p;
            }
            boolean iWon = (winner == localPlayer);
            if (iWon) PixelSoundEngine.playSuccessSfx();
            String headline = "★ 最終冠軍：" + winner.name + " (" + winner.score + " 分) ★";
            onMatchEnded(iWon, iWon ? "CHAMPION! 榮登本場最高分！" : "MATCH FINISHED! 對局結算", headline);
        }

        private void revealAllMines() {
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (mines[r][c]) revealed[r][c] = true;
                }
            }
        }

        private int getRemainingMinesCount() {
            int found = 0;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (flagged[r][c] || (revealed[r][c] && mines[r][c])) found++;
                }
            }
            return Math.max(0, totalMines - found);
        }

        private void stopAllTimers() {
            if (gameClockTimer != null) gameClockTimer.stop();
            if (botActivityTimer != null) botActivityTimer.stop();
            PixelSoundEngine.switchBgmTrack(PixelSoundEngine.BgmTrack.LOBBY);
        }

        private void returnToMainMenu() {
            stopAllTimers();
            mainMenu.activeGameFrame = null;
            mainMenu.currentOpenRoom = null;
            mainMenu.isRoomHost = false;
            dispose();
            mainMenu.setVisible(true);
            mainMenu.setExtendedState(JFrame.MAXIMIZED_BOTH);
        }

        @Override
        public void onGameUpdated(String statusBanner) {
            stateHintLabel.setText(statusBanner);
            topTurnOrGoalLabel.setText(getTopRightStatusText());
            if (liveLeaderboardPanel != null) {
                liveLeaderboardPanel.refreshRankings();
            }
            for (PlayerCardPanel card : playerCardPanels) {
                card.refreshCard();
            }
            if (bottomItemDock != null) bottomItemDock.repaint();
            if (boardCanvas != null) boardCanvas.repaint();
        }

        @Override
        public void onLogEvent(String message) {
            stateHintLabel.setText(message);
        }

        @Override
        public void onMatchEnded(boolean victory, String title, String summary) {
            stopAllTimers();
            int earnedExp = mainMenu.calculateEarnedExp(localPlayer.score, victory, mode);
            boolean leveledUp = false;
            if (!statsRecordedForMatch) {
                statsRecordedForMatch = true;
                leveledUp = mainMenu.recordMatchResultAndSync(localPlayer.score, victory, earnedExp);
            }
            onGameUpdated(title);
            mainMenu.sendNetworkMessage("CHAT|" + mainMenu.nickname + mainMenu.playerId + "|完成了 [" + mode.zhName + "] 得分 " + localPlayer.score + " (LV." + mainMenu.playerLevel + ")");

            final boolean didLevelUp = leveledUp;
            SwingUtilities.invokeLater(() -> {
                JDialog dialog = new JDialog(this, title, true);
                dialog.setSize(700, 590);
                dialog.setLocationRelativeTo(this);
                JPanel content = new JPanel(new BorderLayout(12, 12));
                content.setBackground(COL_BG_DARK);
                content.setBorder(createPixelBorder(victory ? COL_ACCENT_GOLD : new Color(0xFF595E), 16));

                PixelTextLabel header = new PixelTextLabel(victory ? "VICTORY!" : "GAME OVER",
                    victory ? COL_ACCENT_GOLD : new Color(0xFF595E), null, 5);
                header.setPreferredSize(new Dimension(640, 46));
                content.add(header, BorderLayout.NORTH);

                JPanel centerWrapper = new JPanel(new BorderLayout(0, 12));
                centerWrapper.setOpaque(false);

                int nextReq = getExpRequiredForLevel(mainMenu.playerLevel);
                String lvUpBanner = didLevelUp ? "  ★ LEVEL UP! 升至 LV." + mainMenu.playerLevel + "！★" : "";
                String cumulativeNote = "\n【獲得經驗值：+" + earnedExp + " EXP" + lvUpBanner + "】" +
                    "\n【目前等級：LV." + mainMenu.playerLevel + " (" + mainMenu.currentExp + "/" + nextReq + " EXP)  |  總積分：" + mainMenu.totalScore + " 分】";

                JLabel summaryLbl = new JLabel("<html><center>" + (summary + cumulativeNote).replace("\n", "<br>") + "</center></html>", SwingConstants.CENTER);
                summaryLbl.setFont(getCuteCjkFont(16));
                summaryLbl.setForeground(COL_ACCENT_CYAN);
                centerWrapper.add(summaryLbl, BorderLayout.NORTH);

                if (players.size() > 1) {
                    List<GameParticipant> sorted = new ArrayList<>(players);
                    sorted.sort((a, b) -> Integer.compare(b.score, a.score));
                    JPanel boardList = new JPanel(new GridLayout(sorted.size(), 1, 0, 8));
                    boardList.setBackground(COL_PANEL_BG);
                    boardList.setBorder(createPixelBorder(COL_BORDER_LIGHT, 10));

                    for (int i = 0; i < sorted.size(); i++) {
                        GameParticipant p = sorted.get(i);
                        JPanel rowPanel = new JPanel(new BorderLayout(10, 0));
                        rowPanel.setBackground(i == 0 ? new Color(0x322D4D) : COL_BG_DARK);
                        rowPanel.setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(i == 0 ? COL_ACCENT_GOLD : new Color(0x4A4E69), 2),
                            BorderFactory.createEmptyBorder(4, 14, 4, 14)
                        ));

                        String meMark = p.isLocalMe ? " (你)" : "";
                        JLabel leftName = new JLabel("#" + (i + 1) + "  [" + p.seatTag + "] " + p.name + meMark);
                        leftName.setFont(getCuteCjkFont(17));
                        leftName.setForeground(i == 0 ? COL_ACCENT_GOLD : (p.isLocalMe ? COL_ACCENT_CYAN : Color.WHITE));

                        JLabel rightScore = new JLabel(p.score + " 分", SwingConstants.RIGHT);
                        rightScore.setFont(getCuteCjkFont(18));
                        rightScore.setForeground(i == 0 ? COL_ACCENT_GOLD : Color.WHITE);

                        rowPanel.add(leftName, BorderLayout.WEST);
                        rowPanel.add(rightScore, BorderLayout.EAST);
                        boardList.add(rowPanel);
                    }
                    centerWrapper.add(boardList, BorderLayout.CENTER);
                }

                content.add(centerWrapper, BorderLayout.CENTER);

                JPanel btns = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 4));
                btns.setOpaque(false);
                JButton menuBtn = createCutePixelButton("返回主選單", COL_ACCENT_GOLD, Color.BLACK);
                menuBtn.setPreferredSize(new Dimension(200, 44));
                menuBtn.addActionListener(e -> {
                    dialog.dispose();
                    returnToMainMenu();
                });
                btns.add(menuBtn);
                content.add(btns, BorderLayout.SOUTH);

                dialog.setContentPane(content);
                dialog.setVisible(true);
            });
        }

        class InGameChatPanel extends JPanel {
            private final JTextArea chatHistoryArea;
            private final JTextField chatInput;

            InGameChatPanel() {
                setBackground(COL_PANEL_BG);
                setBorder(createPixelBorder(COL_ACCENT_CYAN, 6));
                setLayout(new BorderLayout(0, 5));

                PixelTextLabel title = new PixelTextLabel("IN-GAME CHAT", COL_ACCENT_CYAN, null, 2);
                title.setPreferredSize(new Dimension(240, 20));
                add(title, BorderLayout.NORTH);

                chatHistoryArea = new JTextArea();
                chatHistoryArea.setEditable(false);
                chatHistoryArea.setLineWrap(true);
                chatHistoryArea.setWrapStyleWord(true);
                chatHistoryArea.setBackground(COL_BG_DARK);
                chatHistoryArea.setForeground(Color.WHITE);
                chatHistoryArea.setFont(getCuteCjkFont(13));
                chatHistoryArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
                chatHistoryArea.append("[系統] 多人即時聊天已連線！\n");

                int startIdx = Math.max(0, mainMenu.realChatHistory.size() - 8);
                for (int i = startIdx; i < mainMenu.realChatHistory.size(); i++) {
                    chatHistoryArea.append(mainMenu.realChatHistory.get(i) + "\n");
                }

                JScrollPane scrollPane = new JScrollPane(chatHistoryArea);
                scrollPane.setBorder(BorderFactory.createLineBorder(COL_BORDER_LIGHT, 2));
                add(scrollPane, BorderLayout.CENTER);

                JPanel bottomControls = new JPanel(new BorderLayout(0, 4));
                bottomControls.setOpaque(false);

                JPanel quickRow = new JPanel(new GridLayout(1, 4, 4, 0));
                quickRow.setOpaque(false);
                String[] quickPhrases = {"GG!", "小心雷!", "哈哈!", "快一點!"};
                for (String phrase : quickPhrases) {
                    JButton qBtn = new JButton(phrase);
                    qBtn.setFont(getCuteCjkFont(11));
                    qBtn.setBackground(COL_BG_DARK);
                    qBtn.setForeground(COL_ACCENT_GOLD);
                    qBtn.setFocusPainted(false);
                    qBtn.setMargin(new Insets(2, 2, 2, 2));
                    qBtn.setBorder(BorderFactory.createLineBorder(new Color(0x6D6875), 1));
                    qBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
                    qBtn.addActionListener(e -> sendChatMessage(phrase));
                    quickRow.add(qBtn);
                }

                JPanel inputRow = new JPanel(new BorderLayout(4, 0));
                inputRow.setOpaque(false);
                chatInput = new JTextField();
                chatInput.setBackground(COL_BG_DARK);
                chatInput.setForeground(COL_ACCENT_CYAN);
                chatInput.setCaretColor(COL_ACCENT_GOLD);
                chatInput.setFont(getCuteCjkFont(13));
                chatInput.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(COL_BORDER_LIGHT, 2),
                    BorderFactory.createEmptyBorder(2, 5, 2, 5)
                ));

                JButton sendBtn = new JButton("送出");
                sendBtn.setFont(getCuteCjkFont(12));
                sendBtn.setBackground(COL_ACCENT_CYAN);
                sendBtn.setForeground(Color.BLACK);
                sendBtn.setFocusPainted(false);
                sendBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
                sendBtn.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(COL_BORDER_OUTER, 2),
                    BorderFactory.createEmptyBorder(2, 8, 2, 8)
                ));

                Runnable submitAction = () -> {
                    String msg = chatInput.getText().trim();
                    if (!msg.isEmpty()) {
                        sendChatMessage(msg);
                        chatInput.setText("");
                    }
                };
                sendBtn.addActionListener(e -> submitAction.run());
                chatInput.addActionListener(e -> submitAction.run());

                inputRow.add(chatInput, BorderLayout.CENTER);
                inputRow.add(sendBtn, BorderLayout.EAST);

                bottomControls.add(quickRow, BorderLayout.NORTH);
                bottomControls.add(inputRow, BorderLayout.SOUTH);
                add(bottomControls, BorderLayout.SOUTH);
            }

            private void sendChatMessage(String text) {
                PixelSoundEngine.playClickSfx();
                mainMenu.sendNetworkMessage("CHAT|" + mainMenu.nickname + mainMenu.playerId + "|" + text);
            }

            void appendMessage(String formattedLine) {
                chatHistoryArea.append(formattedLine + "\n");
                chatHistoryArea.setCaretPosition(chatHistoryArea.getDocument().getLength());
            }
        }

        class LiveLeaderboardPanel extends JPanel {
            private final JPanel listContainer;

            LiveLeaderboardPanel() {
                setBackground(COL_PANEL_BG);
                setBorder(createPixelBorder(COL_ACCENT_GOLD, 6));
                setLayout(new BorderLayout(0, 6));

                PixelTextLabel title = new PixelTextLabel("LIVE RANKINGS (積分)", COL_ACCENT_GOLD, null, 2);
                title.setPreferredSize(new Dimension(240, 22));
                add(title, BorderLayout.NORTH);

                listContainer = new JPanel(new GridLayout(Math.max(1, players.size()), 1, 0, 4));
                listContainer.setOpaque(false);
                add(listContainer, BorderLayout.CENTER);
                refreshRankings();
            }

            void refreshRankings() {
                listContainer.removeAll();
                List<GameParticipant> sorted = new ArrayList<>(players);
                sorted.sort((a, b) -> Integer.compare(b.score, a.score));
                for (int i = 0; i < sorted.size(); i++) {
                    GameParticipant p = sorted.get(i);
                    JPanel row = new JPanel(new BorderLayout(6, 0));
                    row.setBackground(i == 0 ? new Color(0x322D4D) : COL_BG_DARK);
                    row.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(i == 0 ? COL_ACCENT_GOLD : new Color(0x4A4E69), 1),
                        BorderFactory.createEmptyBorder(2, 8, 2, 8)
                    ));

                    String crown = (i == 0) ? "★ " : "";
                    String meTag = p.isLocalMe ? " (你)" : "";
                    JLabel rankName = new JLabel(crown + "#" + (i + 1) + " " + p.name + meTag);
                    rankName.setFont(getCuteCjkFont(players.size() > 2 ? 12 : 14));
                    rankName.setForeground(i == 0 ? COL_ACCENT_GOLD : (p.isLocalMe ? COL_ACCENT_CYAN : Color.WHITE));

                    JLabel scoreLbl = new JLabel(p.score + " 分", SwingConstants.RIGHT);
                    scoreLbl.setFont(getCuteCjkFont(players.size() > 2 ? 13 : 15));
                    scoreLbl.setForeground(i == 0 ? COL_ACCENT_GOLD : Color.WHITE);

                    row.add(rankName, BorderLayout.WEST);
                    row.add(scoreLbl, BorderLayout.EAST);
                    listContainer.add(row);
                }
                listContainer.revalidate();
                listContainer.repaint();
            }
        }

        class BoardCanvasPanel extends JPanel {
            BoardCanvasPanel() {
                setBackground(new Color(0x141726));
                addMouseMotionListener(new MouseMotionAdapter() {
                    @Override
                    public void mouseMoved(MouseEvent e) {
                        hoverCell = pixelToCell(e.getX(), e.getY());
                        repaint();
                    }
                });
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseExited(MouseEvent e) {
                        hoverCell = null;
                        repaint();
                    }

                    @Override
                    public void mousePressed(MouseEvent e) {
                        Point cell = pixelToCell(e.getX(), e.getY());
                        if (cell == null) return;
                        if (SwingUtilities.isRightMouseButton(e)) {
                            if (currentState instanceof RadarTargetingState) {
                                currentState = new NormalPlayState();
                                onGameUpdated("已取消雷達瞄準。");
                            } else {
                                toggleFlagAt(cell.x, cell.y);
                            }
                        } else if (SwingUtilities.isLeftMouseButton(e)) {
                            currentState.onCellLeftClick(MinesweepingGameFrame.this, cell.x, cell.y);
                        }
                    }
                });
            }

            private int getCellSize() {
                int availW = Math.max(200, getWidth() - 20);
                int availH = Math.max(200, getHeight() - 20);
                return Math.max(20, Math.min(availW / cols, availH / rows));
            }

            private Point pixelToCell(int mx, int my) {
                int cellSize = getCellSize();
                int boardW = cols * cellSize;
                int boardH = rows * cellSize;
                int ox = (getWidth() - boardW) / 2;
                int oy = (getHeight() - boardH) / 2;
                int c = (mx - ox) / cellSize;
                int r = (my - oy) / cellSize;
                if (r >= 0 && r < rows && c >= 0 && c < cols) {
                    return new Point(r, c);
                }
                return null;
            }

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g;
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);

                int cellSize = getCellSize();
                int boardW = cols * cellSize;
                int boardH = rows * cellSize;
                int ox = (getWidth() - boardW) / 2;
                int oy = (getHeight() - boardH) / 2;

                g2.setColor(COL_BORDER_OUTER);
                g2.fillRect(ox - 4, oy - 4, boardW + 8, boardH + 8);

                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) {
                        int x = ox + c * cellSize;
                        int y = oy + r * cellSize;
                        boolean isHovered = (hoverCell != null && hoverCell.x == r && hoverCell.y == c);

                        if (!revealed[r][c]) {
                            g2.setColor(isHovered ? new Color(0x6D7899) : new Color(0x4E5875));
                            g2.fillRect(x, y, cellSize, cellSize);
                            g2.setColor(new Color(0x8D99AE));
                            g2.fillRect(x, y, cellSize - 2, 2);
                            g2.fillRect(x, y, 2, cellSize - 2);
                            g2.setColor(new Color(0x2B2D42));
                            g2.fillRect(x, y + cellSize - 2, cellSize, 2);
                            g2.fillRect(x + cellSize - 2, y, 2, cellSize);
                            g2.setColor(COL_BORDER_OUTER);
                            g2.drawRect(x, y, cellSize - 1, cellSize - 1);

                            if (flagged[r][c]) {
                                drawPixelFlag(g2, x, y, cellSize, radarMarked[r][c]);
                            }
                        } else {
                            if (r == explodedR && c == explodedC) {
                                g2.setColor(new Color(0xD90429));
                            } else {
                                g2.setColor(new Color(0x23263A));
                            }
                            g2.fillRect(x, y, cellSize, cellSize);
                            g2.setColor(new Color(0x343954));
                            g2.drawRect(x, y, cellSize - 1, cellSize - 1);

                            if (mines[r][c]) {
                                drawPixelMine(g2, x, y, cellSize);
                            } else if (adjacent[r][c] > 0) {
                                drawMineNumber(g2, x, y, cellSize, adjacent[r][c]);
                            }

                            if (revealedDropMarks[r][c] != null) {
                                g2.setColor(COL_ACCENT_GOLD);
                                g2.fillRect(x + cellSize - 8, y + 3, 5, 5);
                                g2.setColor(COL_ACCENT_CYAN);
                                g2.fillRect(x + cellSize - 7, y + 4, 3, 3);
                            }
                        }

                        if (localPlayer.smokeTurnsRemaining > 0 && smokeCenterR >= 0) {
                            if (Math.abs(r - smokeCenterR) <= 2 && Math.abs(c - smokeCenterC) <= 2) {
                                g2.setColor(new Color(0x3B3E52));
                                g2.fillRect(x, y, cellSize, cellSize);
                                g2.setColor(new Color(0x6C757D));
                                g2.fillRect(x + 3, y + 3, cellSize - 6, cellSize - 6);
                                if (r == smokeCenterR && c == smokeCenterC) {
                                    PixelBitmapFont.drawPixelText(g2, "FOG", x + 2, y + cellSize / 2 - 4, 1, Color.WHITE, COL_BORDER_OUTER);
                                }
                            }
                        }
                    }
                }

                if (currentState instanceof RadarTargetingState && hoverCell != null) {
                    int r0 = Math.max(0, hoverCell.x - 1);
                    int c0 = Math.max(0, hoverCell.y - 1);
                    int r1 = Math.min(rows - 1, hoverCell.x + 1);
                    int c1 = Math.min(cols - 1, hoverCell.y + 1);
                    int rx = ox + c0 * cellSize;
                    int ry = oy + r0 * cellSize;
                    int rw = (c1 - c0 + 1) * cellSize;
                    int rh = (r1 - r0 + 1) * cellSize;
                    g2.setColor(COL_ACCENT_CYAN);
                    g2.drawRect(rx, ry, rw - 1, rh - 1);
                    g2.drawRect(rx + 1, ry + 1, rw - 3, rh - 3);
                }
            }

            // 手動標記使用紅色旗子圖案（雷達自動標記則顯示金黃色旗幟）
            private void drawPixelFlag(Graphics2D g2, int x, int y, int size, boolean fromRadar) {
                int cx = x + size / 2;
                int cy = y + size / 2;
                int p = Math.max(2, size / 11);
                g2.setColor(Color.WHITE);
                g2.fillRect(cx - p, cy - 3 * p, p, 6 * p);
                g2.setColor(COL_BORDER_OUTER);
                g2.fillRect(cx - 3 * p, cy + 3 * p, 6 * p, p);
                g2.setColor(fromRadar ? COL_ACCENT_GOLD : new Color(0xFF3355));
                g2.fillRect(cx, cy - 3 * p, 3 * p, 3 * p);
            }

            private void drawPixelMine(Graphics2D g2, int x, int y, int size) {
                int cx = x + size / 2;
                int cy = y + size / 2;
                int r = Math.max(5, size / 3);
                g2.setColor(COL_BORDER_OUTER);
                g2.fillRect(cx - r, cy - r, r * 2, r * 2);
                g2.fillRect(cx - r - 2, cy - 2, r * 2 + 4, 4);
                g2.fillRect(cx - 2, cy - r - 2, 4, r * 2 + 4);
                g2.setColor(new Color(0xFF595E));
                g2.fillRect(cx - 2, cy - 2, 4, 4);
            }

            private void drawMineNumber(Graphics2D g2, int x, int y, int size, int num) {
                Color[] numColors = {
                    Color.WHITE,
                    new Color(0x4CC9F0),
                    new Color(0x80ED99),
                    new Color(0xFF595E),
                    new Color(0xB5179E),
                    new Color(0xFFD166),
                    new Color(0x72EFDD),
                    new Color(0xFF85A1),
                    Color.WHITE
                };
                int scale = Math.max(2, size / 9);
                String s = String.valueOf(num);
                int tw = PixelBitmapFont.getTextWidth(s, scale);
                int th = 5 * scale;
                PixelBitmapFont.drawPixelText(g2, s, x + (size - tw) / 2, y + (size - th) / 2,
                    scale, numColors[Math.min(8, num)], COL_BORDER_OUTER);
            }
        }

        class PlayerCardPanel extends JPanel {
            private final GameParticipant player;
            private final boolean showInteractiveItems;
            private JLabel nameScoreLabel;
            private JLabel statusBadgeLabel;
            private JPanel itemsRowPanel;

            PlayerCardPanel(GameParticipant player, boolean showInteractiveItems) {
                this.player = player;
                this.showInteractiveItems = showInteractiveItems;
                boolean compact = (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P);
                setBackground(COL_PANEL_BG);
                setBorder(createPixelBorder(player.isLocalMe ? COL_ACCENT_GOLD : new Color(0x6D6875), compact ? 4 : 5));
                setLayout(new BorderLayout(4, 4));
                if (compact) {
                    buildCompact6PCard();
                } else {
                    buildFull2PCard();
                }
            }

            private void buildFull2PCard() {
                JPanel header = new JPanel(new GridLayout(3, 1, 0, 1));
                header.setOpaque(false);
                String meTag = player.isLocalMe ? " (你)" : "";
                nameScoreLabel = new JLabel(player.seatTag + " " + player.name + meTag + " | SCORE: 0", SwingConstants.CENTER);
                nameScoreLabel.setFont(getCuteCjkFont(14));
                nameScoreLabel.setForeground(COL_ACCENT_GOLD);

                JLabel lvLabel = new JLabel("LV. " + player.level + " [" + player.title + "]", SwingConstants.CENTER);
                lvLabel.setFont(getCuteCjkFont(12));
                lvLabel.setForeground(COL_ACCENT_CYAN);

                statusBadgeLabel = new JLabel("狀態：正常作戰中", SwingConstants.CENTER);
                statusBadgeLabel.setFont(getCuteCjkFont(12));
                statusBadgeLabel.setForeground(Color.WHITE);

                header.add(nameScoreLabel);
                header.add(lvLabel);
                header.add(statusBadgeLabel);
                add(header, BorderLayout.NORTH);

                JPanel itemsSection = new JPanel(new BorderLayout(0, 3));
                itemsSection.setOpaque(false);
                PixelTextLabel myItemsTitle = new PixelTextLabel(player.isLocalMe ? "MY ITEMS" : "ITEMS", Color.WHITE, null, 2);
                myItemsTitle.setPreferredSize(new Dimension(200, 16));
                itemsSection.add(myItemsTitle, BorderLayout.NORTH);

                itemsRowPanel = new JPanel(new GridLayout(1, 5, 4, 0));
                itemsRowPanel.setOpaque(false);
                itemsRowPanel.setPreferredSize(new Dimension(220, 52));
                rebuildItemSlots();
                itemsSection.add(itemsRowPanel, BorderLayout.CENTER);
                add(itemsSection, BorderLayout.CENTER);

                JPanel portraitFrame = new JPanel() {
                    @Override
                    protected void paintComponent(Graphics g) {
                        super.paintComponent(g);
                        Graphics2D g2 = (Graphics2D) g;
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                        int w = getWidth(), h = getHeight();
                        g2.setColor(COL_BG_DARK);
                        g2.fillRect(4, 4, w - 8, h - 8);
                        g2.setColor(COL_ACCENT_CYAN);
                        g2.drawRect(4, 4, w - 9, h - 9);
                        g2.setColor(COL_ACCENT_GOLD);
                        g2.fillRect(2, 2, 10, 4); g2.fillRect(2, 2, 4, 10);
                        g2.fillRect(w - 12, 2, 10, 4); g2.fillRect(w - 6, 2, 4, 10);
                        g2.fillRect(2, h - 6, 10, 4); g2.fillRect(2, h - 12, 4, 10);
                        g2.fillRect(w - 12, h - 6, 10, 4); g2.fillRect(w - 6, h - 12, 4, 10);
                        drawTallHalloweenPet(g2, w / 2, h / 2 + 4, player.petType, 3);
                    }
                };
                portraitFrame.setOpaque(false);
                portraitFrame.setPreferredSize(new Dimension(220, 130));
                add(portraitFrame, BorderLayout.SOUTH);
            }

            private void buildCompact6PCard() {
                JPanel avatarMini = new JPanel() {
                    @Override
                    protected void paintComponent(Graphics g) {
                        super.paintComponent(g);
                        Graphics2D g2 = (Graphics2D) g;
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                        g2.setColor(COL_BG_DARK);
                        g2.fillRect(2, 2, getWidth() - 4, getHeight() - 4);
                        g2.setColor(COL_BORDER_LIGHT);
                        g2.drawRect(2, 2, getWidth() - 5, getHeight() - 5);
                        drawTallHalloweenPet(g2, getWidth() / 2, getHeight() / 2 + 2, player.petType, 2);
                    }
                };
                avatarMini.setOpaque(false);
                avatarMini.setPreferredSize(new Dimension(60, 66));

                JPanel infoCol = new JPanel(new GridLayout(3, 1));
                infoCol.setOpaque(false);
                String meTag = player.isLocalMe ? " (你)" : "";
                nameScoreLabel = new JLabel(player.seatTag + " " + player.name + meTag);
                nameScoreLabel.setFont(getCuteCjkFont(13));
                nameScoreLabel.setForeground(player.isLocalMe ? COL_ACCENT_GOLD : Color.WHITE);

                JLabel lvLbl = new JLabel("LV. " + player.level + " (" + player.title + ")");
                lvLbl.setFont(getCuteCjkFont(11));
                lvLbl.setForeground(COL_ACCENT_CYAN);

                statusBadgeLabel = new JLabel("SCORE: 0");
                statusBadgeLabel.setFont(getCuteCjkFont(13));
                statusBadgeLabel.setForeground(COL_ACCENT_GOLD);

                infoCol.add(nameScoreLabel);
                infoCol.add(lvLbl);
                infoCol.add(statusBadgeLabel);

                add(avatarMini, BorderLayout.WEST);
                add(infoCol, BorderLayout.CENTER);
            }

            private void rebuildItemSlots() {
                if (itemsRowPanel == null) return;
                itemsRowPanel.removeAll();
                for (GameItemType item : GameItemType.values()) {
                    itemsRowPanel.add(createSingleItemSlotButton(player, item, showInteractiveItems));
                }
                itemsRowPanel.revalidate();
                itemsRowPanel.repaint();
            }

            void refreshCard() {
                boolean isCurrentTurn = (mode == GameModeType.BATTLE_2P && players.indexOf(player) == activeTurnIndex);
                int pad = (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P) ? 4 : 5;

                if (isCurrentTurn) {
                    setBorder(createTurnHighlightBorder(COL_ACCENT_GOLD, pad));
                } else {
                    setBorder(createPixelBorder(player.isLocalMe ? COL_ACCENT_CYAN : new Color(0x6D6875), pad));
                }

                String meTag = player.isLocalMe ? " (你)" : "";
                if (mode == GameModeType.COOP_6P || mode == GameModeType.FFA_6P) {
                    String tag = player.shieldActive ? " [護盾]" : (player.smokeTurnsRemaining > 0 ? " [煙霧]" : "");
                    statusBadgeLabel.setText("SCORE: " + player.score + tag);
                } else {
                    nameScoreLabel.setText(player.seatTag + " " + player.name + meTag + " | " + player.score + "分");
                    if (player.shieldActive) {
                        statusBadgeLabel.setText("★ 防護罩啟動中！");
                        statusBadgeLabel.setForeground(new Color(0x80ED99));
                    } else if (player.smokeTurnsRemaining > 0) {
                        statusBadgeLabel.setText("煙霧干擾剩餘 " + player.smokeTurnsRemaining + " 回合");
                        statusBadgeLabel.setForeground(new Color(0xFF85A1));
                    } else if (isCurrentTurn) {
                        statusBadgeLabel.setText("▶ 當前行動回合！");
                        statusBadgeLabel.setForeground(COL_ACCENT_GOLD);
                    } else {
                        statusBadgeLabel.setText("待命中");
                        statusBadgeLabel.setForeground(Color.WHITE);
                    }
                    if (itemsRowPanel != null) itemsRowPanel.repaint();
                }
            }
        }

        private JPanel buildCompactItemBar(GameParticipant me) {
            JPanel bar = new JPanel(new BorderLayout(8, 0));
            bar.setBackground(COL_PANEL_BG);
            bar.setBorder(createPixelBorder(COL_ACCENT_GOLD, 3));
            bar.setPreferredSize(new Dimension(540, 62));

            PixelTextLabel tag = new PixelTextLabel("MY ITEMS", COL_ACCENT_GOLD, null, 2);
            tag.setPreferredSize(new Dimension(115, 50));
            bar.add(tag, BorderLayout.WEST);

            JPanel slots = new JPanel(new GridLayout(1, 5, 6, 0));
            slots.setOpaque(false);
            for (GameItemType item : GameItemType.values()) {
                slots.add(createSingleItemSlotButton(me, item, true));
            }
            bar.add(slots, BorderLayout.CENTER);
            return bar;
        }

        private JButton createSingleItemSlotButton(GameParticipant owner, GameItemType item, boolean clickable) {
            JButton slotBtn = new JButton() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g;
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                    int w = getWidth(), h = getHeight();
                    int qty = owner.inventory.getOrDefault(item, 0);
                    g2.setColor(COL_BG_DARK);
                    g2.fillRect(0, 0, w, h);
                    g2.setColor(qty > 0 ? COL_ACCENT_CYAN : new Color(0x4A4E69));
                    g2.drawRect(0, 0, w - 1, h - 1);
                    drawItemPixelIcon(g2, w / 2, h / 2 - 4, 2, item);
                    String badge = "x" + qty;
                    PixelBitmapFont.drawPixelText(g2, badge, w - 20, h - 12, 2,
                        qty > 0 ? COL_ACCENT_GOLD : Color.GRAY, COL_BORDER_OUTER);
                }
            };
            slotBtn.setToolTipText("【" + item.zhName + "】" + item.desc);
            slotBtn.setContentAreaFilled(false);
            slotBtn.setFocusPainted(false);
            slotBtn.setBorderPainted(false);
            if (clickable) {
                slotBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
                slotBtn.addActionListener(e -> usePlayerItem(item));
            }
            return slotBtn;
        }
    }

    public static void main(String[] args) {
        enableGlobalPixelTextRendering();
        SwingUtilities.invokeLater(() -> new MinesweepingMainMenu().setVisible(true));
    }
}