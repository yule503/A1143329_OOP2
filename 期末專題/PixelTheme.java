import java.awt.*;
import java.util.*;
import javax.swing.*;
import javax.swing.border.Border;

// ==================== 像素配色表、字體引擎、元件工廠與角色/道具繪圖工具 ====================
public class PixelTheme {
    // 像素配色表
    public static final Color COL_BG_DARK = new Color(0x181B2C);
    public static final Color COL_PANEL_BG = new Color(0x232036);
    public static final Color COL_BORDER_OUTER = new Color(0x0D0D14);
    public static final Color COL_BORDER_LIGHT = new Color(0x9A8C98);
    public static final Color COL_ACCENT_GOLD = new Color(0xFFD166);
    public static final Color COL_ACCENT_ORANGE = new Color(0xFF9F1C);
    public static final Color COL_ACCENT_CYAN = new Color(0x72EFDD);

    // 全遊戲微軟正黑體字體引擎（已放大字號）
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

    // 高精細像素矩陣繪製（自動生成純黑外框）
    public static void drawOutlinedSprite(Graphics2D g2, int centerX, int centerY, int pixelSize,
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

    // 通用雙層直角像素邊框、加粗回合邊框與微軟正黑體按鈕工廠
    public static Border createPixelBorder(Color highlightColor, int padding) {
        Border outer = BorderFactory.createLineBorder(COL_BORDER_OUTER, 3);
        Border inner = BorderFactory.createLineBorder(highlightColor, 3);
        Border space = BorderFactory.createEmptyBorder(padding, padding + 4, padding, padding + 4);
        return BorderFactory.createCompoundBorder(outer, BorderFactory.createCompoundBorder(inner, space));
    }

    public static Border createTurnHighlightBorder(Color highlightColor, int padding) {
        Border outer = BorderFactory.createLineBorder(COL_BORDER_OUTER, 4);
        Border inner = BorderFactory.createLineBorder(highlightColor, 6);
        int innerPad = Math.max(1, padding - 3);
        Border space = BorderFactory.createEmptyBorder(innerPad, innerPad + 2, innerPad, innerPad + 2);
        return BorderFactory.createCompoundBorder(outer, BorderFactory.createCompoundBorder(inner, space));
    }

    public static JButton createCutePixelButton(String text, Color bgColor, Color fgColor) {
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

    // 修長高挑萬聖節五萌寵繪製
    public static void drawTallHalloweenPet(Graphics2D g2, int cx, int cy, int type, int pixelSize) {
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

    // 道具像素圖示繪製
    public static void drawItemPixelIcon(Graphics2D g2, int cx, int cy, int pixelSize, GameItemType item) {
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
}