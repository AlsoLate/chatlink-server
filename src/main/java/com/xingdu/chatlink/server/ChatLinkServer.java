package com.xingdu.chatlink.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * ChatLink 聊天服务器主程序
 * 监听 TCP 端口，接受客户端连接，管理会话和域
 *
 * @author 星渡
 */
public class ChatLinkServer {

    public static final String VERSION = "1.0.0";
    private static final Logger LOGGER = Logger.getLogger("ChatLinkServer");

    private final int port;
    private final DomainManager domainManager;
    private final List<ClientSession> sessions = new CopyOnWriteArrayList<>();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private Thread consoleThread;
    private Thread timeoutThread;
    private volatile boolean running = false;

    public ChatLinkServer(int port) {
        this.port = port;
        this.domainManager = new DomainManager();
    }

    public Logger getLogger() { return LOGGER; }
    public DomainManager getDomainManager() { return domainManager; }

    /**
     * 启动服务器
     */
    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        running = true;

        logInfo("========================================");
        logInfo("  ChatLink 聊天服务器 v%s", VERSION);
        logInfo("  监听端口: %d", port);
        logInfo("  输入 help 查看控制台指令");
        logInfo("========================================");

        acceptThread = new Thread(this::acceptLoop, "Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();

        timeoutThread = new Thread(this::timeoutCheckLoop, "TimeoutCheck");
        timeoutThread.setDaemon(true);
        timeoutThread.start();

        consoleThread = new Thread(this::consoleLoop, "Console");
        consoleThread.setDaemon(true);
        consoleThread.start();
    }

    /**
     * 停止服务器
     */
    public void stop() {
        running = false;
        logInfo("正在关闭服务器...");

        for (ClientSession session : new ArrayList<>(sessions)) {
            session.disconnect();
        }
        sessions.clear();

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}

        logInfo("服务器已关闭");
    }

    /**
     * 广播消息到域内所有玩家
     */
    public void broadcastToDomain(String domainId, String json, String excludeUuid) {
        for (ClientSession session : sessions) {
            if (session.isAuthenticated()) {
                String playerDomain = domainManager.getPlayerDomainId(session.getPlayerUuid());
                if (domainId.equals(playerDomain)
                        && (excludeUuid == null || !excludeUuid.equals(session.getPlayerUuid()))) {
                    session.send(json);
                }
            }
        }
    }

    /**
     * 移除会话
     */
    public void removeSession(ClientSession session) {
        sessions.remove(session);
        if (session.isAuthenticated()) {
            domainManager.removePlayerFromAll(session.getPlayerUuid(), session.getPlayerName());
        }
    }

    // ========== 日志辅助 ==========

    static void logInfo(String format, Object... args) {
        if (args.length == 0) {
            LOGGER.info(format);
        } else {
            LOGGER.info(String.format(format, args));
        }
    }

    static void logFine(String format, Object... args) {
        if (args.length == 0) {
            LOGGER.fine(format);
        } else {
            LOGGER.fine(String.format(format, args));
        }
    }

    // ========== 内部循环 ==========

    private void acceptLoop() {
        logInfo("开始接受连接...");
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                ClientSession session = new ClientSession(this, socket);
                sessions.add(session);
                session.start();
            } catch (IOException e) {
                if (running) {
                    LOGGER.log(Level.WARNING, "接受连接失败: " + e.getMessage());
                }
            }
        }
    }

    private void timeoutCheckLoop() {
        while (running) {
            try {
                Thread.sleep(30_000);
                for (ClientSession session : new ArrayList<>(sessions)) {
                    if (session.isTimedOut()) {
                        logInfo("客户端心跳超时: %s", session.getLogName());
                        session.disconnect();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void consoleLoop() {
        try (Scanner scanner = new Scanner(System.in, "UTF-8")) {
            while (running) {
                if (!scanner.hasNextLine()) break;
                String input = scanner.nextLine().trim();
                if (input.isEmpty()) continue;
                handleConsoleCommand(input);
            }
        }
    }

    private void handleConsoleCommand(String input) {
        String[] parts = input.split("\\s+");
        String cmd = parts[0].toLowerCase();

        switch (cmd) {
            case "help":
                logInfo("可用指令:");
                logInfo("  help    - 显示此帮助");
                logInfo("  list    - 列出在线玩家");
                logInfo("  domains - 列出所有域");
                logInfo("  kick <玩家名> - 踢出玩家");
                logInfo("  stop    - 停止服务器");
                logInfo("  status  - 查看服务器状态");
                break;

            case "list":
                if (sessions.isEmpty()) {
                    logInfo("当前无在线玩家");
                } else {
                    logInfo("在线玩家 (%d 人):", sessions.size());
                    for (ClientSession s : sessions) {
                        String domain = s.isAuthenticated()
                                ? domainManager.getPlayerDomainId(s.getPlayerUuid()) : null;
                        String domainStr = domain != null ? " [域: " + domain + "]" : "";
                        logInfo("  %s - %s%s", s.getSessionId(), s.getLogName(), domainStr);
                    }
                }
                break;

            case "domains":
                List<DomainManager.DomainInfo> domainList = domainManager.getDomainInfoList();
                if (domainList.isEmpty()) {
                    logInfo("当前无公开域");
                } else {
                    logInfo("公开域 (%d 个):", domainList.size());
                    for (DomainManager.DomainInfo d : domainList) {
                        logInfo("  [%s] %s - %s 人",
                                d.id, d.name, d.showPlayerCount ? String.valueOf(d.playerCount) : "?");
                    }
                }
                logInfo("总域数: %d", domainManager.getDomainCount());
                break;

            case "kick":
                if (parts.length < 2) {
                    logInfo("用法: kick <玩家名>");
                    break;
                }
                String targetName = parts[1];
                boolean found = false;
                for (ClientSession s : sessions) {
                    if (targetName.equals(s.getPlayerName())) {
                        logInfo("踢出玩家: %s", s.getPlayerName());
                        s.disconnect();
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    logInfo("未找到玩家: %s", targetName);
                }
                break;

            case "status":
                logInfo("服务器状态:");
                logInfo("  在线玩家: %d", sessions.size());
                logInfo("  域数量: %d", domainManager.getDomainCount());
                logInfo("  域中玩家: %d", domainManager.getTotalPlayerCount());
                logInfo("  端口: %d", port);
                break;

            case "stop":
            case "exit":
            case "quit":
                stop();
                System.exit(0);
                break;

            default:
                logInfo("未知指令: %s。输入 help 查看可用指令", cmd);
                break;
        }
    }

    // ========== 入口 ==========

    public static void main(String[] args) {
        int port = 25565;

        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                try {
                    port = Integer.parseInt(args[i + 1]);
                } catch (NumberFormatException e) {
                    LOGGER.warning("无效端口号: " + args[i + 1]);
                }
            }
        }

        ChatLinkServer server = new ChatLinkServer(port);
        try {
            server.start();
            Thread.currentThread().join();
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "服务器启动失败: " + e.getMessage());
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            server.stop();
        }
    }
}