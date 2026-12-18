// Exercise5, 骰子遊戲伺服器（延伸功能：下注籌碼 + 豹子規則）
import java.io.*;
import java.net.*;
import java.util.Random;

public class Exercise5 {
    public static void main(String[] args) throws IOException {
        ServerSocket svs = new ServerSocket(2525);
        System.out.println("骰子伺服器啟動（含下注籌碼與豹子規則），等候玩家連線...");
        while (true) {
            Socket s = svs.accept();                  // 等候玩家連線
            System.out.println("玩家加入: " + s.getInetAddress());
            new Thread(() -> serve(s)).start();       // 一位玩家一條執行緒
        }
    }

    static void serve(Socket s) {
        Random rnd = new Random();
        int chips = 100;                              // 每位玩家起始 100 枚籌碼

        try (BufferedReader in = new BufferedReader(
                 new InputStreamReader(s.getInputStream(), "UTF-8"));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(
                 s.getOutputStream(), "UTF-8"), true)) {

            String cmd;
            while ((cmd = in.readLine()) != null) {   // 讀取玩家指令
                if (cmd.startsWith("ROLL")) {
                    if (chips <= 0) {
                        break;                        // 籌碼已輸光則不再接受擲骰
                    }

                    // 解析下注金額（格式: ROLL 20）
                    int bet = 10;
                    String[] parts = cmd.trim().split("\\s+");
                    if (parts.length >= 2) {
                        try {
                            bet = Integer.parseInt(parts[1]);
                        } catch (NumberFormatException ignored) {
                            bet = 10;
                        }
                    }
                    // 伺服器端防作弊限制：下注金額必須介於 1 ~ 目前籌碼之間
                    if (bet < 1) bet = 1;
                    if (bet > chips) bet = chips;

                    // 擲骰子
                    int p1 = roll(rnd), p2 = roll(rnd);   // 玩家兩顆
                    int d1 = roll(rnd), d2 = roll(rnd);   // 莊家兩顆
                    int p = p1 + p2, d = d1 + d2;

                    // 豹子規則判定（兩顆點數相同為豹子）
                    boolean pBaozi = (p1 == p2);
                    boolean dBaozi = (d1 == d2);
                    String r;
                    if (pBaozi && !dBaozi) {
                        r = "WIN";                        // 玩家豹子勝非豹子
                    } else if (!pBaozi && dBaozi) {
                        r = "LOSE";                       // 莊家豹子勝非豹子
                    } else {
                        // 兩邊都是豹子，或兩邊都不是豹子 -> 比較點數總和
                        r = (p > d) ? "WIN" : (p < d) ? "LOSE" : "TIE";
                    }

                    // 結算籌碼
                    if (r.equals("WIN")) {
                        chips += bet;
                    } else if (r.equals("LOSE")) {
                        chips -= bet;
                    }

                    // 回傳格式: p1,p2,d1,d2,結果,剩餘籌碼,玩家是否豹子,莊家是否豹子
                    out.println(p1 + "," + p2 + "," + d1 + "," + d2
                                + "," + r + "," + chips + "," + pBaozi + "," + dBaozi);

                } else if (cmd.equals("BYE")) {
                    break;
                }
            }
        } catch (IOException e) {
            System.out.println("連線中斷: " + e.getMessage());
        }
        System.out.println("玩家離開");
    }

    static int roll(Random rnd) { return rnd.nextInt(6) + 1; }   // 1~6 點
}