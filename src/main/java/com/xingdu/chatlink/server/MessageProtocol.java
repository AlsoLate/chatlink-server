package com.xingdu.chatlink.server;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.List;

/**
 * ChatLink 服务端消息协议
 * 定义消息类型常量，提供 JSON 构建与解析方法
 *
 * @author 星渡
 */
public class MessageProtocol {

    private static final Gson GSON = new Gson();

    // ========== 消息类型常量 ==========

    public static final String TYPE_AUTH = "auth";
    public static final String TYPE_HEARTBEAT = "heartbeat";
    public static final String TYPE_LIST_DOMAINS = "list_domains";
    public static final String TYPE_CREATE_DOMAIN = "create_domain";
    public static final String TYPE_JOIN_DOMAIN = "join_domain";
    public static final String TYPE_LEAVE_DOMAIN = "leave_domain";
    public static final String TYPE_CHAT_MESSAGE = "chat_message";
    public static final String TYPE_PLAYER_JOINED = "player_joined";
    public static final String TYPE_PLAYER_LEFT = "player_left";
    public static final String TYPE_DISCONNECT = "disconnect";
    public static final String TYPE_DELETE_DOMAIN = "delete_domain";

    // ========== 响应状态常量 ==========

    public static final String STATUS_OK = "ok";
    public static final String STATUS_ERROR = "error";

    // ========== 消息解析方法 ==========

    public static JsonObject parse(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return JsonParser.parseString(raw).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    public static String getType(JsonObject message) {
        if (message == null || !message.has("type")) return null;
        return message.get("type").getAsString();
    }

    public static JsonObject getData(JsonObject message) {
        if (message == null || !message.has("data")) return null;
        return message.getAsJsonObject("data");
    }

    // ========== 响应构建方法 ==========

    /** 构建成功响应 */
    public static String buildOkResponse(String type, JsonObject data) {
        JsonObject response = new JsonObject();
        response.addProperty("type", type);
        response.addProperty("status", STATUS_OK);
        response.add("data", data != null ? data : new JsonObject());
        return GSON.toJson(response);
    }

    /** 构建错误响应 */
    public static String buildErrorResponse(String type, String error) {
        JsonObject response = new JsonObject();
        response.addProperty("type", type);
        response.addProperty("status", STATUS_ERROR);
        response.addProperty("error", error != null ? error : "未知错误");
        return GSON.toJson(response);
    }

    // ========== 推送消息构建方法 ==========

    /** 构建聊天消息推送 */
    public static String buildChatMessagePush(String domainId, String domainName,
                                               String senderUuid, String senderName,
                                               String message, long timestamp) {
        JsonObject data = new JsonObject();
        data.addProperty("domain_id", domainId);
        data.addProperty("domain_name", domainName);
        data.addProperty("sender_uuid", senderUuid);
        data.addProperty("sender_name", senderName);
        data.addProperty("message", message);
        data.addProperty("timestamp", timestamp);
        return buildPush(TYPE_CHAT_MESSAGE, data);
    }

    /** 构建玩家加入通知 */
    public static String buildPlayerJoinedPush(String domainId, String playerName, int playerCount) {
        JsonObject data = new JsonObject();
        data.addProperty("domain_id", domainId);
        data.addProperty("player_name", playerName);
        data.addProperty("player_count", playerCount);
        return buildPush(TYPE_PLAYER_JOINED, data);
    }

    /** 构建玩家离开通知 */
    public static String buildPlayerLeftPush(String domainId, String playerName, int playerCount) {
        JsonObject data = new JsonObject();
        data.addProperty("domain_id", domainId);
        data.addProperty("player_name", playerName);
        data.addProperty("player_count", playerCount);
        return buildPush(TYPE_PLAYER_LEFT, data);
    }

    /** 构建域列表响应数据 */
    public static JsonObject buildDomainListData(List<DomainManager.DomainInfo> domains) {
        JsonObject data = new JsonObject();
        JsonArray arr = new JsonArray();
        for (DomainManager.DomainInfo d : domains) {
            JsonObject item = new JsonObject();
            item.addProperty("id", d.id);
            item.addProperty("name", d.name);
            item.addProperty("player_count", d.playerCount);
            item.addProperty("show_player_count", d.showPlayerCount);
            item.addProperty("latency_ms", d.latencyMs);
            arr.add(item);
        }
        data.add("domains", arr);
        return data;
    }

    // ========== 内部方法 ==========

    private static String buildPush(String type, JsonObject data) {
        JsonObject push = new JsonObject();
        push.addProperty("type", type);
        push.add("data", data);
        return GSON.toJson(push);
    }
}