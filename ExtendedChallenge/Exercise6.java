// Exercise6, 骰子遊戲客戶端（Swing 視窗 + Socket，含下注籌碼與豹子顯示）
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import javax.swing.*;

public class Exercise6 extends JFrame {
    private DicePanel[] dice = new DicePanel[4];  // 0,1 玩家; 2,3 莊家
    private JLabel lblMsg = new JLabel("選擇下注籌碼後按「擲骰子」", JLabel.CENTER);
    private JLabel lblScore = new JLabel("勝0 敗0 和0", JLabel.CENTER);
    private JLabel lblChips = new JLabel("目前籌碼：100");
    private SpinnerNumberModel betModel = new SpinnerNumberModel(10, 1, 100, 5);
    private JSpinner spnBet = new JSpinner(betModel);
    private JButton btnRoll = new JButton("擲骰子");

    private int win, lose, tie;
    private int chips = 100;
    private BufferedReader in;
    private PrintWriter out;

    public Exercise6(String host) throws IOException {
        super("網路骰子對戰（籌碼＋豹子版）");
        Socket s = new Socket(host, 2525);            // 連上伺服器埠號 2525
        in = new BufferedReader(
                 new InputStreamReader(s.getInputStream(), "UTF-8"));
        out = new PrintWriter(new OutputStreamWriter(
                 s.getOutputStream(), "UTF-8"), true);   // 自動 flush

        // 上方骰子盤面
        JPanel board = new JPanel(new GridLayout(2, 3, 12, 12));
        board.setBorder(BorderFactory.createEmptyBorder(15, 15, 15, 15));
        Color blue = new Color(30, 110, 200);
        Color red = new Color(210, 60, 50);
        board.add(new JLabel("玩家", JLabel.CENTER));
        board.add(dice[0] = new DicePanel(blue));
        board.add(dice[1] = new DicePanel(blue));
        board.add(new JLabel("莊家", JLabel.CENTER));
        board.add(dice[2] = new DicePanel(red));
        board.add(dice[3] = new DicePanel(red));

        // 籌碼與下注控制列
        JPanel betPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        lblChips.setFont(new Font(Font.DIALOG, Font.BOLD, 14));
        lblChips.setForeground(new Color(0, 120, 60));
        spnBet.setPreferredSize(new Dimension(70, 26));
        betPanel.add(lblChips);
        betPanel.add(new JLabel("｜ 下注金額："));
        betPanel.add(spnBet);

        // 下方資訊與按鈕區
        lblMsg.setFont(new Font(Font.DIALOG, Font.BOLD, 18));
        JPanel bottom = new JPanel(new GridLayout(4, 1, 5, 6));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 15, 15, 15));
        bottom.add(lblMsg);
        bottom.add(lblScore);
        bottom.add(betPanel);
        bottom.add(btnRoll);

        add(board, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        btnRoll.addActionListener(e -> roll());
        addWindowListener(new WindowAdapter() {   // 關窗時通知伺服器
            public void windowClosing(WindowEvent e) {
                out.println("BYE");
            }
        });
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        pack();
        setLocationRelativeTo(null);
    }

    private void roll() {
        int bet = (Integer) spnBet.getValue();
        if (bet <= 0 || bet > chips) {
            JOptionPane.showMessageDialog(this, "下注金額不可超過目前籌碼！");
            return;
        }

        btnRoll.setEnabled(false);
        spnBet.setEnabled(false);

        new SwingWorker<String, Void>() {
            protected String doInBackground() throws Exception {
                out.println("ROLL " + bet);           // 送出含下注金額的指令
                return in.readLine();                 // 等候伺服器回應
            }
            protected void done() {
                try {
                    String resp = get();
                    if (resp == null) {
                        lblMsg.setText("與伺服器的連線中斷");
                        return;
                    }
                    animate(resp.split(","));
                } catch (Exception ex) {
                    lblMsg.setText("與伺服器的連線中斷");
                }
            }
        }.execute();
    }

    private void animate(String[] r) {                // 骰子滾動動畫
        int[] tick = {0};
        Timer t = new Timer(60, e -> {
            for (DicePanel d : dice)
                d.setValue((int) (Math.random() * 6) + 1);
            if (++tick[0] == 12) {
                ((Timer) e.getSource()).stop();
                showResult(r);
            }
        });
        t.start();
    }

    private void showResult(String[] r) {
        for (int i = 0; i < 4; i++)
            dice[i].setValue(Integer.parseInt(r[i]));

        int p = dice[0].getValue() + dice[1].getValue();
        int d = dice[2].getValue() + dice[3].getValue();
        String result = r[4];
        chips = Integer.parseInt(r[5]);
        boolean pBaozi = Boolean.parseBoolean(r[6]);
        boolean dBaozi = Boolean.parseBoolean(r[7]);

        // 組合豹子提示文字
        String baoziTag = "";
        if (pBaozi && dBaozi) baoziTag = "（雙方皆豹子！）";
        else if (pBaozi)      baoziTag = "（玩家豹子！）";
        else if (dBaozi)      baoziTag = "（莊家豹子！）";

        String msg;
        if (result.equals("WIN"))       { win++;  msg = "你贏了！"; }
        else if (result.equals("LOSE")) { lose++; msg = "莊家贏！"; }
        else                            { tie++;  msg = "平手！"; }

        lblMsg.setText(msg + " " + p + " : " + d + baoziTag);
        lblScore.setText("勝" + win + " 敗" + lose + " 和" + tie);
        lblChips.setText("目前籌碼：" + chips);

        // 檢查是否輸光籌碼
        if (chips <= 0) {
            lblChips.setForeground(Color.RED);
            lblMsg.setText("籌碼輸光，遊戲結束！");
            btnRoll.setText("籌碼已用盡（遊戲結束）");
            btnRoll.setEnabled(false);
            spnBet.setEnabled(false);
            JOptionPane.showMessageDialog(this, "你的籌碼已全部輸光，遊戲結束！",
                    "遊戲結束", JOptionPane.INFORMATION_MESSAGE);
        } else {
            // 動態調整 JSpinner 上限，避免下一局下注超過現有籌碼
            betModel.setMaximum(chips);
            if ((Integer) spnBet.getValue() > chips) {
                spnBet.setValue(chips);
            }
            btnRoll.setEnabled(true);
            spnBet.setEnabled(true);
        }
    }

    public static void main(String[] args) {
        String host = (args.length > 0) ? args[0] : "127.0.0.1";
        SwingUtilities.invokeLater(() -> {
            try {
                new Exercise6(host).setVisible(true);
            } catch (IOException e) {
                JOptionPane.showMessageDialog(null,
                        "無法連線，請先執行 Exercise5 伺服器");
            }
        });
    }
}

// 骰子面板：用 Graphics 畫出 1~6 點
class DicePanel extends JPanel {
    private int value = 1;
    private Color color;

    DicePanel(Color color) {
        this.color = color;
        setPreferredSize(new Dimension(90, 90));
    }

    void setValue(int v) { value = v; repaint(); }   // 改點數後重畫
    int getValue() { return value; }

    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                            RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth() - 10, h = getHeight() - 10;
        g2.setColor(Color.WHITE);
        g2.fillRoundRect(5, 5, w, h, 20, 20);
        g2.setColor(color);
        g2.setStroke(new BasicStroke(3));
        g2.drawRoundRect(5, 5, w, h, 20, 20);

        int L = 5 + w / 4, M = 5 + w / 2, R = 5 + w * 3 / 4;   // 左中右
        int T = 5 + h / 4, C = 5 + h / 2, B = 5 + h * 3 / 4;   // 上中下
        int[][][] pips = {
            {},
            {{M, C}},
            {{L, T}, {R, B}},
            {{L, T}, {M, C}, {R, B}},
            {{L, T}, {R, T}, {L, B}, {R, B}},
            {{L, T}, {R, T}, {M, C}, {L, B}, {R, B}},
            {{L, T}, {R, T}, {L, C}, {R, C}, {L, B}, {R, B}}
        };
        int rad = w / 10;
        for (int[] p : pips[value])
            g2.fillOval(p[0] - rad, p[1] - rad, rad * 2, rad * 2);
    }
}