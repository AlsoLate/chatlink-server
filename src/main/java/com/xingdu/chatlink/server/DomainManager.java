package com.xingdu.chatlink.server;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ChatLink 域管理器
 * 负责聊天域的创建、删除、加入、离开，以及消息广播、角色管理、禁言管理
 *
 * @author 星渡
 */
public class DomainManager {

    /** 域 ID 计数器 */
    private static final AtomicInteger ID_COUNTER = new AtomicInteger(1);

    /** 所有域 */
    private final Map<String, ChatDomain> domains = new ConcurrentHashMap<>();

    /** 玩家当前所在的域（多域支持：一个玩家可以在多个域中） */
    private final Map<String, Set<String>> playerDomain = new ConcurrentHashMap<>();

    // ========== 域操作 ==========

    /**
     * 创建新域
     */
    public ChatDomain createDomain(String name, String creatorUuid, boolean isPublic, boolean showPlayerCount) {
        String id = generateDomainId();
        ChatDomain domain = new ChatDomain(id, name, creatorUuid, isPublic, showPlayerCount);
        // 创建者自动获得 CREATOR 角色
        domain.setRole(creatorUuid, "CREATOR");
        domains.put(id, domain);
        return domain;
    }

    /**
     * 删除域
     */
    public boolean removeDomain(String domainId) {
        ChatDomain domain = domains.remove(domainId);
        if (domain != null) {
            // 移除所有玩家对该域的引用
            for (String playerUuid : new ArrayList<>(domain.getPlayers())) {
                Set<String> domainSet = playerDomain.get(playerUuid);
                if (domainSet != null) {
                    domainSet.remove(domainId);
                    if (domainSet.isEmpty()) {
                        playerDomain.remove(playerUuid);
                    }
                }
            }
            return true;
        }
        return false;
    }

    /**
     * 玩家加入域（多域支持：不再自动离开旧域）
     */
    public JoinResult joinDomain(String domainId, String playerUuid, String playerName) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return JoinResult.fail("域不存在");
        }

        domain.addPlayer(playerUuid, playerName);
        playerDomain.computeIfAbsent(playerUuid, k -> ConcurrentHashMap.newKeySet()).add(domainId);

        return JoinResult.success(domain);
    }

    /**
     * 玩家离开域
     */
    public LeaveResult leaveDomain(String domainId, String playerUuid, String playerName) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return LeaveResult.fail("域不存在");
        }

        domain.removePlayer(playerUuid);
        Set<String> domainSet = playerDomain.get(playerUuid);
        if (domainSet != null) {
            domainSet.remove(domainId);
            if (domainSet.isEmpty()) {
                playerDomain.remove(playerUuid);
            }
        }

        // 如果域为空，自动删除
        if (domain.getPlayerCount() == 0) {
            domains.remove(domainId);
        }

        return LeaveResult.success(domain);
    }

    /**
     * 玩家离开当前域（离开第一个找到的域）
     */
    public LeaveResult leaveCurrentDomain(String playerUuid, String playerName) {
        Set<String> domainSet = playerDomain.get(playerUuid);
        if (domainSet == null || domainSet.isEmpty()) {
            return LeaveResult.fail("未加入任何域");
        }
        String domainId = domainSet.iterator().next();
        return leaveDomain(domainId, playerUuid, playerName);
    }

    /**
     * 获取玩家当前域 ID（返回第一个，向后兼容）
     */
    public String getPlayerDomainId(String playerUuid) {
        Set<String> domainSet = playerDomain.get(playerUuid);
        if (domainSet == null || domainSet.isEmpty()) return null;
        return domainSet.iterator().next();
    }

    /**
     * 获取玩家加入的所有域 ID
     */
    public Set<String> getPlayerDomains(String playerUuid) {
        Set<String> domainSet = playerDomain.get(playerUuid);
        if (domainSet == null) return Collections.emptySet();
        return new HashSet<>(domainSet);
    }

    /**
     * 获取玩家加入的域数量
     */
    public int getPlayerDomainCount(String playerUuid) {
        Set<String> domainSet = playerDomain.get(playerUuid);
        return domainSet != null ? domainSet.size() : 0;
    }

    /**
     * 获取玩家已加入的域列表
     */
    public List<ChatDomain> getPlayerJoinedDomains(String playerUuid) {
        List<ChatDomain> result = new ArrayList<>();
        Set<String> domainSet = playerDomain.get(playerUuid);
        if (domainSet != null) {
            for (String domainId : domainSet) {
                ChatDomain domain = domains.get(domainId);
                if (domain != null) {
                    result.add(domain);
                }
            }
        }
        return result;
    }

    /**
     * 获取域
     */
    public ChatDomain getDomain(String domainId) {
        return domains.get(domainId);
    }

    /**
     * 获取所有公开域
     */
    public List<ChatDomain> getPublicDomains() {
        List<ChatDomain> result = new ArrayList<>();
        for (ChatDomain domain : domains.values()) {
            if (domain.isPublic) {
                result.add(domain);
            }
        }
        return result;
    }

    /**
     * 获取所有域（包括非公开）
     */
    public List<ChatDomain> getAllDomains() {
        return new ArrayList<>(domains.values());
    }

    /**
     * 获取域信息列表（仅公开）
     */
    public List<DomainInfo> getDomainInfoList() {
        List<DomainInfo> result = new ArrayList<>();
        for (ChatDomain domain : domains.values()) {
            if (domain.isPublic) {
                result.add(toDomainInfo(domain));
            }
        }
        return result;
    }

    /**
     * 获取完整域信息列表（含非公开，含描述和创建者名）
     */
    public List<DomainInfo> getDomainInfoListFull() {
        List<DomainInfo> result = new ArrayList<>();
        for (ChatDomain domain : domains.values()) {
            result.add(toDomainInfo(domain));
        }
        return result;
    }

    private DomainInfo toDomainInfo(ChatDomain domain) {
        return new DomainInfo(
                domain.id, domain.name,
                domain.getPlayerCount(),
                domain.showPlayerCount, 0,
                domain.getDescription(),
                domain.getPlayerName(domain.creatorUuid));
    }

    /**
     * 从所有域中移除玩家
     */
    public void removePlayerFromAll(String playerUuid, String playerName) {
        Set<String> domainSet = playerDomain.remove(playerUuid);
        if (domainSet != null) {
            for (String domainId : domainSet) {
                ChatDomain domain = domains.get(domainId);
                if (domain != null) {
                    domain.removePlayer(playerUuid);
                    if (domain.getPlayerCount() == 0) {
                        domains.remove(domainId);
                    }
                }
            }
        }
    }

    /**
     * 获取总域数量
     */
    public int getDomainCount() {
        return domains.size();
    }

    /**
     * 获取总在线玩家数（在域中的）
     */
    public int getTotalPlayerCount() {
        return playerDomain.size();
    }

    // ========== 管理操作 ==========

    /**
     * 设置角色
     */
    public OperationResult setRole(String domainId, String operatorUuid, String targetUuid, String role) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return OperationResult.fail("域不存在");
        }

        String operatorRole = domain.getRole(operatorUuid);
        if (!"CREATOR".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            return OperationResult.fail("权限不足：只有 CREATOR 或 ADMIN 才能设置角色");
        }

        if (targetUuid.equals(domain.creatorUuid)) {
            return OperationResult.fail("无法修改域创建者的角色");
        }

        if (!domain.getPlayers().contains(targetUuid)) {
            return OperationResult.fail("目标玩家不在该域中");
        }

        domain.setRole(targetUuid, role);
        return OperationResult.success();
    }

    /**
     * 踢出玩家
     */
    public OperationResult kickPlayer(String domainId, String operatorUuid, String targetUuid) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return OperationResult.fail("域不存在");
        }

        String operatorRole = domain.getRole(operatorUuid);
        if (!"CREATOR".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            return OperationResult.fail("权限不足：只有 CREATOR 或 ADMIN 才能踢人");
        }

        if (targetUuid.equals(domain.creatorUuid)) {
            return OperationResult.fail("无法踢出域创建者");
        }

        if (!domain.getPlayers().contains(targetUuid)) {
            return OperationResult.fail("目标玩家不在该域中");
        }

        String targetName = domain.getPlayerName(targetUuid);
        leaveDomain(domainId, targetUuid, targetName);
        return OperationResult.success();
    }

    /**
     * 禁言玩家
     */
    public OperationResult mutePlayer(String domainId, String operatorUuid, String targetUuid, long durationSeconds) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return OperationResult.fail("域不存在");
        }

        String operatorRole = domain.getRole(operatorUuid);
        if (!"CREATOR".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            return OperationResult.fail("权限不足：只有 CREATOR 或 ADMIN 才能禁言");
        }

        if (targetUuid.equals(domain.creatorUuid)) {
            return OperationResult.fail("无法禁言域创建者");
        }

        if (!domain.getPlayers().contains(targetUuid)) {
            return OperationResult.fail("目标玩家不在该域中");
        }

        domain.mutePlayer(targetUuid, durationSeconds);
        return OperationResult.success();
    }

    /**
     * 解除禁言
     */
    public OperationResult unmutePlayer(String domainId, String operatorUuid, String targetUuid) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return OperationResult.fail("域不存在");
        }

        String operatorRole = domain.getRole(operatorUuid);
        if (!"CREATOR".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            return OperationResult.fail("权限不足：只有 CREATOR 或 ADMIN 才能解除禁言");
        }

        if (!domain.getPlayers().contains(targetUuid)) {
            return OperationResult.fail("目标玩家不在该域中");
        }

        domain.unmutePlayer(targetUuid);
        return OperationResult.success();
    }

    /**
     * 设置域描述
     */
    public OperationResult setDescription(String domainId, String playerUuid, String description) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return OperationResult.fail("域不存在");
        }

        String role = domain.getRole(playerUuid);
        if (!"CREATOR".equals(role) && !"ADMIN".equals(role)) {
            return OperationResult.fail("权限不足：只有 CREATOR 或 ADMIN 才能设置描述");
        }

        domain.setDescription(description != null ? description : "");
        return OperationResult.success();
    }

    // ========== 内部方法 ==========

    private String generateDomainId() {
        return String.format("%04d", ID_COUNTER.getAndIncrement());
    }

    /**
     * 设置域 ID 计数器（用于从持久化数据恢复）
     */
    public void setCounterValue(int value) {
        ID_COUNTER.set(value);
    }

    /**
     * 直接添加域（用于从持久化数据恢复）
     */
    public void addDomainDirect(ChatDomain domain) {
        domains.put(domain.id, domain);
    }

    /**
     * 直接添加玩家到域（用于从持久化数据恢复）
     */
    public void addPlayerToDomainDirect(String domainId, String playerUuid) {
        playerDomain.computeIfAbsent(playerUuid, k -> ConcurrentHashMap.newKeySet()).add(domainId);
    }

    // ========== 数据类 ==========

    /**
     * 聊天域
     */
    public static class ChatDomain {
        public final String id;
        public final String name;
        public final String creatorUuid;
        public final boolean isPublic;
        public final boolean showPlayerCount;
        public final long createdAt;

        private volatile String description = "";
        private final CopyOnWriteArrayList<String> players = new CopyOnWriteArrayList<>();
        private final Map<String, String> playerNames = new ConcurrentHashMap<>();
        private final Map<String, String> roles = new ConcurrentHashMap<>();
        private final Map<String, Long> mutedPlayers = new ConcurrentHashMap<>();
        private final List<HistoryMessage> messageHistory = new CopyOnWriteArrayList<>();

        ChatDomain(String id, String name, String creatorUuid, boolean isPublic, boolean showPlayerCount) {
            this.id = id;
            this.name = name;
            this.creatorUuid = creatorUuid;
            this.isPublic = isPublic;
            this.showPlayerCount = showPlayerCount;
            this.createdAt = System.currentTimeMillis();
        }

        // ---- 玩家管理 ----

        public void addPlayer(String uuid, String name) {
            if (!players.contains(uuid)) {
                players.add(uuid);
            }
            playerNames.put(uuid, name);
        }

        public void removePlayer(String uuid) {
            players.remove(uuid);
            playerNames.remove(uuid);
        }

        public int getPlayerCount() {
            return players.size();
        }

        public List<String> getPlayers() {
            return new ArrayList<>(players);
        }

        public String getPlayerName(String uuid) {
            return playerNames.getOrDefault(uuid, "未知");
        }

        public List<String> getPlayerNameList() {
            List<String> names = new ArrayList<>();
            for (String uuid : players) {
                names.add(playerNames.getOrDefault(uuid, uuid));
            }
            return names;
        }

        // ---- 消息历史 ----

        /**
         * 添加消息到历史记录（最多保留 50 条）
         */
        public void addMessage(String msgId, String senderUuid, String senderName, String message, long timestamp) {
            messageHistory.add(new HistoryMessage(msgId, senderUuid, senderName, message, timestamp));
            // 超过 50 条，移除最旧的
            while (messageHistory.size() > 50) {
                messageHistory.remove(0);
            }
        }

        /**
         * 获取最近 count 条消息
         */
        public List<HistoryMessage> getRecentMessages(int count) {
            int size = messageHistory.size();
            if (size <= count) {
                return new ArrayList<>(messageHistory);
            }
            return new ArrayList<>(messageHistory.subList(size - count, size));
        }

        /**
         * 获取所有消息历史
         */
        public List<HistoryMessage> getAllMessages() {
            return new ArrayList<>(messageHistory);
        }

        // ---- 角色管理 ----

        /**
         * 获取玩家角色，默认 "MEMBER"
         */
        public String getRole(String uuid) {
            return roles.getOrDefault(uuid, "MEMBER");
        }

        /**
         * 设置玩家角色
         */
        public void setRole(String uuid, String role) {
            roles.put(uuid, role);
        }

        /**
         * 获取所有角色映射
         */
        public Map<String, String> getRoles() {
            return new HashMap<>(roles);
        }

        // ---- 禁言管理 ----

        /**
         * 禁言玩家
         */
        public void mutePlayer(String uuid, long durationSeconds) {
            mutedPlayers.put(uuid, System.currentTimeMillis() + durationSeconds * 1000);
        }

        /**
         * 解除禁言
         */
        public void unmutePlayer(String uuid) {
            mutedPlayers.remove(uuid);
        }

        /**
         * 检查玩家是否被禁言（到期自动清除）
         */
        public boolean isMuted(String uuid) {
            Long expiry = mutedPlayers.get(uuid);
            if (expiry == null) return false;
            if (System.currentTimeMillis() > expiry) {
                mutedPlayers.remove(uuid);
                return false;
            }
            return true;
        }

        /**
         * 获取禁言列表
         */
        public Map<String, Long> getMutedPlayers() {
            // 清理过期的
            long now = System.currentTimeMillis();
            mutedPlayers.entrySet().removeIf(e -> e.getValue() <= now);
            return new HashMap<>(mutedPlayers);
        }

        // ---- 描述管理 ----

        public String getDescription() {
            return description;
        }

        public void setDescription(String desc) {
            this.description = desc != null ? desc : "";
        }
    }

    /**
     * 历史消息
     */
    public static class HistoryMessage {
        public final String messageId;
        public final String senderUuid;
        public final String senderName;
        public final String message;
        public final long timestamp;

        public HistoryMessage(String messageId, String senderUuid, String senderName, String message, long timestamp) {
            this.messageId = messageId;
            this.senderUuid = senderUuid;
            this.senderName = senderName;
            this.message = message;
            this.timestamp = timestamp;
        }
    }

    /**
     * 域信息（用于列表展示）
     */
    public static class DomainInfo {
        public final String id;
        public final String name;
        public final int playerCount;
        public final boolean showPlayerCount;
        public final int latencyMs;
        public final String description;
        public final String creatorName;

        public DomainInfo(String id, String name, int playerCount, boolean showPlayerCount, int latencyMs,
                          String description, String creatorName) {
            this.id = id;
            this.name = name;
            this.playerCount = playerCount;
            this.showPlayerCount = showPlayerCount;
            this.latencyMs = latencyMs;
            this.description = description;
            this.creatorName = creatorName;
        }
    }

    /**
     * 加入结果
     */
    public static class JoinResult {
        public final boolean success;
        public final ChatDomain domain;
        public final String error;

        private JoinResult(boolean success, ChatDomain domain, String error) {
            this.success = success;
            this.domain = domain;
            this.error = error;
        }

        static JoinResult success(ChatDomain domain) { return new JoinResult(true, domain, null); }
        static JoinResult fail(String error) { return new JoinResult(false, null, error); }
    }

    /**
     * 离开结果
     */
    public static class LeaveResult {
        public final boolean success;
        public final ChatDomain domain;
        public final String error;

        private LeaveResult(boolean success, ChatDomain domain, String error) {
            this.success = success;
            this.domain = domain;
            this.error = error;
        }

        static LeaveResult success(ChatDomain domain) { return new LeaveResult(true, domain, null); }
        static LeaveResult fail(String error) { return new LeaveResult(false, null, error); }
    }

    /**
     * 操作结果（用于管理操作）
     */
    public static class OperationResult {
        public final boolean success;
        public final String error;

        private OperationResult(boolean success, String error) {
            this.success = success;
            this.error = error;
        }

        static OperationResult success() { return new OperationResult(true, null); }
        static OperationResult fail(String error) { return new OperationResult(false, error); }
    }
}