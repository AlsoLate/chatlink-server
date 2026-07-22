package com.xingdu.chatlink.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Gson;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.List;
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
    private static final Gson GSON = new Gson();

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
            case MessageProtocol.TYPE_AUTH:            handleAuth(data); break;
            case MessageProtocol.TYPE_HEARTBEAT:        handleHeartbeat(); break;
            case MessageProtocol.TYPE_LIST_DOMAINS:     handleListDomains(); break;
            case MessageProtocol.TYPE_CREATE_DOMAIN:    handleCreateDomain(data); break;
            case MessageProtocol.TYPE_JOIN_DOMAIN:      handleJoinDomain(data); break;
            case MessageProtocol.TYPE_LEAVE_DOMAIN:     handleLeaveDomain(data); break;
            case MessageProtocol.TYPE_CHAT_MESSAGE:     handleChatMessage(data); break;
            case MessageProtocol.TYPE_DELETE_DOMAIN:    handleDeleteDomain(data); break;
            case MessageProtocol.TYPE_PRIVATE_MESSAGE:  handlePrivateMessage(data); break;
            case MessageProtocol.TYPE_SET_ROLE:         handleSetRole(data); break;
            case MessageProtocol.TYPE_KICK_PLAYER:      handleKickPlayer(data); break;
            case MessageProtocol.TYPE_MUTE_PLAYER:      handleMutePlayer(data); break;
            case MessageProtocol.TYPE_UNMUTE_PLAYER:    handleUnmutePlayer(data); break;
            case MessageProtocol.TYPE_SET_DESCRIPTION:  handleSetDescription(data); break;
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
        respData.addProperty("version", ChatLinkServer.VERSION);
        sendOk(MessageProtocol.TYPE_AUTH, respData);

        ChatLinkServer.logInfo("客户端已认证: %s (UUID: %s)", username, uuid);

        // v1.0.1: 发送已加入的域列表
        sendDomainJoinedList();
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
                GSON.toJsonTree(result.domain.getPlayerNameList()));
        sendOk(MessageProtocol.TYPE_JOIN_DOMAIN, respData);

        String joinPush = MessageProtocol.buildPlayerJoinedPush(
                result.domain.id, playerName, result.domain.getPlayerCount());
        server.broadcastToDomain(result.domain.id, joinPush, playerUuid);

        ChatLinkServer.logInfo("%s 加入了域 %s [%s]", playerName, result.domain.name, domainId);

        // v1.0.1: 推送最近 20 条消息历史
        sendMessageHistory(result.domain);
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

        // v1.0.1: 检查是否被禁言
        if (domain.isMuted(playerUuid)) {
            sendError(MessageProtocol.TYPE_CHAT_MESSAGE, "你已被禁言");
            return;
        }

        long timestamp = System.currentTimeMillis() / 1000;
        String msgId = UUID.randomUUID().toString();
        String trimmedMessage = message.trim();

        // v1.0.1: 保存消息到历史
        domain.addMessage(msgId, playerUuid, playerName, trimmedMessage, timestamp);

        String chatPush = MessageProtocol.buildChatMessagePush(
                domainId, domain.name, playerUuid, playerName,
                trimmedMessage, timestamp);
        server.broadcastToDomain(domainId, chatPush, null);

        ChatLinkServer.logInfo("[%s] %s: %s", domain.name, playerName, trimmedMessage);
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

    // ========== v1.0.1 新增消息处理 ==========

    /**
     * 处理私聊消息
     */
    private void handlePrivateMessage(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_PRIVATE_MESSAGE, "数据为空");
            return;
        }

        String targetName = getString(data, "target_name");
        String message = getString(data, "message");

        if (targetName == null || targetName.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_PRIVATE_MESSAGE, "目标玩家名不能为空");
            return;
        }
        if (message == null || message.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_PRIVATE_MESSAGE, "消息不能为空");
            return;
        }

        // 不能给自己发私聊
        if (targetName.equals(playerName)) {
            sendError(MessageProtocol.TYPE_PRIVATE_MESSAGE, "不能给自己发私聊消息");
            return;
        }

        ClientSession targetSession = server.findSessionByPlayerName(targetName.trim());
        if (targetSession == null) {
            sendError(MessageProtocol.TYPE_PRIVATE_MESSAGE, "目标玩家不在线");
            return;
        }

        long timestamp = System.currentTimeMillis() / 1000;
        String trimmedMessage = message.trim();

        // 推送给目标玩家
        String privatePush = MessageProtocol.buildPrivateMessagePush(
                playerUuid, playerName, targetName, trimmedMessage, timestamp);
        targetSession.send(privatePush);

        // 发送确认给发送者
        String sentPush = MessageProtocol.buildPrivateMessageSentPush(
                targetName, trimmedMessage, timestamp);
        send(sentPush);

        ChatLinkServer.logInfo("[私聊] %s -> %s: %s", playerName, targetName, trimmedMessage);
    }

    /**
     * 处理设置角色
     */
    private void handleSetRole(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String targetName = getString(data, "target_name");
        String role = getString(data, "role");

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "域 ID 不能为空");
            return;
        }
        if (targetName == null || targetName.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "目标玩家名不能为空");
            return;
        }
        if (role == null || role.isEmpty()) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "角色不能为空");
            return;
        }

        // 验证角色名
        if (!"CREATOR".equals(role) && !"ADMIN".equals(role) && !"MEMBER".equals(role)) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "无效的角色：角色必须是 CREATOR、ADMIN 或 MEMBER");
            return;
        }

        ClientSession targetSession = server.findSessionByPlayerName(targetName.trim());
        if (targetSession == null) {
            sendError(MessageProtocol.TYPE_SET_ROLE, "目标玩家不在线");
            return;
        }

        DomainManager.OperationResult result = server.getDomainManager()
                .setRole(domainId, playerUuid, targetSession.getPlayerUuid(), role);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_SET_ROLE, result.error);
            return;
        }

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domainId);
        respData.addProperty("target_name", targetName);
        respData.addProperty("role", role);
        sendOk(MessageProtocol.TYPE_SET_ROLE, respData);

        ChatLinkServer.logInfo("角色设置 [%s]: %s 被 %s 设为 %s", domainId, targetName, playerName, role);
    }

    /**
     * 处理踢出玩家
     */
    private void handleKickPlayer(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_KICK_PLAYER, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String targetName = getString(data, "target_name");

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_KICK_PLAYER, "域 ID 不能为空");
            return;
        }
        if (targetName == null || targetName.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_KICK_PLAYER, "目标玩家名不能为空");
            return;
        }

        ClientSession targetSession = server.findSessionByPlayerName(targetName.trim());
        if (targetSession == null) {
            sendError(MessageProtocol.TYPE_KICK_PLAYER, "目标玩家不在线");
            return;
        }

        String targetUuid = targetSession.getPlayerUuid();
        DomainManager.OperationResult result = server.getDomainManager()
                .kickPlayer(domainId, playerUuid, targetUuid);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_KICK_PLAYER, result.error);
            return;
        }

        // 向被踢玩家发送踢出通知
        String kickPush = MessageProtocol.buildKickPlayerPush(domainId,
                "你已被 " + playerName + " 踢出域");
        targetSession.send(kickPush);

        // 广播 player_left 给域内其他玩家
        DomainManager.ChatDomain domain = server.getDomainManager().getDomain(domainId);
        if (domain != null) {
            String leavePush = MessageProtocol.buildPlayerLeftPush(domainId, targetName, domain.getPlayerCount());
            server.broadcastToDomain(domainId, leavePush, null);
        }

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domainId);
        respData.addProperty("target_name", targetName);
        sendOk(MessageProtocol.TYPE_KICK_PLAYER, respData);

        ChatLinkServer.logInfo("踢出玩家 [%s]: %s 被 %s 踢出", domainId, targetName, playerName);
    }

    /**
     * 处理禁言玩家
     */
    private void handleMutePlayer(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_MUTE_PLAYER, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String targetName = getString(data, "target_name");
        long duration = getLong(data, "duration", 300);

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_MUTE_PLAYER, "域 ID 不能为空");
            return;
        }
        if (targetName == null || targetName.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_MUTE_PLAYER, "目标玩家名不能为空");
            return;
        }

        ClientSession targetSession = server.findSessionByPlayerName(targetName.trim());
        if (targetSession == null) {
            sendError(MessageProtocol.TYPE_MUTE_PLAYER, "目标玩家不在线");
            return;
        }

        DomainManager.OperationResult result = server.getDomainManager()
                .mutePlayer(domainId, playerUuid, targetSession.getPlayerUuid(), duration);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_MUTE_PLAYER, result.error);
            return;
        }

        // 向被禁言玩家发送通知
        String mutePush = MessageProtocol.buildMutePlayerPush(domainId, duration);
        targetSession.send(mutePush);

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domainId);
        respData.addProperty("target_name", targetName);
        respData.addProperty("duration", duration);
        sendOk(MessageProtocol.TYPE_MUTE_PLAYER, respData);

        ChatLinkServer.logInfo("禁言 [%s]: %s 被 %s 禁言 %d 秒", domainId, targetName, playerName, duration);
    }

    /**
     * 处理解除禁言
     */
    private void handleUnmutePlayer(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_UNMUTE_PLAYER, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String targetName = getString(data, "target_name");

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_UNMUTE_PLAYER, "域 ID 不能为空");
            return;
        }
        if (targetName == null || targetName.trim().isEmpty()) {
            sendError(MessageProtocol.TYPE_UNMUTE_PLAYER, "目标玩家名不能为空");
            return;
        }

        ClientSession targetSession = server.findSessionByPlayerName(targetName.trim());
        if (targetSession == null) {
            sendError(MessageProtocol.TYPE_UNMUTE_PLAYER, "目标玩家不在线");
            return;
        }

        DomainManager.OperationResult result = server.getDomainManager()
                .unmutePlayer(domainId, playerUuid, targetSession.getPlayerUuid());

        if (!result.success) {
            sendError(MessageProtocol.TYPE_UNMUTE_PLAYER, result.error);
            return;
        }

        // 向被解除禁言的玩家发送通知
        String unmutePush = MessageProtocol.buildUnmutePlayerPush(domainId);
        targetSession.send(unmutePush);

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domainId);
        respData.addProperty("target_name", targetName);
        sendOk(MessageProtocol.TYPE_UNMUTE_PLAYER, respData);

        ChatLinkServer.logInfo("解除禁言 [%s]: %s 被 %s 解除禁言", domainId, targetName, playerName);
    }

    /**
     * 处理设置域描述
     */
    private void handleSetDescription(JsonObject data) {
        if (!checkAuth()) return;
        if (data == null) {
            sendError(MessageProtocol.TYPE_SET_DESCRIPTION, "数据为空");
            return;
        }

        String domainId = getString(data, "domain_id");
        String description = getString(data, "description");

        if (domainId == null || domainId.isEmpty()) {
            sendError(MessageProtocol.TYPE_SET_DESCRIPTION, "域 ID 不能为空");
            return;
        }

        DomainManager.OperationResult result = server.getDomainManager()
                .setDescription(domainId, playerUuid, description);

        if (!result.success) {
            sendError(MessageProtocol.TYPE_SET_DESCRIPTION, result.error);
            return;
        }

        JsonObject respData = new JsonObject();
        respData.addProperty("domain_id", domainId);
        respData.addProperty("description", description != null ? description : "");
        sendOk(MessageProtocol.TYPE_SET_DESCRIPTION, respData);

        // 广播域描述更新给域内所有玩家
        String descPush = MessageProtocol.buildDomainDescriptionPush(domainId, description);
        server.broadcastToDomain(domainId, descPush, null);

        ChatLinkServer.logInfo("域描述已更新 [%s]: %s", domainId, playerName);
    }

    // ========== 断开连接 ==========

    public void disconnect() {
        if (!running) return;
        running = false;

        if (authenticated) {
            try {
                // 离开所有加入的域
                java.util.Set<String> domainIds = server.getDomainManager().getPlayerDomains(playerUuid);
                for (String domainId : new java.util.ArrayList<>(domainIds)) {
                    DomainManager.LeaveResult result = server.getDomainManager()
                            .leaveDomain(domainId, playerUuid, playerName);
                    if (result.success) {
                        String leavePush = MessageProtocol.buildPlayerLeftPush(
                                domainId, playerName, result.domain.getPlayerCount());
                        server.broadcastToDomain(domainId, leavePush, null);
                    }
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

    /**
     * 发送消息历史给当前玩家
     */
    private void sendMessageHistory(DomainManager.ChatDomain domain) {
        List<DomainManager.HistoryMessage> recentMessages = domain.getRecentMessages(20);
        JsonArray messagesArray = new JsonArray();
        for (DomainManager.HistoryMessage msg : recentMessages) {
            JsonObject msgObj = new JsonObject();
            msgObj.addProperty("message_id", msg.messageId);
            msgObj.addProperty("sender_uuid", msg.senderUuid);
            msgObj.addProperty("sender_name", msg.senderName);
            msgObj.addProperty("message", msg.message);
            msgObj.addProperty("timestamp", msg.timestamp);
            messagesArray.add(msgObj);
        }
        String historyPush = MessageProtocol.buildMessageHistoryPush(domain.id, messagesArray);
        send(historyPush);
    }

    /**
     * 发送已加入域列表
     */
    private void sendDomainJoinedList() {
        List<DomainManager.ChatDomain> joinedDomains = server.getDomainManager()
                .getPlayerJoinedDomains(playerUuid);
        if (!joinedDomains.isEmpty()) {
            JsonObject data = MessageProtocol.buildDomainJoinedListData(joinedDomains);
            String push = MessageProtocol.buildOkResponse(MessageProtocol.TYPE_DOMAIN_JOINED_LIST, data);
            send(push);
        }
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) return null;
        return obj.get(key).getAsString();
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key)) return defaultValue;
        return obj.get(key).getAsBoolean();
    }

    private static long getLong(JsonObject obj, String key, long defaultValue) {
        if (obj == null || !obj.has(key)) return defaultValue;
        return obj.get(key).getAsLong();
    }
}