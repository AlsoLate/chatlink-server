package com.xingdu.chatlink.server;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ChatLink 域管理器
 * 负责聊天域的创建、删除、加入、离开，以及消息广播
 *
 * @author 星渡
 */
public class DomainManager {

    /** 域 ID 计数器 */
    private static final AtomicInteger ID_COUNTER = new AtomicInteger(1);

    /** 所有域 */
    private final Map<String, ChatDomain> domains = new ConcurrentHashMap<>();

    /** 玩家当前所在的域 */
    private final Map<String, String> playerDomain = new ConcurrentHashMap<>();

    // ========== 域操作 ==========

    /**
     * 创建新域
     */
    public ChatDomain createDomain(String name, String creatorUuid, boolean isPublic, boolean showPlayerCount) {
        String id = generateDomainId();
        ChatDomain domain = new ChatDomain(id, name, creatorUuid, isPublic, showPlayerCount);
        domains.put(id, domain);
        return domain;
    }

    /**
     * 删除域
     */
    public boolean removeDomain(String domainId) {
        ChatDomain domain = domains.remove(domainId);
        if (domain != null) {
            // 移除所有玩家
            for (String playerUuid : new ArrayList<>(domain.getPlayers())) {
                playerDomain.remove(playerUuid);
            }
            return true;
        }
        return false;
    }

    /**
     * 玩家加入域
     */
    public JoinResult joinDomain(String domainId, String playerUuid, String playerName) {
        ChatDomain domain = domains.get(domainId);
        if (domain == null) {
            return JoinResult.fail("域不存在");
        }

        // 检查是否已在其他域中
        String currentDomain = playerDomain.get(playerUuid);
        if (currentDomain != null && !currentDomain.equals(domainId)) {
            leaveDomain(currentDomain, playerUuid, playerName);
        }

        domain.addPlayer(playerUuid, playerName);
        playerDomain.put(playerUuid, domainId);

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
        playerDomain.remove(playerUuid);

        // 如果域为空，自动删除
        if (domain.getPlayerCount() == 0) {
            domains.remove(domainId);
        }

        return LeaveResult.success(domain);
    }

    /**
     * 玩家离开当前域
     */
    public LeaveResult leaveCurrentDomain(String playerUuid, String playerName) {
        String domainId = playerDomain.get(playerUuid);
        if (domainId == null) {
            return LeaveResult.fail("未加入任何域");
        }
        return leaveDomain(domainId, playerUuid, playerName);
    }

    /**
     * 获取玩家当前域 ID
     */
    public String getPlayerDomainId(String playerUuid) {
        return playerDomain.get(playerUuid);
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
     * 获取域信息列表
     */
    public List<DomainInfo> getDomainInfoList() {
        List<DomainInfo> result = new ArrayList<>();
        for (ChatDomain domain : domains.values()) {
            if (domain.isPublic) {
                result.add(new DomainInfo(
                        domain.id, domain.name,
                        domain.getPlayerCount(),
                        domain.showPlayerCount, 0));
            }
        }
        return result;
    }

    /**
     * 从所有域中移除玩家
     */
    public void removePlayerFromAll(String playerUuid, String playerName) {
        String domainId = playerDomain.remove(playerUuid);
        if (domainId != null) {
            ChatDomain domain = domains.get(domainId);
            if (domain != null) {
                domain.removePlayer(playerUuid);
                if (domain.getPlayerCount() == 0) {
                    domains.remove(domainId);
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

    // ========== 内部方法 ==========

    private String generateDomainId() {
        return String.format("%04d", ID_COUNTER.getAndIncrement());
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

        private final CopyOnWriteArrayList<String> players = new CopyOnWriteArrayList<>();
        private final Map<String, String> playerNames = new ConcurrentHashMap<>();

        ChatDomain(String id, String name, String creatorUuid, boolean isPublic, boolean showPlayerCount) {
            this.id = id;
            this.name = name;
            this.creatorUuid = creatorUuid;
            this.isPublic = isPublic;
            this.showPlayerCount = showPlayerCount;
            this.createdAt = System.currentTimeMillis();
        }

        public void addPlayer(String uuid, String name) {
            players.add(uuid);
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

        public DomainInfo(String id, String name, int playerCount, boolean showPlayerCount, int latencyMs) {
            this.id = id;
            this.name = name;
            this.playerCount = playerCount;
            this.showPlayerCount = showPlayerCount;
            this.latencyMs = latencyMs;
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
}