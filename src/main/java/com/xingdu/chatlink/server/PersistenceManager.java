package com.xingdu.chatlink.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;

/**
 * ChatLink 数据持久化管理器
 * 负责将域数据和消息历史保存到 JSON 文件，服务器重启后恢复
 *
 * @author 星渡
 */
public class PersistenceManager {

    private static final Logger LOGGER = Logger.getLogger("PersistenceManager");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    // ========== 域持久化 ==========

    /**
     * 保存所有域数据到文件
     */
    public static void saveDomains(DomainManager domainManager, Path filePath) {
        try {
            JsonArray arr = new JsonArray();
            for (DomainManager.ChatDomain domain : domainManager.getAllDomains()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", domain.id);
                obj.addProperty("name", domain.name);
                obj.addProperty("creatorUuid", domain.creatorUuid);
                obj.addProperty("isPublic", domain.isPublic);
                obj.addProperty("showPlayerCount", domain.showPlayerCount);
                obj.addProperty("description", domain.getDescription());
                obj.addProperty("createdAt", domain.createdAt);

                // 角色
                JsonObject rolesObj = new JsonObject();
                for (Map.Entry<String, String> entry : domain.getRoles().entrySet()) {
                    rolesObj.addProperty(entry.getKey(), entry.getValue());
                }
                obj.add("roles", rolesObj);

                // 玩家列表（仅保存 UUID，名称在运行时动态获取）
                JsonArray playersArr = new JsonArray();
                for (String uuid : domain.getPlayers()) {
                    playersArr.add(uuid);
                }
                obj.add("players", playersArr);

                arr.add(obj);
            }

            Files.createDirectories(filePath.getParent());
            Files.writeString(filePath, GSON.toJson(arr), StandardCharsets.UTF_8);
            LOGGER.fine("域数据已保存: " + filePath);
        } catch (IOException e) {
            LOGGER.warning("保存域数据失败: " + e.getMessage());
        }
    }

    /**
     * 从文件加载域数据
     * @return Map<domainId, SavedDomain>
     */
    public static Map<String, SavedDomain> loadDomains(Path filePath) {
        Map<String, SavedDomain> result = new LinkedHashMap<>();
        try {
            if (!Files.exists(filePath)) {
                return result;
            }
            String content = Files.readString(filePath, StandardCharsets.UTF_8);
            JsonArray arr = JsonParser.parseString(content).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject obj = arr.get(i).getAsJsonObject();
                SavedDomain sd = new SavedDomain();
                sd.id = obj.get("id").getAsString();
                sd.name = obj.get("name").getAsString();
                sd.creatorUuid = obj.get("creatorUuid").getAsString();
                sd.isPublic = obj.get("isPublic").getAsBoolean();
                sd.showPlayerCount = obj.get("showPlayerCount").getAsBoolean();
                sd.description = obj.has("description") ? obj.get("description").getAsString() : "";
                sd.createdAt = obj.get("createdAt").getAsLong();

                if (obj.has("roles")) {
                    JsonObject rolesObj = obj.getAsJsonObject("roles");
                    for (String key : rolesObj.keySet()) {
                        sd.roles.put(key, rolesObj.get(key).getAsString());
                    }
                }

                if (obj.has("players")) {
                    JsonArray playersArr = obj.getAsJsonArray("players");
                    for (int j = 0; j < playersArr.size(); j++) {
                        sd.players.add(playersArr.get(j).getAsString());
                    }
                }

                result.put(sd.id, sd);
            }
            LOGGER.info("已加载 " + result.size() + " 个域");
        } catch (Exception e) {
            LOGGER.warning("加载域数据失败: " + e.getMessage());
        }
        return result;
    }

    // ========== 消息持久化 ==========

    /**
     * 保存所有域的消息历史到文件
     */
    public static void saveMessages(DomainManager domainManager, Path filePath) {
        try {
            JsonObject root = new JsonObject();
            for (DomainManager.ChatDomain domain : domainManager.getAllDomains()) {
                JsonArray messagesArr = new JsonArray();
                for (DomainManager.HistoryMessage msg : domain.getAllMessages()) {
                    JsonObject msgObj = new JsonObject();
                    msgObj.addProperty("messageId", msg.messageId);
                    msgObj.addProperty("senderUuid", msg.senderUuid);
                    msgObj.addProperty("senderName", msg.senderName);
                    msgObj.addProperty("message", msg.message);
                    msgObj.addProperty("timestamp", msg.timestamp);
                    messagesArr.add(msgObj);
                }
                root.add(domain.id, messagesArr);
            }

            Files.createDirectories(filePath.getParent());
            Files.writeString(filePath, GSON.toJson(root), StandardCharsets.UTF_8);
            LOGGER.fine("消息数据已保存: " + filePath);
        } catch (IOException e) {
            LOGGER.warning("保存消息数据失败: " + e.getMessage());
        }
    }

    /**
     * 从文件加载消息历史
     * @return Map<domainId, List<SavedMessage>>
     */
    public static Map<String, List<SavedMessage>> loadMessages(Path filePath) {
        Map<String, List<SavedMessage>> result = new LinkedHashMap<>();
        try {
            if (!Files.exists(filePath)) {
                return result;
            }
            String content = Files.readString(filePath, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(content).getAsJsonObject();
            for (String domainId : root.keySet()) {
                JsonArray messagesArr = root.getAsJsonArray(domainId);
                List<SavedMessage> messages = new ArrayList<>();
                for (int i = 0; i < messagesArr.size(); i++) {
                    JsonObject msgObj = messagesArr.get(i).getAsJsonObject();
                    SavedMessage sm = new SavedMessage();
                    sm.messageId = msgObj.get("messageId").getAsString();
                    sm.senderUuid = msgObj.get("senderUuid").getAsString();
                    sm.senderName = msgObj.get("senderName").getAsString();
                    sm.message = msgObj.get("message").getAsString();
                    sm.timestamp = msgObj.get("timestamp").getAsLong();
                    messages.add(sm);
                }
                result.put(domainId, messages);
            }
            LOGGER.info("已加载 " + result.size() + " 个域的消息历史");
        } catch (Exception e) {
            LOGGER.warning("加载消息数据失败: " + e.getMessage());
        }
        return result;
    }

    // ========== 数据类 ==========

    public static class SavedDomain {
        public String id;
        public String name;
        public String creatorUuid;
        public boolean isPublic;
        public boolean showPlayerCount;
        public String description = "";
        public long createdAt;
        public Map<String, String> roles = new LinkedHashMap<>();
        public List<String> players = new ArrayList<>();
    }

    public static class SavedMessage {
        public String messageId;
        public String senderUuid;
        public String senderName;
        public String message;
        public long timestamp;
    }
}