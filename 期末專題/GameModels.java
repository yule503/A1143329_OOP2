import java.util.*;

// 歷史累積排行榜資料結構
class PlayerRecord {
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

// 多人房間成員資訊
class RoomMember {
    final String id;
    final String name;
    final int petType;

    RoomMember(String id, String name, int petType) {
        this.id = id;
        this.name = name;
        this.petType = petType;
    }
}

// 開啟中的房間資訊
class ActiveRoomInfo {
    String hostId;
    String hostName;
    GameModeType mode;
    int rows;
    int cols;
    int mines;
    final List<RoomMember> members = new ArrayList<>();
}

// 角色外觀與稱號資料
class PetInfo {
    String name, title;
    int type;

    PetInfo(String name, String title, int type) {
        this.name = name;
        this.title = title;
        this.type = type;
    }
}

// 遊戲模式列舉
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

// 遊戲道具列舉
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

// 單局參與玩家狀態
class GameParticipant {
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