# ChatLink Server

ChatLink 聊天服务器 — 为 ChatLink Minecraft 客户端 Mod 提供聊天域管理和消息转发服务。

基于原生 Java TCP Socket，无外部框架依赖，轻量级运行，支持 Windows 和 Linux。

## 使用说明

### 快速开始

- Java 21+

1. 下载 [最新版本](https://github.com/AlsoLate/chatlink-server/releases/latest) 的 `chatlink-server-*.jar`
2. 运行：

```bash
java -jar chatlink-server-1.0.0.jar --port 25565
```

Windows 用户可直接双击 `start.bat`。

### 命令行参数

| 参数 | 说明 | 默认值 |
|------|------|--------|
| `--port <端口>` | 监听端口 | `25565` |

### 控制台指令

| 指令 | 说明 |
|------|------|
| `help` | 显示帮助 |
| `list` | 列出在线玩家 |
| `domains` | 列出所有公开域 |
| `kick <玩家名>` | 踢出指定玩家 |
| `status` | 查看服务器状态 |
| `stop` / `exit` / `quit` | 停止服务器 |

## 功能特性

- **聊天域管理** — 创建、加入、离开、删除聊天域，支持公开/私密设置
- **消息转发** — 域内广播，不经过 Minecraft 服务器
- **用户认证** — 基于 Minecraft UUID + 玩家名
- **心跳保活** — 30 秒心跳间隔，90 秒超时检测
- **控制台管理** — 查看在线玩家、域列表、踢出玩家等
- **自动清理** — 域中无玩家时自动删除，玩家断开时自动离开域

## 架构概览

基于原生 Java TCP Socket，共 4 个核心类，无外部框架依赖。

| 类 | 职责 |
|----|------|
| `ChatLinkServer` | 主入口，管理 ServerSocket、会话列表、Accept/Timeout/Console 线程 |
| `ClientSession` | 每个客户端连接对应一个实例，读线程、认证状态、心跳超时检测 |
| `DomainManager` | 聊天域的创建/删除/加入/离开，玩家-域映射管理 |
| `MessageProtocol` | JSON 消息的类型常量、解析、构建（基于 Gson） |

### 后台线程

- **Accept 线程** — 持续接受新连接
- **TimeoutCheck 线程** — 每 30s 检测心跳超时（90s 超时）
- **Console 线程** — 读取服务器控制台指令

## 通信协议

客户端与服务器通过 TCP 长连接通信，消息格式为 JSON（以 `\n` 分隔）。

### 消息格式

```json
{"type": "<类型>", "data": { ... }}
```

响应格式：

```json
{"type": "<类型>", "status": "ok|error", "data": { ... }, "error": "错误信息"}
```

### 消息类型

| 类型 | 方向 | 说明 |
|------|------|------|
| `auth` | 客户端→服务端 | 认证（UUID + 用户名），认证后分配 8 位 session_id |
| `heartbeat` | 双向 | 心跳（30s 间隔），服务端返回 server_time |
| `list_domains` | 客户端→服务端 | 查询公开域列表 |
| `create_domain` | 客户端→服务端 | 创建域（自动加入），域 ID 为 4 位数字 |
| `join_domain` | 客户端→服务端 | 加入域，自动离开旧域 |
| `leave_domain` | 客户端→服务端 | 离开域 |
| `chat_message` | 双向 | 域内聊天消息广播 |
| `delete_domain` | 客户端→服务端 | 删除域（仅创建者可删），广播系统消息 |
| `player_joined` | 服务端推送 | 玩家加入域通知 |
| `player_left` | 服务端推送 | 玩家离开域通知 |

### 心跳机制

- 任何消息到达都会刷新心跳时间
- 后台线程每 30s 检查一次
- 超过 **90s** 无心跳则断开连接
- 域中无玩家时自动删除
- 玩家断开时自动离开当前域

详细 JSON 格式见客户端项目的 [protocol-spec.md](https://github.com/AlsoLate/chatlink/blob/main/docs/protocol-spec.md)。

## 构建

```bash
git clone https://github.com/AlsoLate/chatlink-server.git
cd chatlink-server
./gradlew build
```

编译产物：
- `build/libs/chatlink-server-1.0.0.jar`（fat jar，含所有依赖）
- `build/distributions/chatlink-server-1.0.0.tar` / `.zip`（分发包）

## 反馈

QQ 群：**950162690**

## 许可证

MIT License

## 作者

星渡