package org.kingsadev.twoclient.backend;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.bukkit.plugin.java.JavaPlugin;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public final class TwoClientBackend extends JavaPlugin {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern SERVER_ID = Pattern.compile("[0-9a-fA-F]{40}");
    private static final Pattern PROFILE_ID = Pattern.compile("[0-9a-fA-F]{32}");
    private static final Pattern TEXTURE_HASH = Pattern.compile("[0-9a-fA-F]{32,64}");
    private static final long SESSION_SECONDS = 2 * 60 * 60;
    private static final long MAX_BODY = 1_048_576;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final HttpClient mojang = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(8))
            .build();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, LoginWindow> loginWindows = new ConcurrentHashMap<>();
    private final Map<UUID, JsonObject> players = new HashMap<>();
    private final Object dataLock = new Object();
    private HttpServer server;
    private JsonObject catalog;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        for (String resource : new String[] {
                "cosmetics.json",
                "versions/metadata.json",
                "versions/arts.json"
        }) {
            if (!Files.exists(getDataFolder().toPath().resolve(resource))) {
                saveResource(resource, false);
            }
        }
        loadData();
        try {
            startApi();
        } catch (Exception exception) {
            getLogger().severe("Could not start the TwoClient API: " + exception.getMessage());
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (server != null) {
            server.stop(1);
        }
    }

    private void startApi() throws Exception {
        String host = getConfig().getString("api.host", "127.0.0.1");
        int port = getConfig().getInt("api.port", 50073);
        InetAddress address = InetAddress.getByName(host);
        boolean tls = getConfig().getBoolean("api.tls.enabled", false);
        if (!address.isLoopbackAddress() && !tls) {
            throw new IllegalStateException("TLS is required when the API binds to a non-loopback address");
        }

        InetSocketAddress socketAddress = new InetSocketAddress(address, port);
        if (tls) {
            HttpsServer https = HttpsServer.create(socketAddress, 64);
            https.setHttpsConfigurator(new HttpsConfigurator(loadTlsContext()));
            server = https;
        } else {
            server = HttpServer.create(socketAddress, 64);
        }

        server.setExecutor(Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable, "twoclient-api");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", this::handle);
        server.start();
        getLogger().info("TwoClient API listening on " + host + ":" + port + (tls ? " (HTTPS)" : " (loopback only)"));
    }

    private SSLContext loadTlsContext() throws Exception {
        String passwordEnv = getConfig().getString("api.tls.password-env", "TWOCLIENT_API_KEYSTORE_PASSWORD");
        String password = System.getenv(passwordEnv);
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("Set environment variable " + passwordEnv + " for the TLS keystore password");
        }
        Path keystorePath = getDataFolder().toPath().resolve(
                getConfig().getString("api.tls.keystore", "api.p12"));
        if (!Files.isRegularFile(keystorePath)) {
            throw new IllegalStateException("TLS keystore not found: " + keystorePath);
        }
        KeyStore keystore = KeyStore.getInstance(getConfig().getString("api.tls.type", "PKCS12"));
        try (InputStream input = Files.newInputStream(keystorePath)) {
            keystore.load(input, password.toCharArray());
        }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keystore, password.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, new SecureRandom());
        return context;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if (method.equals("GET") && path.equals("/health")) {
                sendJson(exchange, 200, object("status", "ok"));
            } else if (method.equals("GET") && path.equals("/capabilities")) {
                sendJson(exchange, 200, object("websocket", false));
            } else if (method.equals("POST") && path.equals("/account/login")) {
                login(exchange);
            } else if (method.equals("POST") && path.equals("/account/refresh")) {
                refresh(exchange);
            } else if (method.equals("GET") && path.equals("/twoclient/versions/metadata.json")) {
                sendFile(exchange, "versions/metadata.json", "application/json; charset=utf-8");
            } else if (method.equals("GET") && path.equals("/twoclient/versions/arts.json")) {
                sendFile(exchange, "versions/arts.json", "application/json; charset=utf-8");
            } else if (path.equals("/cosmetics/player")) {
                cosmetics(exchange);
            } else if (path.equals("/outfits")) {
                outfits(exchange);
            } else if (path.startsWith("/outfits/")) {
                outfit(exchange, path.substring("/outfits/".length()));
            } else if (path.equals("/skins")) {
                skins(exchange);
            } else if (path.startsWith("/skins/")) {
                skin(exchange, path.substring("/skins/".length()));
            } else if (path.startsWith("/asset/") && method.equals("GET")) {
                asset(exchange, path.substring("/asset/".length()));
            } else if (path.equals("/cosmetics/search") && method.equals("GET")) {
                search(exchange);
            } else if (path.equals("/cosmetics/suggest") && method.equals("GET")) {
                suggest(exchange);
            } else if (path.equals("/bundles/search") && method.equals("GET")) {
                sendJson(exchange, 200, object("bundles", catalog.getAsJsonArray("bundles")));
            } else if (path.startsWith("/cosmetics/view/") && method.equals("GET")) {
                storeView(exchange, path.substring("/cosmetics/view/".length()));
            } else if (path.equals("/colors/player")) {
                colors(exchange);
            } else {
                sendError(exchange, 404, "not_found");
            }
        } catch (ApiError error) {
            sendError(exchange, error.status, error.getMessage());
        } catch (Exception exception) {
            getLogger().warning("API request failed: " + exception.getMessage());
            sendError(exchange, 500, "internal_error");
        } finally {
            exchange.close();
        }
    }

    private void login(HttpExchange exchange) throws Exception {
        Map<String, String> query = query(exchange);
        String username = query.get("username");
        String serverId = query.get("server_id");
        if (username == null || username.length() > 16 || serverId == null || !SERVER_ID.matcher(serverId).matches()) {
            throw new ApiError(400, "invalid_login");
        }
        if (!allowLogin(exchange.getRemoteAddress().getAddress().getHostAddress())) {
            exchange.getResponseHeaders().set("Retry-After", "60");
            throw new ApiError(429, "rate_limited");
        }

        String url = "https://sessionserver.mojang.com/session/minecraft/hasJoined?username="
                + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&serverId=" + URLEncoder.encode(serverId, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = mojang.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 204) {
            throw new ApiError(401, "invalid_minecraft_session");
        }
        if (response.statusCode() != 200) {
            throw new ApiError(503, "minecraft_session_service_unavailable");
        }
        JsonObject profile = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!profile.has("name") || !profile.get("name").getAsString().equalsIgnoreCase(username)) {
            throw new ApiError(401, "invalid_minecraft_session");
        }
        String rawUuid = profile.get("id").getAsString();
        if (!PROFILE_ID.matcher(rawUuid).matches()) {
            throw new ApiError(503, "invalid_minecraft_profile_response");
        }
        UUID accountId = UUID.fromString(rawUuid.replaceFirst(
                "([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})",
                "$1-$2-$3-$4-$5"));
        String token = newToken();
        Session session = new Session(accountId, Instant.now().plusSeconds(SESSION_SECONDS));
        session.token = token;
        sessions.entrySet().removeIf(entry -> entry.getValue().expiresAt.isBefore(Instant.now()));
        sessions.put(token, session);
        sendJson(exchange, 200, object("token", token));
    }

    private void refresh(HttpExchange exchange) throws IOException {
        Session session = requireSession(exchange);
        if (!sessions.remove(session.token, session)) {
            throw new ApiError(401, "unauthorized");
        }
        String token = newToken();
        Session refreshed = new Session(session.accountId, Instant.now().plusSeconds(SESSION_SECONDS));
        refreshed.token = token;
        sessions.put(token, refreshed);
        sendJson(exchange, 200, object("token", token));
    }

    private void cosmetics(HttpExchange exchange) throws IOException {
        Session session = requireSession(exchange);
        synchronized (dataLock) {
            JsonObject player = player(session.accountId);
            if (exchange.getRequestMethod().equals("GET")) {
                JsonObject response = new JsonObject();
                response.add("cosmetics", catalog.getAsJsonArray("cosmetics"));
                response.add("emotes", catalog.getAsJsonArray("emotes"));
                response.add("equipped", player.getAsJsonObject("equipped"));
                response.add("particle_color", JsonNull.INSTANCE);
                response.add("expiring", new JsonObject());
                sendJson(exchange, 200, response);
            } else if (exchange.getRequestMethod().equals("PUT")) {
                JsonObject body = readJson(exchange);
                if (!body.has("equipped") || !body.get("equipped").isJsonObject()) {
                    throw new ApiError(400, "invalid_equipped");
                }
                JsonObject proposed = body.getAsJsonObject("equipped");
                for (Map.Entry<String, JsonElement> entry : proposed.entrySet()) {
                    String slot = entry.getKey();
                    if (!slot.matches("[a-z_]+")) {
                        throw new ApiError(400, "invalid_slot");
                    }
                    if (!entry.getValue().isJsonNull() && !knownVariant(entry.getValue().getAsInt())) {
                        throw new ApiError(403, "cosmetic_not_in_catalog");
                    }
                }
                JsonObject equipped = player.getAsJsonObject("equipped");
                for (Map.Entry<String, JsonElement> entry : proposed.entrySet()) {
                    if (entry.getValue().isJsonNull()) {
                        equipped.remove(entry.getKey());
                    } else {
                        equipped.add(entry.getKey(), entry.getValue());
                    }
                }
                saveData();
                sendJson(exchange, 200, object("ok", true));
            } else {
                throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void search(HttpExchange exchange) throws IOException {
        JsonArray store = catalog.has("store") ? catalog.getAsJsonArray("store") : new JsonArray();
        String type = query(exchange).get("types");
        JsonArray results = new JsonArray();
        for (JsonElement element : store) {
            JsonObject item = element.getAsJsonObject();
            if (type == null || (item.has("type") && type.equals(item.get("type").getAsString()))) {
                results.add(item);
            }
        }
        sendJson(exchange, 200, object("results", results));
    }

    private void suggest(HttpExchange exchange) throws IOException {
        String text = query(exchange).getOrDefault("text", "").trim().toLowerCase();
        JsonArray results = new JsonArray();
        JsonArray store = catalog.has("store") ? catalog.getAsJsonArray("store") : new JsonArray();
        if (!text.isEmpty()) {
            for (JsonElement element : store) {
                JsonObject item = element.getAsJsonObject();
                if (item.has("name") && item.get("name").getAsString().toLowerCase().contains(text)) {
                    JsonObject suggestion = new JsonObject();
                    copy(item, suggestion, "id", "name", "type", "cover_asset_id");
                    results.add(suggestion);
                    if (results.size() == 5) {
                        break;
                    }
                }
            }
        }
        sendJson(exchange, 200, object("cosmetics", results));
    }

    private void storeView(HttpExchange exchange, String rawId) throws IOException {
        int id = parseId(rawId);
        JsonArray store = catalog.has("store") ? catalog.getAsJsonArray("store") : new JsonArray();
        for (JsonElement element : store) {
            JsonObject item = element.getAsJsonObject();
            if (item.has("id") && item.get("id").getAsInt() == id) {
                sendJson(exchange, 200, item);
                return;
            }
        }
        throw new ApiError(404, "cosmetic_not_found");
    }

    private void outfits(HttpExchange exchange) throws IOException {
        Session session = requireSession(exchange);
        synchronized (dataLock) {
            JsonObject player = player(session.accountId);
            JsonArray outfits = player.getAsJsonArray("outfits");
            switch (exchange.getRequestMethod()) {
                case "GET" -> sendJson(exchange, 200, object("outfits", outfits,
                        "active_outfit_id", player.get("active_outfit_id"), "limit", 20));
                case "POST" -> {
                    JsonObject body = readJson(exchange);
                    JsonObject outfit = new JsonObject();
                    outfit.addProperty("id", nextId(outfits));
                    outfit.addProperty("name", body.has("name") ? body.get("name").getAsString() : "Outfit");
                    outfit.addProperty("favorite", false);
                    copy(body, outfit, "skin_id", "mojang_cape_id", "particle_color");
                    outfit.addProperty("blank", true);
                    outfit.add("equipped", new JsonObject());
                    outfit.addProperty("created_at", Instant.now().toString());
                    outfit.addProperty("updated_at", Instant.now().toString());
                    outfits.add(outfit);
                    saveData();
                    sendJson(exchange, 200, outfit);
                }
                default -> throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void outfit(HttpExchange exchange, String suffix) throws IOException {
        Session session = requireSession(exchange);
        String[] parts = suffix.split("/");
        int id = parseId(parts[0]);
        synchronized (dataLock) {
            JsonObject player = player(session.accountId);
            JsonArray outfits = player.getAsJsonArray("outfits");
            JsonObject found = findById(outfits, id);
            if (found == null) {
                throw new ApiError(404, "outfit_not_found");
            }
            if (parts.length == 2 && parts[1].equals("apply") && exchange.getRequestMethod().equals("POST")) {
                JsonObject equipped = found.has("equipped") ? found.getAsJsonObject("equipped") : new JsonObject();
                player.add("equipped", equipped.deepCopy());
                player.addProperty("active_outfit_id", id);
                JsonObject skin = found.has("skin_id") && !found.get("skin_id").isJsonNull()
                        ? findById(player.getAsJsonArray("skins"), found.get("skin_id").getAsInt())
                        : null;
                saveData();
                JsonObject response = new JsonObject();
                response.add("outfit", found);
                response.add("skin", skin == null ? JsonNull.INSTANCE : skin);
                response.addProperty("adopted", false);
                sendJson(exchange, 200, response);
            } else if (parts.length == 1 && exchange.getRequestMethod().equals("PATCH")) {
                JsonObject changes = readJson(exchange);
                copy(changes, found, "name", "favorite", "skin_id", "mojang_cape_id", "particle_color", "blank", "equipped");
                found.addProperty("updated_at", Instant.now().toString());
                saveData();
                sendJson(exchange, 200, found);
            } else if (parts.length == 1 && exchange.getRequestMethod().equals("DELETE")) {
                outfits.remove(found);
                saveData();
                sendJson(exchange, 200, object("ok", true));
            } else {
                throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void skins(HttpExchange exchange) throws IOException {
        Session session = requireSession(exchange);
        synchronized (dataLock) {
            JsonArray skins = player(session.accountId).getAsJsonArray("skins");
            switch (exchange.getRequestMethod()) {
                case "GET" -> sendJson(exchange, 200, object("skins", skins, "limit", 20));
                case "POST" -> {
                    JsonObject body = readJson(exchange);
                    String hash = body.has("texture_hash") ? body.get("texture_hash").getAsString() : "";
                    if (!TEXTURE_HASH.matcher(hash).matches()) {
                        throw new ApiError(400, "invalid_texture_hash");
                    }
                    String model = body.has("model") ? body.get("model").getAsString() : "classic";
                    if (!model.equals("classic") && !model.equals("slim")) {
                        throw new ApiError(400, "invalid_skin_model");
                    }
                    JsonObject skin = new JsonObject();
                    skin.addProperty("id", nextId(skins));
                    skin.addProperty("name", body.has("name") && !body.get("name").isJsonNull()
                            ? body.get("name").getAsString() : "Skin");
                    skin.addProperty("model", model);
                    skin.addProperty("url", "https://textures.minecraft.net/texture/" + hash);
                    skin.addProperty("hash", hash);
                    skin.addProperty("favorite", false);
                    skin.addProperty("created_at", Instant.now().toString());
                    skins.add(skin);
                    saveData();
                    sendJson(exchange, 200, skin);
                }
                default -> throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void skin(HttpExchange exchange, String rawId) throws IOException {
        Session session = requireSession(exchange);
        int id = parseId(rawId);
        synchronized (dataLock) {
            JsonArray skins = player(session.accountId).getAsJsonArray("skins");
            JsonObject found = findById(skins, id);
            if (found == null) {
                throw new ApiError(404, "skin_not_found");
            }
            if (exchange.getRequestMethod().equals("PATCH")) {
                JsonObject changes = readJson(exchange);
                copy(changes, found, "name", "favorite");
                saveData();
                sendJson(exchange, 200, found);
            } else if (exchange.getRequestMethod().equals("DELETE")) {
                skins.remove(found);
                saveData();
                sendJson(exchange, 200, object("ok", true));
            } else {
                throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void colors(HttpExchange exchange) throws IOException {
        Session session = requireSession(exchange);
        synchronized (dataLock) {
            JsonObject player = player(session.accountId);
            if (exchange.getRequestMethod().equals("GET")) {
                sendJson(exchange, 200, object("saved_colors", player.getAsJsonObject("saved_colors"),
                        "saved_colors_active", player.getAsJsonArray("saved_colors_active")));
            } else if (exchange.getRequestMethod().equals("PUT")) {
                JsonObject body = readJson(exchange);
                if (!body.has("cosmetic_id") || !body.has("active") || !body.has("colors")) {
                    throw new ApiError(400, "invalid_color_update");
                }
                String id = Integer.toString(body.get("cosmetic_id").getAsInt());
                JsonObject saved = player.getAsJsonObject("saved_colors");
                JsonArray active = player.getAsJsonArray("saved_colors_active");
                if (body.get("colors").isJsonNull()) {
                    saved.remove(id);
                } else if (body.get("colors").isJsonObject()) {
                    saved.add(id, body.get("colors"));
                } else {
                    throw new ApiError(400, "invalid_colors");
                }
                for (int i = active.size() - 1; i >= 0; i--) {
                    if (active.get(i).getAsInt() == body.get("cosmetic_id").getAsInt()) {
                        active.remove(i);
                    }
                }
                if (body.get("active").getAsBoolean()) {
                    active.add(body.get("cosmetic_id").getAsInt());
                }
                saveData();
                sendJson(exchange, 200, object("ok", true));
            } else {
                throw new ApiError(405, "method_not_allowed");
            }
        }
    }

    private void asset(HttpExchange exchange, String rawId) throws IOException {
        int id = parseId(rawId);
        Path file = getDataFolder().toPath().resolve("assets").resolve(id + ".zip").normalize();
        if (!file.startsWith(getDataFolder().toPath().resolve("assets")) || !Files.isRegularFile(file)) {
            throw new ApiError(404, "asset_not_found");
        }
        long length = Files.size(file);
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
        exchange.sendResponseHeaders(200, length);
        Files.copy(file, exchange.getResponseBody());
    }

    private boolean knownVariant(int id) {
        JsonArray groups = catalog.has("cosmetics") ? catalog.getAsJsonArray("cosmetics") : new JsonArray();
        for (JsonElement groupElement : groups) {
            JsonObject group = groupElement.getAsJsonObject();
            JsonArray variants = group.has("variants") ? group.getAsJsonArray("variants") : new JsonArray();
            for (JsonElement variant : variants) {
                if (variant.getAsJsonObject().has("id") && variant.getAsJsonObject().get("id").getAsInt() == id) {
                    return true;
                }
            }
        }
        return false;
    }

    private Session requireSession(HttpExchange exchange) {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new ApiError(401, "unauthorized");
        }
        String token = authorization.substring("Bearer ".length());
        Session session = sessions.get(token);
        if (session == null || session.expiresAt.isBefore(Instant.now())) {
            sessions.remove(token);
            throw new ApiError(401, "unauthorized");
        }
        session.token = token;
        return session;
    }

    private void loadData() {
        synchronized (dataLock) {
            try {
                Path root = getDataFolder().toPath();
                Path catalogPath = root.resolve("cosmetics.json");
                catalog = JsonParser.parseString(Files.readString(catalogPath)).getAsJsonObject();
                ensureArray(catalog, "cosmetics");
                ensureArray(catalog, "store");
                ensureArray(catalog, "bundles");
                ensureArray(catalog, "emotes");
                Path dataFile = root.resolve("players.json");
                if (Files.exists(dataFile)) {
                    JsonObject stored = JsonParser.parseString(Files.readString(dataFile)).getAsJsonObject();
                    JsonObject storedPlayers = stored.has("players") ? stored.getAsJsonObject("players") : new JsonObject();
                    for (Map.Entry<String, JsonElement> entry : storedPlayers.entrySet()) {
                        JsonObject player = entry.getValue().getAsJsonObject();
                        ensureObject(player, "equipped");
                        ensureArray(player, "outfits");
                        ensureArray(player, "skins");
                        ensureObject(player, "saved_colors");
                        ensureArray(player, "saved_colors_active");
                        players.put(UUID.fromString(entry.getKey()), player);
                    }
                }
                Files.createDirectories(root.resolve("assets"));
            } catch (Exception exception) {
                throw new IllegalStateException("Could not load API data", exception);
            }
        }
    }

    private JsonObject player(UUID id) {
        synchronized (dataLock) {
            return players.computeIfAbsent(id, ignored -> {
                JsonObject data = new JsonObject();
                data.add("equipped", new JsonObject());
                data.add("outfits", new JsonArray());
                data.add("skins", new JsonArray());
                data.add("saved_colors", new JsonObject());
                data.add("saved_colors_active", new JsonArray());
                return data;
            });
        }
    }

    private void saveData() throws IOException {
        synchronized (dataLock) {
            JsonObject root = new JsonObject();
            JsonObject storedPlayers = new JsonObject();
            for (Map.Entry<UUID, JsonObject> entry : players.entrySet()) {
                storedPlayers.add(entry.getKey().toString(), entry.getValue());
            }
            root.add("players", storedPlayers);
            Path file = getDataFolder().toPath().resolve("players.json");
            Path temporary = file.resolveSibling("players.json.tmp");
            Files.writeString(temporary, JSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void sendFile(HttpExchange exchange, String relative, String contentType) throws IOException {
        Path file = getDataFolder().toPath().resolve(relative);
        byte[] bytes = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=300");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private JsonObject readJson(HttpExchange exchange) throws IOException {
        long limit = getConfig().getLong("api.max-request-bytes", MAX_BODY);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        try (InputStream input = exchange.getRequestBody()) {
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    throw new ApiError(413, "request_too_large");
                }
                body.write(buffer, 0, read);
            }
        }
        try {
            JsonElement parsed = JsonParser.parseString(body.toString(StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new ApiError(400, "invalid_json");
            }
            return parsed.getAsJsonObject();
        } catch (RuntimeException exception) {
            if (exception instanceof ApiError error) {
                throw error;
            }
            throw new ApiError(400, "invalid_json");
        }
    }

    private void sendJson(HttpExchange exchange, int status, JsonObject response) throws IOException {
        byte[] bytes = JSON.toJson(response).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, object("error", message));
    }

    private boolean allowLogin(String remoteAddress) {
        long now = System.currentTimeMillis();
        LoginWindow window = loginWindows.compute(remoteAddress, (key, existing) -> {
            if (existing == null || now - existing.startedAt > 60_000) {
                return new LoginWindow(now, 1);
            }
            existing.requests++;
            return existing;
        });
        return window.requests <= 10;
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static JsonObject object(Object... keyValues) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            result.add(keyValues[i].toString(), value == null ? JsonNull.INSTANCE : JSON.toJsonTree(value));
        }
        return result;
    }

    private static void ensureArray(JsonObject object, String key) {
        if (!object.has(key) || !object.get(key).isJsonArray()) {
            object.add(key, new JsonArray());
        }
    }

    private static void ensureObject(JsonObject object, String key) {
        if (!object.has(key) || !object.get(key).isJsonObject()) {
            object.add(key, new JsonObject());
        }
    }

    private static void copy(JsonObject source, JsonObject target, String... keys) {
        for (String key : keys) {
            if (source.has(key)) {
                target.add(key, source.get(key));
            }
        }
    }

    private static JsonObject findById(JsonArray array, int id) {
        for (JsonElement element : array) {
            JsonObject object = element.getAsJsonObject();
            if (object.has("id") && object.get("id").getAsInt() == id) {
                return object;
            }
        }
        return null;
    }

    private static int nextId(JsonArray array) {
        int next = 1;
        for (JsonElement element : array) {
            JsonObject object = element.getAsJsonObject();
            if (object.has("id")) {
                next = Math.max(next, object.get("id").getAsInt() + 1);
            }
        }
        return next;
    }

    private static int parseId(String raw) {
        try {
            int id = Integer.parseInt(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new ApiError(400, "invalid_id");
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> result = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                result.put(URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static final class LoginWindow {
        private final long startedAt;
        private int requests;

        private LoginWindow(long startedAt, int requests) {
            this.startedAt = startedAt;
            this.requests = requests;
        }
    }

    private static final class Session {
        private final UUID accountId;
        private final Instant expiresAt;
        private String token;

        private Session(UUID accountId, Instant expiresAt) {
            this.accountId = accountId;
            this.expiresAt = expiresAt;
        }
    }

    private static final class ApiError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        private ApiError(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
