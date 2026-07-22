package com.xingdu.chatlink.server;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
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

    public static final String VERSION = "1.0.1";
    private static final Logger LOGGER = Logger.getLogger("ChatLinkServer");

    private final int port;
    private final int webPort;
    private final DomainManager domainManager;
    private final List<ClientSession> sessions = new CopyOnWriteArrayList<>();
    private final Path dataDir;

    private ServerSocket serverSocket;
    private WebServer webServer;
    private Thread acceptThread;
    private Thread consoleThread;
    private Thread timeoutThread;
    private volatile boolean running = false;

    public ChatLinkServer(int port, int webPort) {
        this.port = port;
        this.webPort = webPort;
        this.domainManager = new DomainManager();
        this.dataDir = new File("data").toPath();
    }

    public Logger getLogger() { return LOGGER; }
    public DomainManager getDomainManager() { return domainManager; }
    public List<ClientSession> getSessions() { return sessions; }

    /**
     * 启动服务器
     */
    public void start() throws IOException {
        // 创建数据目录并加载持久化数据
        Files.createDirectories(dataDir);
        loadData();

        serverSocket = new ServerSocket(port);
        running = true;

        logInfo("========================================");
        logInfo("  ChatLink 聊天服务器 v%s", VERSION);
        logInfo("  监听端口: %d", port);
        logInfo("  Web 端口: %d", webPort);
        logInfo("  数据目录: %s", dataDir.toAbsolutePath());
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

        // 启动 Web 服务器
        try {
            webServer = new WebServer(this, webPort);
            webServer.start();
        } catch (IOException e) {
            logInfo("Web 服务器启动失败: %s", e.getMessage());
        }
    }

    /**
     * 停止服务器
     */
    public void stop() {
        running = false;
        logInfo("正在关闭服务器...");

        // 保存数据
        saveData();

        // 停止 Web 服务器
        if (webServer != null) {
            webServer.stop();
        }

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
                java.util.Set<String> playerDomains = domainManager.getPlayerDomains(session.getPlayerUuid());
                if (playerDomains.contains(domainId)
                        && (excludeUuid == null || !excludeUuid.equals(session.getPlayerUuid()))) {
                    session.send(json);
                }
            }
        }
    }

    /**
     * 向指定玩家发送消息
     */
    public void sendToPlayer(String playerUuid, String json) {
        for (ClientSession session : sessions) {
            if (session.isAuthenticated() && playerUuid.equals(session.getPlayerUuid())) {
                session.send(json);
                return;
            }
        }
    }

    /**
     * 根据玩家名发送消息
     */
    public void sendToPlayerByName(String playerName, String json) {
        ClientSession session = findSessionByPlayerName(playerName);
        if (session != null) {
            session.send(json);
        }
    }

    /**
     * 根据玩家名查找会话
     */
    public ClientSession findSessionByPlayerName(String name) {
        for (ClientSession session : sessions) {
            if (session.isAuthenticated() && name.equals(session.getPlayerName())) {
                return session;
            }
        }
        return null;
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

    // ========== 持久化 ==========

    private void saveData() {
        try {
            PersistenceManager.saveDomains(domainManager, dataDir.resolve("domains.json"));
            PersistenceManager.saveMessages(domainManager, dataDir.resolve("messages.json"));
            logInfo("数据已保存");
        } catch (Exception e) {
            LOGGER.warning("保存数据失败: " + e.getMessage());
        }
    }

    private void loadData() {
        try {
            // 加载域数据
            Map<String, PersistenceManager.SavedDomain> savedDomains =
                    PersistenceManager.loadDomains(dataDir.resolve("domains.json"));

            int maxId = 0;
            for (PersistenceManager.SavedDomain sd : savedDomains.values()) {
                DomainManager.ChatDomain domain = new DomainManager.ChatDomain(
                        sd.id, sd.name, sd.creatorUuid, sd.isPublic, sd.showPlayerCount);
                domain.setDescription(sd.description);

                // 恢复角色
                for (Map.Entry<String, String> entry : sd.roles.entrySet()) {
                    domain.setRole(entry.getKey(), entry.getValue());
                }

                domainManager.addDomainDirect(domain);

                // 解析 ID 编号
                try {
                    int idNum = Integer.parseInt(sd.id);
                    if (idNum > maxId) maxId = idNum;
                } catch (NumberFormatException ignored) {}
            }

            if (maxId > 0) {
                domainManager.setCounterValue(maxId + 1);
            }

            // 加载消息历史
            Map<String, List<PersistenceManager.SavedMessage>> savedMessages =
                    PersistenceManager.loadMessages(dataDir.resolve("messages.json"));

            for (Map.Entry<String, List<PersistenceManager.SavedMessage>> entry : savedMessages.entrySet()) {
                DomainManager.ChatDomain domain = domainManager.getDomain(entry.getKey());
                if (domain != null) {
                    for (PersistenceManager.SavedMessage sm : entry.getValue()) {
                        domain.addMessage(sm.messageId, sm.senderUuid, sm.senderName, sm.message, sm.timestamp);
                    }
                }
            }

            if (!savedDomains.isEmpty()) {
                logInfo("已从持久化数据恢复 %d 个域", savedDomains.size());
            }
        } catch (Exception e) {
            LOGGER.warning("加载数据失败: " + e.getMessage());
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
                logInfo("  domains - 列出所有域（含非公开）");
                logInfo("  kick <玩家名> - 踢出玩家");
                logInfo("  save    - 手动保存数据");
                logInfo("  stop    - 停止服务器");
                logInfo("  status  - 查看服务器状态");
                break;

            case "list":
                if (sessions.isEmpty()) {
                    logInfo("当前无在线玩家");
                } else {
                    logInfo("在线玩家 (%d 人):", sessions.size());
                    for (ClientSession s : sessions) {
                        java.util.Set<String> domainIds = s.isAuthenticated()
                                ? domainManager.getPlayerDomains(s.getPlayerUuid()) : null;
                        String domainStr = (domainIds != null && !domainIds.isEmpty())
                                ? " [域: " + String.join(", ", domainIds) + "]" : "";
                        logInfo("  %s - %s%s", s.getSessionId(), s.getLogName(), domainStr);
                    }
                }
                break;

            case "domains":
                List<DomainManager.DomainInfo> domainList = domainManager.getDomainInfoListFull();
                if (domainList.isEmpty()) {
                    logInfo("当前无域");
                } else {
                    logInfo("所有域 (%d 个):", domainList.size());
                    for (DomainManager.DomainInfo d : domainList) {
                        String desc = (d.description != null && !d.description.isEmpty())
                                ? " - " + d.description : "";
                        logInfo("  [%s] %s - %s 人 (创建者: %s)%s",
                                d.id, d.name,
                                d.showPlayerCount ? String.valueOf(d.playerCount) : "?",
                                d.creatorName, desc);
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

            case "save":
                saveData();
                logInfo("数据已手动保存");
                break;

            case "status":
                logInfo("服务器状态:");
                logInfo("  版本: %s", VERSION);
                logInfo("  在线玩家: %d", sessions.size());
                logInfo("  域数量: %d", domainManager.getDomainCount());
                logInfo("  域中玩家: %d", domainManager.getTotalPlayerCount());
                logInfo("  端口: %d", port);
                logInfo("  Web 端口: %d", webPort);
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
        int webPort = 8080;

        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                try {
                    port = Integer.parseInt(args[i + 1]);
                } catch (NumberFormatException e) {
                    LOGGER.warning("无效端口号: " + args[i + 1]);
                }
            }
            if ("--web-port".equals(args[i]) && i + 1 < args.length) {
                try {
                    webPort = Integer.parseInt(args[i + 1]);
                } catch (NumberFormatException e) {
                    LOGGER.warning("无效 Web 端口号: " + args[i + 1]);
                }
            }
        }

        ChatLinkServer server = new ChatLinkServer(port, webPort);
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