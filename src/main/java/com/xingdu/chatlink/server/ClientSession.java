package com.xingdu.chatlink.server;

import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * ChatLink 客户端会话
 * 每个客户端连接对应一个会话实例，管理读/写线程和认证状态
 *
 * @author 星渡
 */
public class ClientSession {

    private static final int HEARTBEAT_TIMEOUT_MS = 90_000;

    private final ChatLinkServer server;
    private final Socket socket;
    private final PrintWriter writer;
    private final BufferedReader reader;

    private String sessionId;
    private String playerUuid;
    private String playerName;
    private boolean authenticated = false;
    private volatile long lastHeartbeat = System.currentTimeMillis();
    private volatile boolean running = true;

    public ClientSession(ChatLinkServer server, Socket socket) throws IOException {
        this.server = server;
        this.socket = socket;
        this.socket.setTcpNoDelay(true);
        this.writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), "UTF-8"), true);
        this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
    }

    public void start() {
        Thread readThread = new Thread(this::readLoop, "Session-" + socket.getInetAddress().getHostAddress());
        readThread.setDaemon(true);
        readThread.start();
        ChatLinkServer.logInfo("新连接: %s", socket.getInetAddress().getHostAddress());
    }

    public String getSessionId() { return sessionId; }
    public String getPlayerUuid() { return playerUuid; }
    public String getPlayerName() { return playerName; }
    public boolean isAuthenticated() { return authenticated; }

    public boolean isTimedOut() {
        return System.currentTimeMillis() - lastHeartbeat > HEARTBEAT_TIMEOUT_MS;
    }

    public String getLogName() {
        if (playerName != null) return playerName;
        return socket.getInetAddress().getHostAddress();
    }

    // ========== 消息发送 ==========

    public synchronized void send(String json) {
        if (writer != null && !writer.checkError()) {
            writer.println(json);
            writer.flush();
        }
    }

    public void sendOk(String type, JsonObject data) {
        send(MessageProtocol.buildOkResponse(type, data));
    }

    public void sendError(String type, String error) {
        send(MessageProtocol.buildErrorResponse(type, error));
    }

    // ========== 读取循环 ==========

    private void readLoop() {
        try {
            String line;
            while (running && (line = reader.readLine()) != null) {
                lastHeartbeat = System.currentTimeMillis();
                handleMessage(line);
            }
        } catch (IOException e) {
            if (running) {
                ChatLinkServer.logFine("客户端 %s 读取异常: %s", getLogName(), e.getMessage());
            }
        } finally {
            disconnect();
        }
    }

    private void handleMessage(String raw) {
        JsonObject message = MessageProtocol.parse(raw);
        if (message == null) return;

        String type = MessageProtocol.getType(message);
        JsonObject data = MessageProtocol.getData(message);
        if (type == null) return;

        ChatLinkServer.logFine("收到消息 [%s] 来自 %s", type, getLogName());

        switch (type) {
            case MessageProtocol.TYPE_AUTH:      handleAuth(data); break;
            case MessageProtocol.TYPE_HEARTBEAT:  handleHeartbeat(); break;
            case MessageProtocol.TYPE_LIST_DOMAINS: handleListDomains(); break;
            case MessageProtocol.TYPE_CREATE_DOMAIN: handleCreateDomain(data); break;
            case MessageProtocol.TYPE_JOIN_DOMAIN:  handleJoinDomain(data); break;
            case MessageProtocol.TYPE_LEAVE_DOMAIN: handleLeaveDomain(data); break;
            case MessageProtocol.TYPE_CHAT_MESSAGE: handleChatMessage(data); break;
            case MessageProtocol.TYPE_DELETE_DOMAIN: handleDeleteDomain(data); break;
            default:
                ChatLinkServer.logFine("未知消息类型: %s", type);
                break;
        }
    }

    // ========== 消息处理 ==========

    private void handleAuth(JsonObject data) {
        if (data == null) {
            sendError(MessageProtocol.TYPE_AUTH, "认证数据为空");
            return;
        }

        String uuid = getString(data, "uuid");
        String username = getString(data, "username");

        if (uuid == null || uuid.isEmpty() || username == null || username.isEmpty()) {
            sendError(MessageProtocol.TYPE_AUTH, "UUID 或用户名不能为空");
            return;
        }

        this.playerUuid = uuid;
        this.playerName = username;
        this.sessionId = UUID.randomUUID().toString().substring(0, 8);
        this.authenticated = true;

        JsonObject respData = new JsonObject();
        respData.addProperty("session_id", sessionId);
        respData.addProperty("server_name", "ChatLink Server");
        sendOk(MessageProtocol.TYPE_AUTH, respData);

        ChatLinkServer.logInfo("客户端已认证: %s (UUID: %s)", username, uuid);
    }

    private void handleHeartbeat() {
        JsonObject data = new JsonObject();
        data.addProperty("server_time", System.currentTimeMillis() / 1000);
        sendOk(MessageProtocol.TYPE_HEARTBEAT, data);
    }

    private void handleListDomains() {
        if (!checkAuth()) return;
        sendOk(MessageProtocol.TYPE_LIST_DOMAINS,
                MessageProtocol.buildDomainListData(server.getDomainManager().getDomainInfoList()));
    }

    private void handleCreateDomain(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_CREATE_DOMAIN, "数据为空");
            return;
        }

        String name = getString(data, "name");
        boolean isPublic = getBoolean(data, "is_public", true);
        boolean showPlayerCount = getBoolean(data, "show_player_count", true);

        if (name == null || name.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_CREATE_DOMAIN, "域名称不能为空");
            return;
        }

        DomainManager.ChatDomain domain = server.getDomainManager()
                .createDomain(name.trim(), playerUuid, isPublic, showPlayerCount);

        // 自动加入创建的域
        DomainManager.JoinResult joinResult = server.getDomainManager()
                .joinDomain(domain.id, playerUuid, playerName);

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domain.id);
        respData.addProperty("name", domain.name);
        respData.addProperty("is_public", domain.isPublic);
        respData.addProperty("show_player_count", domain.showPlayerCount);
        sendOk(MessageProtocol.TYPE_CREATE_DOMAIN, respData);

        ChatLinkServer.logInfo("域已创建: %s [%s] 由 %s（已自动加入）", domain.name, domain.id, playerName);
    }

    private void handleJoinDomain(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_JOIN_DOMAIN, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_JOIN_DOMAIN, "域 ID 不能为空");
            return;
        }

        DomainManager.JoinResult result = server.getDomainManager()
                .joinDomain(domainId, playerUuid, playerName);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_JOIN_DOMAIN, result.error);
            return;
        }

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", result.domain.id);
        respData.addProperty("domain_name", result.domain.name);
        respData.add("players",
                new com.google.gson.Gson().toJsonTree(result.domain.getPlayerNameList()));
        sendOk(MessageProtocol.TYPE_JOIN_DOMAIN, respData);

        String joinPush = MessageProtocol.buildPlayerJoinedPush(
                result.domain.id, playerName, result.domain.getPlayerCount());
        server.broadcastToDomain(result.domain.id, joinPush, playerUuid);

        ChatLinkServer.logInfo("%s 加入了域 %s [%s]", playerName, result.domain.name, domainId);
    }

    private void handleLeaveDomain(JsonObject data) {
        if (!checkAuth()) return;

        String domainId = data != null ? getString(data, "domain_id") : null;
        if (domainId == null || domainId.isEmpty()) {
            domainId = server.getDomainManager().getPlayerDomainId(playerUuid);
        }

        if (domainId == null) {
            sendError(MessageProtocol.TYPE_LEAVE_DOMAIN, "未加入任何域");
            return;
        }

        DomainManager.LeaveResult result = server.getDomainManager()
                .leaveDomain(domainId, playerUuid, playerName);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_LEAVE_DOMAIN, result.error);
            return;
        }

        sendOk(MessageProtocol.TYPE_LEAVE_DOMAIN, new JsonObject());

        int remainingCount = result.domain.getPlayerCount();
        String leavePush = MessageProtocol.buildPlayerLeftPush(domainId, playerName, remainingCount);
        server.broadcastToDomain(domainId, leavePush, null);

        ChatLinkServer.logInfo("%s 离开了域 [%s]", playerName, domainId);
    }

    private void handleChatMessage(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_CHAT_MESSAGE, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String message = getString(data, "message");

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_CHAT_MESSAGE, "域 ID 不能为空");
            return;
        }
        if (message == null || message.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_CHAT_MESSAGE, "消息不能为空");
            return;
        }

        DomainManager.ChatDomain domain = server.getDomainManager().getDomain(domainId);
        if (domain == null) {
            sendError(MessageProtocol.TYPE_CHAT_MESSAGE, "域不存在");
            return;
        }

        String chatPush = MessageProtocol.buildChatMessagePush(
                domainId, domain.name, playerUuid, playerName,
                message.trim(), System.currentTimeMillis() / 1000);
        server.broadcastToDomain(domainId, chatPush, null);

        ChatLinkServer.logInfo("[%s] %s: %s", domain.name, playerName, message.trim());
    }

    private void handleDeleteDomain(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_DELETE_DOMAIN, "数据为空");
            return;
        }
        String domainId = getString(data, "domain_id");
        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_DELETE_DOMAIN, "域 ID 不能为空");
            return;
        }

        DomainManager.ChatDomain domain = server.getDomainManager().getDomain(domainId);
        if (domain == null) {
            sendError(MessageProtocol.TYPE_DELETE_DOMAIN, "域不存在");
            return;
        }
        if (!domain.creatorUuid.equals(playerUuid)) {
            sendError(MessageProtocol.TYPE_DELETE_DOMAIN, "只有域创建者才能删除域");
            return;
        }

        // 广播域中所有玩家被移除
        String notice = MessageProtocol.buildChatMessagePush(domainId, domain.name,
                "system", "系统", "域已被创建者删除", System.currentTimeMillis() / 1000);
        server.broadcastToDomain(domainId, notice, null);

        server.getDomainManager().removeDomain(domainId);
        sendOk(MessageProtocol.TYPE_DELETE_DOMAIN, new JsonObject());

        ChatLinkServer.logInfo("域已被删除: %s [%s] 由 %s", domain.name, domainId, playerName);
    }

    // ========== 断开连接 ==========

    public void disconnect() {
        if (!running) return;
        running = false;

        if (authenticated) {
            try {
                DomainManager.LeaveResult result = server.getDomainManager()
                        .leaveCurrentDomain(playerUuid, playerName);
                if (result.success) {
                    String leavePush = MessageProtocol.buildPlayerLeftPush(
                            result.domain.id, playerName, result.domain.getPlayerCount());
                    server.broadcastToDomain(result.domain.id, leavePush, null);
                }
            } catch (Exception ignored) {}
        }

        try {
            if (reader != null) reader.close();
            if (writer != null) writer.close();
            if (socket != null && !socket.isClosed()) socket.close();
        } catch (IOException ignored) {}

        server.removeSession(this);
        ChatLinkServer.logInfo("连接已断开: %s", getLogName());
    }

    // ========== 辅助方法 ==========

    private boolean checkAuth() {
        if (!authenticated) {
            sendError("auth", "请先认证");
            return false;
        }
        return true;
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) return null;
        return obj.get(key).getAsString();
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key)) return defaultValue;
        return obj.get(key).getAsBoolean();
    }
}