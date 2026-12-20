import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

// ==================== 完整全螢幕遊戲對戰主視窗 ====================
public class MinesweepingGameFrame extends JFrame implements GameObserver {
    private final MinesweepingMainMenu mainMenu;
    final GameModeType mode;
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
                topTimerLabel.setForeground(remainingSeconds <= 10 ? new Color(0xFF595E) : PixelTheme.COL_ACCENT_GOLD);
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
                topTimerLabel.setForeground(remainingSeconds <= 10 ? new Color(0xFF595E) : PixelTheme.COL_ACCENT_GOLD);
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

        JButton backBtn = PixelTheme.createCutePixelButton("← 返回主選單", PixelTheme.COL_PANEL_BG, PixelTheme.COL_ACCENT_ORANGE);
        backBtn.setPreferredSize(new Dimension(150, 50));
        backBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            returnToMainMenu();
        });

        topCenterTitle = new PixelMarqueeLabel("MINESWEEPING FRIENDS - " + mode.shortEn, PixelTheme.COL_ACCENT_ORANGE, PixelTheme.COL_PANEL_BG, 3);
        topCenterTitle.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 4));

        leftGroup.add(backBtn, BorderLayout.WEST);
        leftGroup.add(topCenterTitle, BorderLayout.CENTER);

        JPanel rightGroup = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightGroup.setOpaque(false);

        String initTime = (mode == GameModeType.SINGLE_1P) ? "TIME: 00:00" : "TIME: " + formatSeconds(remainingSeconds);
        topTimerLabel = new PixelTextLabel(initTime, PixelTheme.COL_ACCENT_GOLD, PixelTheme.COL_BG_DARK, 3);
        topTimerLabel.setPreferredSize(new Dimension(185, 50));
        topTimerLabel.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 4));

        topTurnOrGoalLabel = new PixelTextLabel(getTopRightStatusText(), PixelTheme.COL_ACCENT_GOLD, PixelTheme.COL_PANEL_BG, 2);
        topTurnOrGoalLabel.setPreferredSize(new Dimension(245, 50));
        topTurnOrGoalLabel.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_ACCENT_GOLD, 4));

        JButton restartBtn = PixelTheme.createCutePixelButton("重新開局", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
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
        boardWrapper.setBackground(PixelTheme.COL_BG_DARK);
        boardWrapper.setBorder(PixelTheme.createPixelBorder(new Color(0xB5838D), 6));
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
        panel.setBackground(PixelTheme.COL_PANEL_BG);
        panel.setBorder(PixelTheme.createPixelBorder(new Color(0x6D6875), 8));

        PixelTextLabel title = new PixelTextLabel("ITEM & RULE GUIDE", PixelTheme.COL_ACCENT_GOLD, null, 2);
        title.setPreferredSize(new Dimension(220, 26));
        panel.add(title, BorderLayout.NORTH);

        JTextArea guideText = new JTextArea();
        guideText.setEditable(false);
        guideText.setLineWrap(true);
        guideText.setWrapStyleWord(true);
        guideText.setBackground(PixelTheme.COL_BG_DARK);
        guideText.setForeground(Color.WHITE);
        guideText.setFont(PixelTheme.getCuteCjkFont(13));
        guideText.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 6));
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
        bannerBox.setBackground(PixelTheme.COL_PANEL_BG);
        bannerBox.setBorder(PixelTheme.createPixelBorder(new Color(0xB5838D), 3));

        String bannerText = (mode == GameModeType.FFA_6P)
            ? "ALL PLAYERS - FREE-FOR-ALL! | RANDOM ITEM DROPS & LIVE CHAT!"
            : (mode == GameModeType.COOP_6P)
            ? "ALL PLAYERS - CO-OP MISSION! | RANDOM ITEM DROPS & LIVE CHAT!"
            : (mode == GameModeType.BATTLE_2P)
            ? "2P TURN BATTLE! | RANDOM ITEM DROPS & LIVE CHAT!"
            : "CLASSIC MINESWEEPER | RANDOM ITEM DROPS ACTIVE!";

        bottomRuleBanner = new PixelTextLabel(bannerText, PixelTheme.COL_ACCENT_GOLD, null, 2);
        stateHintLabel = new JLabel(currentState.getStateHint(), SwingConstants.CENTER);
        stateHintLabel.setFont(PixelTheme.getCuteCjkFont(14));
        stateHintLabel.setForeground(Color.WHITE);

        bannerBox.add(bottomRuleBanner);
        bannerBox.add(stateHintLabel);

        flagToggleBtn = PixelTheme.createCutePixelButton("插旗模式：關閉 (左鍵揭開)", PixelTheme.COL_PANEL_BG, PixelTheme.COL_ACCENT_CYAN);
        flagToggleBtn.setPreferredSize(new Dimension(255, 52));
        flagToggleBtn.addActionListener(e -> {
            PixelSoundEngine.playClickSfx();
            flagToolMode = !flagToolMode;
            if (flagToolMode) {
                flagToggleBtn.setText("插旗模式：開啟 (左鍵插旗)");
                flagToggleBtn.setBackground(PixelTheme.COL_ACCENT_ORANGE);
                flagToggleBtn.setForeground(Color.BLACK);
            } else {
                flagToggleBtn.setText("插旗模式：關閉 (左鍵揭開)");
                flagToggleBtn.setBackground(PixelTheme.COL_PANEL_BG);
                flagToggleBtn.setForeground(PixelTheme.COL_ACCENT_CYAN);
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
            topTimerLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
            onGameUpdated("輪到 " + players.get(activeTurnIndex).name + " 行動！");
        }
    }

    private void advanceTurnIn2PAndBroadcast() {
        if (currentState instanceof MatchEndedState) return;
        activeTurnIndex = (activeTurnIndex + 1) % players.size();
        remainingSeconds = 30;
        topTimerLabel.setText("TIME: 00:30");
        topTimerLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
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
            content.setBackground(PixelTheme.COL_BG_DARK);
            content.setBorder(PixelTheme.createPixelBorder(victory ? PixelTheme.COL_ACCENT_GOLD : new Color(0xFF595E), 16));

            PixelTextLabel header = new PixelTextLabel(victory ? "VICTORY!" : "GAME OVER",
                victory ? PixelTheme.COL_ACCENT_GOLD : new Color(0xFF595E), null, 5);
            header.setPreferredSize(new Dimension(640, 46));
            content.add(header, BorderLayout.NORTH);

            JPanel centerWrapper = new JPanel(new BorderLayout(0, 12));
            centerWrapper.setOpaque(false);

            int nextReq = MinesweepingMainMenu.getExpRequiredForLevel(mainMenu.playerLevel);
            String lvUpBanner = didLevelUp ? "  ★ LEVEL UP! 升至 LV." + mainMenu.playerLevel + "！★" : "";
            String cumulativeNote = "\n【獲得經驗值：+" + earnedExp + " EXP" + lvUpBanner + "】" +
                "\n【目前等級：LV." + mainMenu.playerLevel + " (" + mainMenu.currentExp + "/" + nextReq + " EXP)  |  總積分：" + mainMenu.totalScore + " 分】";

            JLabel summaryLbl = new JLabel("<html><center>" + (summary + cumulativeNote).replace("\n", "<br>") + "</center></html>", SwingConstants.CENTER);
            summaryLbl.setFont(PixelTheme.getCuteCjkFont(16));
            summaryLbl.setForeground(PixelTheme.COL_ACCENT_CYAN);
            centerWrapper.add(summaryLbl, BorderLayout.NORTH);

            if (players.size() > 1) {
                List<GameParticipant> sorted = new ArrayList<>(players);
                sorted.sort((a, b) -> Integer.compare(b.score, a.score));
                JPanel boardList = new JPanel(new GridLayout(sorted.size(), 1, 0, 8));
                boardList.setBackground(PixelTheme.COL_PANEL_BG);
                boardList.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_BORDER_LIGHT, 10));

                for (int i = 0; i < sorted.size(); i++) {
                    GameParticipant p = sorted.get(i);
                    JPanel rowPanel = new JPanel(new BorderLayout(10, 0));
                    rowPanel.setBackground(i == 0 ? new Color(0x322D4D) : PixelTheme.COL_BG_DARK);
                    rowPanel.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(i == 0 ? PixelTheme.COL_ACCENT_GOLD : new Color(0x4A4E69), 2),
                        BorderFactory.createEmptyBorder(4, 14, 4, 14)
                    ));

                    String meMark = p.isLocalMe ? " (你)" : "";
                    JLabel leftName = new JLabel("#" + (i + 1) + "  [" + p.seatTag + "] " + p.name + meMark);
                    leftName.setFont(PixelTheme.getCuteCjkFont(17));
                    leftName.setForeground(i == 0 ? PixelTheme.COL_ACCENT_GOLD : (p.isLocalMe ? PixelTheme.COL_ACCENT_CYAN : Color.WHITE));

                    JLabel rightScore = new JLabel(p.score + " 分", SwingConstants.RIGHT);
                    rightScore.setFont(PixelTheme.getCuteCjkFont(18));
                    rightScore.setForeground(i == 0 ? PixelTheme.COL_ACCENT_GOLD : Color.WHITE);

                    rowPanel.add(leftName, BorderLayout.WEST);
                    rowPanel.add(rightScore, BorderLayout.EAST);
                    boardList.add(rowPanel);
                }
                centerWrapper.add(boardList, BorderLayout.CENTER);
            }

            content.add(centerWrapper, BorderLayout.CENTER);

            JPanel btns = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 4));
            btns.setOpaque(false);
            JButton menuBtn = PixelTheme.createCutePixelButton("返回主選單", PixelTheme.COL_ACCENT_GOLD, Color.BLACK);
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
            setBackground(PixelTheme.COL_PANEL_BG);
            setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_ACCENT_CYAN, 6));
            setLayout(new BorderLayout(0, 5));

            PixelTextLabel title = new PixelTextLabel("IN-GAME CHAT", PixelTheme.COL_ACCENT_CYAN, null, 2);
            title.setPreferredSize(new Dimension(240, 20));
            add(title, BorderLayout.NORTH);

            chatHistoryArea = new JTextArea();
            chatHistoryArea.setEditable(false);
            chatHistoryArea.setLineWrap(true);
            chatHistoryArea.setWrapStyleWord(true);
            chatHistoryArea.setBackground(PixelTheme.COL_BG_DARK);
            chatHistoryArea.setForeground(Color.WHITE);
            chatHistoryArea.setFont(PixelTheme.getCuteCjkFont(13));
            chatHistoryArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
            chatHistoryArea.append("[系統] 多人即時聊天已連線！\n");

            int startIdx = Math.max(0, mainMenu.realChatHistory.size() - 8);
            for (int i = startIdx; i < mainMenu.realChatHistory.size(); i++) {
                chatHistoryArea.append(mainMenu.realChatHistory.get(i) + "\n");
            }

            JScrollPane scrollPane = new JScrollPane(chatHistoryArea);
            scrollPane.setBorder(BorderFactory.createLineBorder(PixelTheme.COL_BORDER_LIGHT, 2));
            add(scrollPane, BorderLayout.CENTER);

            JPanel bottomControls = new JPanel(new BorderLayout(0, 4));
            bottomControls.setOpaque(false);

            JPanel quickRow = new JPanel(new GridLayout(1, 4, 4, 0));
            quickRow.setOpaque(false);
            String[] quickPhrases = {"GG!", "小心雷!", "哈哈!", "快一點!"};
            for (String phrase : quickPhrases) {
                JButton qBtn = new JButton(phrase);
                qBtn.setFont(PixelTheme.getCuteCjkFont(11));
                qBtn.setBackground(PixelTheme.COL_BG_DARK);
                qBtn.setForeground(PixelTheme.COL_ACCENT_GOLD);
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
            chatInput.setBackground(PixelTheme.COL_BG_DARK);
            chatInput.setForeground(PixelTheme.COL_ACCENT_CYAN);
            chatInput.setCaretColor(PixelTheme.COL_ACCENT_GOLD);
            chatInput.setFont(PixelTheme.getCuteCjkFont(13));
            chatInput.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PixelTheme.COL_BORDER_LIGHT, 2),
                BorderFactory.createEmptyBorder(2, 5, 2, 5)
            ));

            JButton sendBtn = new JButton("送出");
            sendBtn.setFont(PixelTheme.getCuteCjkFont(12));
            sendBtn.setBackground(PixelTheme.COL_ACCENT_CYAN);
            sendBtn.setForeground(Color.BLACK);
            sendBtn.setFocusPainted(false);
            sendBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
            sendBtn.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PixelTheme.COL_BORDER_OUTER, 2),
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
            setBackground(PixelTheme.COL_PANEL_BG);
            setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_ACCENT_GOLD, 6));
            setLayout(new BorderLayout(0, 6));

            PixelTextLabel title = new PixelTextLabel("LIVE RANKINGS (積分)", PixelTheme.COL_ACCENT_GOLD, null, 2);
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
                row.setBackground(i == 0 ? new Color(0x322D4D) : PixelTheme.COL_BG_DARK);
                row.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(i == 0 ? PixelTheme.COL_ACCENT_GOLD : new Color(0x4A4E69), 1),
                    BorderFactory.createEmptyBorder(2, 8, 2, 8)
                ));

                String crown = (i == 0) ? "★ " : "";
                String meTag = p.isLocalMe ? " (你)" : "";
                JLabel rankName = new JLabel(crown + "#" + (i + 1) + " " + p.name + meTag);
                rankName.setFont(PixelTheme.getCuteCjkFont(players.size() > 2 ? 12 : 14));
                rankName.setForeground(i == 0 ? PixelTheme.COL_ACCENT_GOLD : (p.isLocalMe ? PixelTheme.COL_ACCENT_CYAN : Color.WHITE));

                JLabel scoreLbl = new JLabel(p.score + " 分", SwingConstants.RIGHT);
                scoreLbl.setFont(PixelTheme.getCuteCjkFont(players.size() > 2 ? 13 : 15));
                scoreLbl.setForeground(i == 0 ? PixelTheme.COL_ACCENT_GOLD : Color.WHITE);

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

            g2.setColor(PixelTheme.COL_BORDER_OUTER);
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
                        g2.setColor(PixelTheme.COL_BORDER_OUTER);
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
                            g2.setColor(PixelTheme.COL_ACCENT_GOLD);
                            g2.fillRect(x + cellSize - 8, y + 3, 5, 5);
                            g2.setColor(PixelTheme.COL_ACCENT_CYAN);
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
                                PixelBitmapFont.drawPixelText(g2, "FOG", x + 2, y + cellSize / 2 - 4, 1, Color.WHITE, PixelTheme.COL_BORDER_OUTER);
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
                g2.setColor(PixelTheme.COL_ACCENT_CYAN);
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
            g2.setColor(PixelTheme.COL_BORDER_OUTER);
            g2.fillRect(cx - 3 * p, cy + 3 * p, 6 * p, p);
            g2.setColor(fromRadar ? PixelTheme.COL_ACCENT_GOLD : new Color(0xFF3355));
            g2.fillRect(cx, cy - 3 * p, 3 * p, 3 * p);
        }

        private void drawPixelMine(Graphics2D g2, int x, int y, int size) {
            int cx = x + size / 2;
            int cy = y + size / 2;
            int r = Math.max(5, size / 3);
            g2.setColor(PixelTheme.COL_BORDER_OUTER);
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
                scale, numColors[Math.min(8, num)], PixelTheme.COL_BORDER_OUTER);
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
            setBackground(PixelTheme.COL_PANEL_BG);
            setBorder(PixelTheme.createPixelBorder(player.isLocalMe ? PixelTheme.COL_ACCENT_GOLD : new Color(0x6D6875), compact ? 4 : 5));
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
            nameScoreLabel.setFont(PixelTheme.getCuteCjkFont(14));
            nameScoreLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);

            JLabel lvLabel = new JLabel("LV. " + player.level + " [" + player.title + "]", SwingConstants.CENTER);
            lvLabel.setFont(PixelTheme.getCuteCjkFont(12));
            lvLabel.setForeground(PixelTheme.COL_ACCENT_CYAN);

            statusBadgeLabel = new JLabel("狀態：正常作戰中", SwingConstants.CENTER);
            statusBadgeLabel.setFont(PixelTheme.getCuteCjkFont(12));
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
                    g2.setColor(PixelTheme.COL_BG_DARK);
                    g2.fillRect(4, 4, w - 8, h - 8);
                    g2.setColor(PixelTheme.COL_ACCENT_CYAN);
                    g2.drawRect(4, 4, w - 9, h - 9);
                    g2.setColor(PixelTheme.COL_ACCENT_GOLD);
                    g2.fillRect(2, 2, 10, 4); g2.fillRect(2, 2, 4, 10);
                    g2.fillRect(w - 12, 2, 10, 4); g2.fillRect(w - 6, 2, 4, 10);
                    g2.fillRect(2, h - 6, 10, 4); g2.fillRect(2, h - 12, 4, 10);
                    g2.fillRect(w - 12, h - 6, 10, 4); g2.fillRect(w - 6, h - 12, 4, 10);
                    PixelTheme.drawTallHalloweenPet(g2, w / 2, h / 2 + 4, player.petType, 3);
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
                    g2.setColor(PixelTheme.COL_BG_DARK);
                    g2.fillRect(2, 2, getWidth() - 4, getHeight() - 4);
                    g2.setColor(PixelTheme.COL_BORDER_LIGHT);
                    g2.drawRect(2, 2, getWidth() - 5, getHeight() - 5);
                    PixelTheme.drawTallHalloweenPet(g2, getWidth() / 2, getHeight() / 2 + 2, player.petType, 2);
                }
            };
            avatarMini.setOpaque(false);
            avatarMini.setPreferredSize(new Dimension(60, 66));

            JPanel infoCol = new JPanel(new GridLayout(3, 1));
            infoCol.setOpaque(false);
            String meTag = player.isLocalMe ? " (你)" : "";
            nameScoreLabel = new JLabel(player.seatTag + " " + player.name + meTag);
            nameScoreLabel.setFont(PixelTheme.getCuteCjkFont(13));
            nameScoreLabel.setForeground(player.isLocalMe ? PixelTheme.COL_ACCENT_GOLD : Color.WHITE);

            JLabel lvLbl = new JLabel("LV. " + player.level + " (" + player.title + ")");
            lvLbl.setFont(PixelTheme.getCuteCjkFont(11));
            lvLbl.setForeground(PixelTheme.COL_ACCENT_CYAN);

            statusBadgeLabel = new JLabel("SCORE: 0");
            statusBadgeLabel.setFont(PixelTheme.getCuteCjkFont(13));
            statusBadgeLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);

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
                setBorder(PixelTheme.createTurnHighlightBorder(PixelTheme.COL_ACCENT_GOLD, pad));
            } else {
                setBorder(PixelTheme.createPixelBorder(player.isLocalMe ? PixelTheme.COL_ACCENT_CYAN : new Color(0x6D6875), pad));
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
                    statusBadgeLabel.setForeground(PixelTheme.COL_ACCENT_GOLD);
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
        bar.setBackground(PixelTheme.COL_PANEL_BG);
        bar.setBorder(PixelTheme.createPixelBorder(PixelTheme.COL_ACCENT_GOLD, 3));
        bar.setPreferredSize(new Dimension(540, 62));

        PixelTextLabel tag = new PixelTextLabel("MY ITEMS", PixelTheme.COL_ACCENT_GOLD, null, 2);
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
                g2.setColor(PixelTheme.COL_BG_DARK);
                g2.fillRect(0, 0, w, h);
                g2.setColor(qty > 0 ? PixelTheme.COL_ACCENT_CYAN : new Color(0x4A4E69));
                g2.drawRect(0, 0, w - 1, h - 1);
                PixelTheme.drawItemPixelIcon(g2, w / 2, h / 2 - 4, 2, item);
                String badge = "x" + qty;
                PixelBitmapFont.drawPixelText(g2, badge, w - 20, h - 12, 2,
                    qty > 0 ? PixelTheme.COL_ACCENT_GOLD : Color.GRAY, PixelTheme.COL_BORDER_OUTER);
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