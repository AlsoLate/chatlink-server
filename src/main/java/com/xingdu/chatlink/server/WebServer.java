package com.xingdu.chatlink.server;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.logging.Logger;

/**
 * ChatLink Web 仪表盘服务器
 * 使用 JDK 内置 HttpServer 提供 HTTP API 和 HTML 仪表盘
 *
 * @author 星渡
 */
public class WebServer {

    private static final Logger LOGGER = Logger.getLogger("WebServer");
    private static final Gson GSON = new Gson();

    private final ChatLinkServer server;
    private final int port;
    private HttpServer httpServer;

    public WebServer(ChatLinkServer server, int port) {
        this.server = server;
        this.port = port;
    }

    public void start() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress(port), 0);
        httpServer.createContext("/", new DashboardHandler());
        httpServer.createContext("/api/status", new StatusHandler());
        httpServer.createContext("/api/domains", new DomainsHandler());
        httpServer.createContext("/api/players", new PlayersHandler());
        httpServer.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        httpServer.start();
        ChatLinkServer.logInfo("Web 仪表盘已启动: http://localhost:%d", port);
    }

    public void stop() {
        if (httpServer != null) {
            httpServer.stop(1);
        }
    }

    // ========== 路由处理 ==========

    private class DashboardHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String html = buildDashboardHtml();
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private class StatusHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonObject status = new JsonObject();
            status.addProperty("server_name", "ChatLink Server");
            status.addProperty("version", ChatLinkServer.VERSION);
            status.addProperty("online_players", server.getSessions().size());
            status.addProperty("domain_count", server.getDomainManager().getDomainCount());
            status.addProperty("players_in_domains", server.getDomainManager().getTotalPlayerCount());
            sendJson(exchange, status);
        }
    }

    private class DomainsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonObject result = new JsonObject();
            JsonArray arr = new JsonArray();
            for (DomainManager.ChatDomain domain : server.getDomainManager().getAllDomains()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", domain.id);
                obj.addProperty("name", domain.name);
                obj.addProperty("creator_name", domain.getPlayerName(domain.creatorUuid));
                obj.addProperty("is_public", domain.isPublic);
                obj.addProperty("player_count", domain.getPlayerCount());
                obj.addProperty("description", domain.getDescription());
                obj.addProperty("created_at", domain.createdAt);

                JsonArray playersArr = new JsonArray();
                for (String name : domain.getPlayerNameList()) {
                    playersArr.add(name);
                }
                obj.add("players", playersArr);
                arr.add(obj);
            }
            result.add("domains", arr);
            sendJson(exchange, result);
        }
    }

    private class PlayersHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonObject result = new JsonObject();
            JsonArray arr = new JsonArray();
            for (ClientSession session : server.getSessions()) {
                if (session.isAuthenticated()) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("session_id", session.getSessionId());
                    obj.addProperty("player_name", session.getPlayerName());
                    obj.addProperty("player_uuid", session.getPlayerUuid());

                    JsonArray domainsArr = new JsonArray();
                    java.util.Set<String> domainIds = server.getDomainManager()
                            .getPlayerDomains(session.getPlayerUuid());
                    for (String domainId : domainIds) {
                        DomainManager.ChatDomain domain = server.getDomainManager().getDomain(domainId);
                        if (domain != null) {
                            domainsArr.add(domain.name);
                        }
                    }
                    obj.add("domains", domainsArr);
                    arr.add(obj);
                }
            }
            result.add("players", arr);
            sendJson(exchange, result);
        }
    }

    private void sendJson(HttpExchange exchange, JsonObject json) throws IOException {
        byte[] bytes = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    // ========== HTML 仪表盘 ==========

    private String buildDashboardHtml() {
        int onlinePlayers = server.getSessions().size();
        int domainCount = server.getDomainManager().getDomainCount();
        int playersInDomains = server.getDomainManager().getTotalPlayerCount();

        StringBuilder domainsHtml = new StringBuilder();
        for (DomainManager.ChatDomain domain : server.getDomainManager().getAllDomains()) {
            domainsHtml.append("<tr>")
                .append("<td>").append(escapeHtml(domain.id)).append("</td>")
                .append("<td>").append(escapeHtml(domain.name)).append("</td>")
                .append("<td>").append(escapeHtml(domain.getPlayerName(domain.creatorUuid))).append("</td>")
                .append("<td>").append(domain.isPublic ? "\u516c\u5f00" : "\u79c1\u6709").append("</td>")
                .append("<td>").append(domain.getPlayerCount()).append("</td>")
                .append("<td>").append(escapeHtml(domain.getDescription())).append("</td>")
                .append("</tr>");
        }

        StringBuilder playersHtml = new StringBuilder();
        for (ClientSession session : server.getSessions()) {
            if (session.isAuthenticated()) {
                playersHtml.append("<tr>")
                    .append("<td>").append(escapeHtml(session.getPlayerName())).append("</td>")
                    .append("<td>").append(escapeHtml(session.getPlayerUuid())).append("</td>")
                    .append("<td>").append(escapeHtml(session.getSessionId())).append("</td>");
                java.util.Set<String> domainIds = server.getDomainManager()
                        .getPlayerDomains(session.getPlayerUuid());
                StringBuilder domainNames = new StringBuilder();
                for (String domainId : domainIds) {
                    DomainManager.ChatDomain d = server.getDomainManager().getDomain(domainId);
                    if (d != null) {
                        if (domainNames.length() > 0) domainNames.append(", ");
                        domainNames.append(d.name);
                    }
                }
                playersHtml.append("<td>").append(escapeHtml(domainNames.toString())).append("</td>")
                    .append("</tr>");
            }
        }

        String domainsSection = domainsHtml.length() > 0
                ? "<table><thead><tr><th>ID</th><th>\u540d\u79f0</th><th>\u521b\u5efa\u8005</th><th>\u53ef\u89c1\u6027</th><th>\u73a9\u5bb6\u6570</th><th>\u63cf\u8ff0</th></tr></thead><tbody>" + domainsHtml + "</tbody></table>"
                : "<div class='empty-msg'>\u6682\u65e0\u57df</div>";

        String playersSection = playersHtml.length() > 0
                ? "<table><thead><tr><th>\u73a9\u5bb6\u540d</th><th>UUID</th><th>\u4f1a\u8bddID</th><th>\u6240\u5728\u57df</th></tr></thead><tbody>" + playersHtml + "</tbody></table>"
                : "<div class='empty-msg'>\u6682\u65e0\u5728\u7ebf\u73a9\u5bb6</div>";

        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>\n");
        html.append("<html lang=\"zh-CN\">\n");
        html.append("<head>\n");
        html.append("<meta charset=\"UTF-8\">\n");
        html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n");
        html.append("<title>ChatLink \u670d\u52a1\u5668\u4eea\u8868\u76d8</title>\n");
        html.append("<meta http-equiv=\"refresh\" content=\"10\">\n");
        html.append("<style>\n");
        html.append("* { margin: 0; padding: 0; box-sizing: border-box; }\n");
        html.append("body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', 'Microsoft YaHei', sans-serif; background: #1a1a2e; color: #e0e0e0; min-height: 100vh; padding: 20px; }\n");
        html.append(".container { max-width: 1200px; margin: 0 auto; }\n");
        html.append(".header { text-align: center; padding: 30px 0; border-bottom: 1px solid #16213e; margin-bottom: 30px; }\n");
        html.append(".header h1 { font-size: 2.5em; color: #e94560; margin-bottom: 5px; }\n");
        html.append(".header .version { color: #888; font-size: 0.9em; }\n");
        html.append(".cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); gap: 20px; margin-bottom: 30px; }\n");
        html.append(".card { background: #16213e; border-radius: 12px; padding: 25px; text-align: center; border: 1px solid #0f3460; }\n");
        html.append(".card .value { font-size: 2.5em; font-weight: bold; color: #e94560; }\n");
        html.append(".card .label { color: #888; margin-top: 8px; font-size: 0.95em; }\n");
        html.append(".section { background: #16213e; border-radius: 12px; padding: 25px; margin-bottom: 25px; border: 1px solid #0f3460; }\n");
        html.append(".section h2 { color: #e94560; margin-bottom: 15px; font-size: 1.3em; }\n");
        html.append("table { width: 100%; border-collapse: collapse; }\n");
        html.append("th { text-align: left; padding: 10px 12px; border-bottom: 2px solid #0f3460; color: #e94560; font-size: 0.9em; text-transform: uppercase; letter-spacing: 0.5px; }\n");
        html.append("td { padding: 10px 12px; border-bottom: 1px solid #0f3460; font-size: 0.9em; }\n");
        html.append("tr:hover { background: rgba(233, 69, 96, 0.05); }\n");
        html.append(".footer { text-align: center; padding: 20px; color: #555; font-size: 0.85em; }\n");
        html.append(".empty-msg { text-align: center; padding: 20px; color: #666; font-style: italic; }\n");
        html.append("</style>\n");
        html.append("</head>\n");
        html.append("<body>\n");
        html.append("<div class=\"container\">\n");
        html.append("<div class=\"header\">\n");
        html.append("<h1>ChatLink</h1>\n");
        html.append("<div class=\"version\">\u7248\u672c ").append(ChatLinkServer.VERSION).append("</div>\n");
        html.append("</div>\n");
        html.append("<div class=\"cards\">\n");
        html.append("<div class=\"card\">\n");
        html.append("<div class=\"value\">").append(onlinePlayers).append("</div>\n");
        html.append("<div class=\"label\">\u5728\u7ebf\u73a9\u5bb6</div>\n");
        html.append("</div>\n");
        html.append("<div class=\"card\">\n");
        html.append("<div class=\"value\">").append(domainCount).append("</div>\n");
        html.append("<div class=\"label\">\u57df\u6570\u91cf</div>\n");
        html.append("</div>\n");
        html.append("<div class=\"card\">\n");
        html.append("<div class=\"value\">").append(playersInDomains).append("</div>\n");
        html.append("<div class=\"label\">\u57df\u4e2d\u73a9\u5bb6</div>\n");
        html.append("</div>\n");
        html.append("</div>\n");
        html.append("<div class=\"section\">\n");
        html.append("<h2>\u57df\u5217\u8868</h2>\n");
        html.append(domainsSection).append("\n");
        html.append("</div>\n");
        html.append("<div class=\"section\">\n");
        html.append("<h2>\u5728\u7ebf\u73a9\u5bb6</h2>\n");
        html.append(playersSection).append("\n");
        html.append("</div>\n");
        html.append("<div class=\"footer\">\n");
        html.append("ChatLink Server &copy; \u661f\u6e21 | \u6bcf 10 \u79d2\u81ea\u52a8\u5237\u65b0\n");
        html.append("</div>\n");
        html.append("</div>\n");
        html.append("</body>\n");
        html.append("</html>");
        return html.toString();
    }

    private static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;")
                   .replace("'", "&#39;");
    }
}