// 觀察者模式介面
interface GameObserver {
    void onGameUpdated(String statusBanner);
    void onLogEvent(String message);
    void onMatchEnded(boolean victory, String title, String summary);
}

// 狀態模式介面
interface BoardInteractionState {
    String getStateHint();
    void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c);
}

class NormalPlayState implements BoardInteractionState {
    @Override
    public String getStateHint() {
        return "左鍵揭開格子（首開不計分，後續每格 +15 分，翻格機率掉落隨機道具） | 右鍵插旗標記";
    }

    @Override
    public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {
        ctx.performHumanReveal(r, c);
    }
}

class RadarTargetingState implements BoardInteractionState {
    @Override
    public String getStateHint() {
        return "[雷達掃描瞄準中] 請點擊棋盤任意格進行 3x3 掃描！（右鍵取消）";
    }

    @Override
    public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {
        ctx.executeRadarScanAt(r, c);
    }
}

class MatchEndedState implements BoardInteractionState {
    @Override
    public String getStateHint() {
        return "本局對戰已結束！可點擊上方「重新開局」或「返回主選單」";
    }

    @Override
    public void onCellLeftClick(MinesweepingGameFrame ctx, int r, int c) {}
}