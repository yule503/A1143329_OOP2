import java.awt.*;
import java.awt.event.*;
import java.util.*;
import javax.swing.*;

// ==================== 內建硬派 5x5 方塊粗體像素英數字型渲染器 ====================
class PixelBitmapFont {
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
                g2.setFont(PixelTheme.getCuteCjkFont(scale * 5));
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
class PixelTextLabel extends JPanel {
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
        PixelBitmapFont.drawPixelText(g2, text, x, y, pixelScale, fgColor, PixelTheme.COL_BORDER_OUTER);
    }
}

// ==================== 頂部大型街機連續跑馬燈元件（支援動態更新文字） ====================
class PixelMarqueeLabel extends JPanel {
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
            PixelBitmapFont.drawPixelText(g2, marqueeText, drawX, y, pixelScale, fgColor, PixelTheme.COL_BORDER_OUTER);
            drawX += cycleWidth;
        }
        g2.setClip(oldClip);
    }
}

// ==================== 背景星空繪圖 ====================
class PixelBackgroundPanel extends JPanel {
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
            g2.setColor(i % 3 == 0 ? PixelTheme.COL_ACCENT_GOLD : PixelTheme.COL_ACCENT_CYAN);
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
        moonPal.put('Y', PixelTheme.COL_ACCENT_GOLD);
        moonPal.put('W', new Color(0xFFF3B0));
        moonPal.put('O', new Color(0xF4A261));
        PixelTheme.drawOutlinedSprite(g2, 145, 72, 5, moonGrid, moonPal);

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
        PixelTheme.drawOutlinedSprite(g2, w - 135, 175, 5, planetGrid, planetPal);
    }
}

// ==================== 中央主舞台（魔法飛毯 + 正臉等寬帽子萬聖萌寵） ====================
class MainStagePanel extends JPanel {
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
            g2.setColor(PixelTheme.COL_BORDER_OUTER);
            if (row == 0 || row == 10) {
                g2.fillRect(xStart - 8, y, width + 16, 4);
            } else {
                g2.fillRect(xStart - 8, y, 4, 4);
                g2.fillRect(xStart + width + 4, y, 4, 4);
            }
            g2.setColor(PixelTheme.COL_ACCENT_GOLD);
            g2.fillRect(xStart - 4, y, width + 8, 4);
            if (row > 1 && row < 9) {
                g2.setColor(new Color(0x4A2C6B));
                g2.fillRect(xStart, y, width, 4);
            }
        }
        g2.setColor(PixelTheme.COL_ACCENT_GOLD);
        g2.fillRect(cx - 76, cy + 42, 8, 8);
        g2.fillRect(cx + 84, cy + 38, 8, 8);

        PixelTheme.drawTallHalloweenPet(g2, cx + 8, cy - (petPixelSize * 11), petType, petPixelSize);
    }
}

// ==================== 右側 CHARACTER VIEW 預覽寵物 ====================
class PetMiniIcon extends JPanel {
    private final int type;

    PetMiniIcon(int type) { this.type = type; setOpaque(false); }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        PixelTheme.drawTallHalloweenPet(g2, getWidth() / 2, getHeight() / 2 + 2, type, 3);
    }
}

// ==================== 底部五大放大版黑框像素按鈕 ====================
class PixelMenuButton extends JButton {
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

        g2.setColor(PixelTheme.COL_BORDER_OUTER);
        g2.fillRect(0, 0, w, h);
        g2.setColor(hovered ? PixelTheme.COL_ACCENT_GOLD : PixelTheme.COL_BORDER_LIGHT);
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
            hovered ? PixelTheme.COL_ACCENT_GOLD : Color.WHITE, PixelTheme.COL_BORDER_OUTER);
    }

    private void drawLargeOutlinedMenuIcon(Graphics2D g2, int cx, int cy, int type) {
        Map<Character, Color> pal = new HashMap<>();
        pal.put('G', new Color(0xADB5BD));
        pal.put('W', Color.WHITE);
        pal.put('O', new Color(0xF77F00));
        pal.put('Y', PixelTheme.COL_ACCENT_GOLD);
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
                PixelTheme.drawOutlinedSprite(g2, cx, cy, p, friendsIcon, pal);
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
                PixelTheme.drawOutlinedSprite(g2, cx, cy, p, chatIcon, pal);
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
                PixelTheme.drawOutlinedSprite(g2, cx, cy, p, bombIcon, pal);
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
                PixelTheme.drawOutlinedSprite(g2, cx, cy, p, trophyIcon, pal);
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
                PixelTheme.drawOutlinedSprite(g2, cx, cy, p, singleSteelGear, pal);
                break;
        }
    }
}