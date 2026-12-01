package xyz.lcereborn.client;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public class LiveBridge {
    private static final String API_BASE = "https://api.lcereborn.xyz";

    private final File rootDir;
    private final File dir;
    private final String token;
    private String myUsername;
    private volatile boolean running = false;
    private Thread worker;

    private final Map<Long, String> skinRevisions = new HashMap<>();
    private final Map<Long, Long> skinCheckedAt = new HashMap<>();
    private final Map<Long, String> friendNames = new HashMap<>();
    private final Map<Long, String> joinableWorldNames = new ConcurrentHashMap<>();
    private final Map<Long, JoinTunnel> joinTunnels = new ConcurrentHashMap<>();
    private final List<String> events = new ArrayList<>();
    private Set<String> seenKeys = null;
    private long eventSeq = System.currentTimeMillis();
    private String lastShownProfile = "";
    private String lastWorldSpec = "0";
    private HostRelaySession hostSession = null;
    private P2PBridge.HostSession p2pHostSession = null;
    private long lastWorldPoll = 0;
    private long lastSocialPoll = 0;
    private long lastPresence = 0;
    private long lastAchievementSync = 0;

    public LiveBridge(File dir, String token) {
        this(dir, dir, token, null);
    }

    public LiveBridge(File rootDir, File accountDir, String token, String username) {
        this.rootDir = rootDir;
        this.dir = accountDir;
        this.token = token;
        this.myUsername = username != null ? username : "";
    }

    public void start() {
        if (running || token == null || token.isEmpty()) return;
        rootDir.mkdirs();
        dir.mkdirs();
        try {
            writeText(dir, "auth.state", "ready\n");
        } catch (IOException ignored) {
        }
        running = true;
        worker = new Thread(this::loop, "LceLiveBridge");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        stopHostSession();
        for (JoinTunnel tunnel : joinTunnels.values()) {
            tunnel.close();
        }
        joinTunnels.clear();
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void loop() {
        if (myUsername.isEmpty()) {
            try {
                JSONObject me = apiJson("/v1/me", "GET", null);
                myUsername = me.optString("username", "");
            } catch (Exception ignored) {
            }
        }
        while (running) {
            long now = System.currentTimeMillis();
            try {
                if (now - lastPresence >= 25000) {
                    lastPresence = now;
                    sendPresence();
                }
                if (now - lastWorldPoll >= 2000) {
                    lastWorldPoll = now;
                    tickWorldHosting();
                    refreshWorlds();
                }
                if (now - lastSocialPoll >= 3000) {
                    lastSocialPoll = now;
                    refreshSocial();
                }
                processAction();
                refreshProfile();
                if (now - lastAchievementSync >= 15000) {
                    lastAchievementSync = now;
                    syncAchievements();
                }
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                break;
            }
        }
        stopHostSession();
    }

    private String field(String value) {
        if (value == null) return "";
        String clean = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        return clean.length() > 96 ? clean.substring(0, 96) : clean;
    }

    private void writeAtomically(File targetDir, String name, byte[] bytes) throws IOException {
        targetDir.mkdirs();
        File tmp = new File(targetDir, name + ".tmp");
        File dst = new File(targetDir, name);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
        }
        if (dst.exists()) dst.delete();
        tmp.renameTo(dst);
    }

    private void writeText(File targetDir, String name, String text) throws IOException {
        writeAtomically(targetDir, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private void writeText(String name, String text) throws IOException {
        writeText(dir, name, text);
    }

    private String readText(File targetDir, String name) {
        File f = new File(targetDir, name);
        if (!f.isFile() || f.length() > 65536) return "";
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            return readStream(in);
        } catch (IOException e) {
            return "";
        }
    }

    private String readText(String name) {
        return readText(dir, name);
    }

    private String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private byte[] readBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) return new byte[0];
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = s.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) throw new IOException("Oversized response");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private JSONObject apiJson(String path, String method, JSONObject body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(API_BASE + path).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        if (body != null) {
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        String resp = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code);
        }
        return resp.isEmpty() ? new JSONObject() : new JSONObject(resp);
    }

    private void sendPresence() {
        try {
            JSONObject body = new JSONObject();
            body.put("status", "game");
            body.put("activity", "");
            apiJson("/v1/presence", "POST", body);
        } catch (Exception ignored) {
        }
    }

    private void tickWorldHosting() {
        String world = readText(rootDir, "world.txt").trim();
        if (world.isEmpty()) world = "0";
        if ("0".equals(world)) {
            if (!"0".equals(lastWorldSpec)) {
                stopHostSession();
                lastWorldSpec = "0";
            }
            return;
        }
        if (world.equals(lastWorldSpec) && hostSession != null && hostSession.isAlive()) {
            return;
        }
        String[] parts = world.split("\t");
        if (parts.length < 3 || !"1".equals(parts[0])) {
            return;
        }
        int gamePort;
        try {
            gamePort = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return;
        }
        if (gamePort < 1 || gamePort > 65535) return;
        boolean isPrivate = "1".equals(parts[2]);
        boolean mmEnabled = parts.length >= 7 && "1".equals(parts[3]);
        int miniGameId = 0;
        JSONArray filters = new JSONArray();
        if (mmEnabled) {
            try {
                miniGameId = Integer.parseInt(parts[4]);
                int f0 = Integer.parseInt(parts[5]);
                int f1 = Integer.parseInt(parts[6]);
                if (f0 > 0) filters.put(new JSONObject().put("id", 0).put("value", f0));
                if (f1 > 0) filters.put(new JSONObject().put("id", 1).put("value", f1));
            } catch (Exception ignored) {
                mmEnabled = false;
            }
        }
        String visibility = (!isPrivate && mmEnabled && miniGameId >= 1 && miniGameId <= 4)
            ? "public"
            : (isPrivate ? "invite_only" : "friends");
        String worldName = (myUsername.isEmpty() ? "Player" : myUsername) + "'s world";
        if (worldName.length() > 64) worldName = worldName.substring(0, 64);

        stopHostSession();
        lastWorldSpec = world;
        try {
            JSONObject mmObj = new JSONObject();
            if (!isPrivate && mmEnabled && miniGameId >= 1 && miniGameId <= 4) {
                mmObj.put("enabled", true);
                mmObj.put("mini_game_id", miniGameId);
                mmObj.put("filters", filters);
            }
            hostSession = new HostRelaySession(worldName, visibility, mmObj, gamePort);
            hostSession.start();
            if (P2PBridge.isAvailable()) {
                p2pHostSession = new P2PBridge.HostSession(API_BASE, token, worldName, visibility, mmObj, gamePort);
                p2pHostSession.start();
            }
        } catch (Exception ignored) {
        }
    }

    private void stopHostSession() {
        if (p2pHostSession != null) {
            p2pHostSession.stop();
            p2pHostSession = null;
        }
        if (hostSession != null) {
            hostSession.stop();
            hostSession = null;
        }
    }

    private void refreshWorlds() {
        try {
            JSONObject resp = apiJson("/v1/servers", "GET", null);
            JSONArray servers = resp.optJSONArray("servers");
            if (servers == null) return;

            Map<Long, JSONObject> desired = new HashMap<>();
            for (int i = 0; i < servers.length(); i++) {
                JSONObject s = servers.optJSONObject(i);
                if (s == null) continue;
                long ownerId = s.optLong("owner_id", 0);
                String owner = s.optString("owner", "");
                if (ownerId <= 0 || owner.isEmpty()) continue;
                if (!myUsername.isEmpty() && owner.equalsIgnoreCase(myUsername)) continue;
                if (s.optJSONObject("relay") == null && s.optJSONObject("direct") == null
                        && (s.optJSONObject("p2p") == null || s.optJSONObject("p2p").optInt("version", 0) != 1)) continue;
                desired.put(ownerId, s);
            }

            Iterator<Map.Entry<Long, JoinTunnel>> it = joinTunnels.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, JoinTunnel> entry = it.next();
                if (!desired.containsKey(entry.getKey())) {
                    entry.getValue().close();
                    it.remove();
                }
            }

            joinableWorldNames.clear();
            StringBuilder serversTxt = new StringBuilder();
            JSONArray directoryArr = new JSONArray();

            for (Map.Entry<Long, JSONObject> entry : desired.entrySet()) {
                long ownerId = entry.getKey();
                JSONObject s = entry.getValue();
                String owner = s.optString("owner", "");
                String name = s.optString("name", owner);
                JoinTunnel tunnel = joinTunnels.get(ownerId);
                if (tunnel == null || !tunnel.isOpen()) {
                    tunnel = new JoinTunnel(ownerId, owner);
                    tunnel.start();
                    joinTunnels.put(ownerId, tunnel);
                }
                tunnel.updateListing(s);
                int localPort = tunnel.getLocalPort();
                if (localPort <= 0) continue;

                joinableWorldNames.put(ownerId, name);

                JSONObject mm = s.optJSONObject("matchmaking");
                boolean mmEnabled = mm != null && mm.optBoolean("enabled", false);
                int miniGame = mm != null ? mm.optInt("mini_game_id", 0) : 0;
                int[] filterVals = new int[] { 0, 0 };
                if (mm != null) {
                    JSONArray fArr = mm.optJSONArray("filters");
                    if (fArr != null) {
                        for (int k = 0; k < fArr.length(); k++) {
                            JSONObject f = fArr.optJSONObject(k);
                            if (f == null) continue;
                            int fid = f.optInt("id", -1);
                            if (fid >= 0 && fid < 2) filterVals[fid] = f.optInt("value", 0);
                        }
                    }
                }

                if (serversTxt.length() > 0) serversTxt.append('\n');
                serversTxt.append(localPort).append('\t')
                          .append(field(name)).append('\t')
                          .append(miniGame).append('\t')
                          .append(mmEnabled ? 1 : 0).append('\t')
                          .append(filterVals[0]).append('\t')
                          .append(filterVals[1]);

                JSONObject dirObj = new JSONObject();
                dirObj.put("owner", owner);
                dirObj.put("port", localPort);
                directoryArr.put(dirObj);
            }

            writeText(rootDir, "servers.txt", serversTxt.toString());
            writeText(rootDir, "directory.json", directoryArr.toString());
        } catch (Exception ignored) {
        }
    }

    private Socket openRemoteSocket(String host, int port, boolean tls, int timeoutMs) throws IOException {
        Socket socket;
        if (tls) {
            SSLSocket ssl = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
            ssl.connect(new InetSocketAddress(host, port), timeoutMs);
            ssl.startHandshake();
            socket = ssl;
        } else {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
        }
        socket.setTcpNoDelay(true);
        return socket;
    }

    private void pipeStreams(InputStream in, OutputStream out, Socket closeA, Socket closeB) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        } finally {
            try { closeA.close(); } catch (IOException ignored) {}
            try { closeB.close(); } catch (IOException ignored) {}
        }
    }

    private class HostRelaySession {
        private final String name;
        private final String visibility;
        private final JSONObject matchmaking;
        private final int gamePort;
        private volatile boolean active = true;
        private volatile Socket controlSocket;
        private Thread thread;

        HostRelaySession(String name, String visibility, JSONObject matchmaking, int gamePort) {
            this.name = name;
            this.visibility = visibility;
            this.matchmaking = matchmaking;
            this.gamePort = gamePort;
        }

        boolean isAlive() {
            return active && thread != null && thread.isAlive();
        }

        void start() {
            thread = new Thread(this::runLoop, "LceLiveHostRelay");
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            active = false;
            Socket s = controlSocket;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
            if (thread != null) {
                thread.interrupt();
            }
        }

        private void runLoop() {
            JSONObject room = null;
            while (active && running) {
                try {
                    if (room == null) {
                        JSONObject req = new JSONObject();
                        req.put("name", name);
                        req.put("visibility", visibility);
                        req.put("matchmaking", matchmaking);
                        room = apiJson("/v1/relay/rooms", "POST", req);
                    }
                    String roomId = room.getString("id");
                    String secret = room.getString("secret");
                    String relayHost = room.getString("address");
                    int controlPort = room.getInt("control_port");
                    boolean tls = room.optBoolean("tls", false);

                    Socket ctrl = openRemoteSocket(relayHost, controlPort, tls, 6000);
                    controlSocket = ctrl;
                    ctrl.setKeepAlive(true);
                    JSONObject hello = new JSONObject();
                    hello.put("role", "host");
                    hello.put("room", roomId);
                    hello.put("secret", secret);
                    OutputStream out = ctrl.getOutputStream();
                    out.write((hello.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();

                    BufferedReader reader = new BufferedReader(new InputStreamReader(ctrl.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while (active && running && (line = reader.readLine()) != null) {
                        JSONObject msg = new JSONObject(line);
                        if ("join".equals(msg.optString("type"))) {
                            String joinId = msg.optString("id", "");
                            if (!joinId.isEmpty()) {
                                launchDataTunnel(roomId, secret, relayHost, controlPort, tls, joinId);
                            }
                        }
                    }
                } catch (Exception e) {
                    room = null;
                } finally {
                    Socket s = controlSocket;
                    controlSocket = null;
                    if (s != null) {
                        try { s.close(); } catch (IOException ignored) {}
                    }
                }
                if (active && running) {
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { break; }
                }
            }
        }

        private void launchDataTunnel(String roomId, String secret, String relayHost, int controlPort, boolean tls, String joinId) {
            Thread t = new Thread(() -> {
                Socket local = null;
                Socket remote = null;
                try {
                    local = new Socket();
                    local.connect(new InetSocketAddress("127.0.0.1", gamePort), 3000);
                    local.setTcpNoDelay(true);
                    remote = openRemoteSocket(relayHost, controlPort, tls, 5000);
                    JSONObject hello = new JSONObject();
                    hello.put("role", "data");
                    hello.put("room", roomId);
                    hello.put("secret", secret);
                    hello.put("join", joinId);
                    OutputStream rOut = remote.getOutputStream();
                    rOut.write((hello.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    rOut.flush();

                    final Socket fLocal = local;
                    final Socket fRemote = remote;
                    Thread pump = new Thread(() -> {
                        try {
                            pipeStreams(fRemote.getInputStream(), fLocal.getOutputStream(), fRemote, fLocal);
                        } catch (IOException ignored) {}
                    }, "LceHostDataDown");
                    pump.setDaemon(true);
                    pump.start();
                    pipeStreams(fLocal.getInputStream(), fRemote.getOutputStream(), fLocal, fRemote);
                } catch (Exception ignored) {
                    if (local != null) try { local.close(); } catch (IOException ignored2) {}
                    if (remote != null) try { remote.close(); } catch (IOException ignored2) {}
                }
            }, "LceHostDataUp");
            t.setDaemon(true);
            t.start();
        }
    }

    private class JoinTunnel {
        private final long ownerId;
        private final String owner;
        private volatile JSONObject listing;
        private ServerSocket serverSocket;
        private volatile boolean open = false;
        private Thread acceptThread;

        JoinTunnel(long ownerId, String owner) {
            this.ownerId = ownerId;
            this.owner = owner;
        }

        void updateListing(JSONObject s) {
            this.listing = s;
        }

        boolean isOpen() {
            return open && serverSocket != null && !serverSocket.isClosed();
        }

        int getLocalPort() {
            return serverSocket != null ? serverSocket.getLocalPort() : -1;
        }

        void start() throws IOException {
            serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            open = true;
            acceptThread = new Thread(this::acceptLoop, "LceJoinTunnel-" + owner);
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        void close() {
            open = false;
            if (serverSocket != null) {
                try { serverSocket.close(); } catch (IOException ignored) {}
            }
        }

        private void acceptLoop() {
            while (open && running) {
                try {
                    Socket client = serverSocket.accept();
                    client.setTcpNoDelay(true);
                    Thread handler = new Thread(() -> handleClient(client), "LceJoinClient-" + owner);
                    handler.setDaemon(true);
                    handler.start();
                } catch (IOException e) {
                    if (!open) break;
                }
            }
        }

        private void handleClient(Socket client) {
            Socket upstream = null;
            try {
                client.setSoTimeout(500);
                InputStream cIn = client.getInputStream();
                byte[] peekBuf = new byte[4096];
                int peekLen = -1;
                String purpose = "unknown";
                try {
                    peekLen = cIn.read(peekBuf);
                    if (peekLen > 0) {
                        int first = peekBuf[0] & 0xFF;
                        if (first == 0xFA) purpose = "probe";
                        else if (first == 0xFE) purpose = "game";
                    }
                } catch (java.net.SocketTimeoutException ignored) {
                }
                client.setSoTimeout(0);

                JSONObject s = listing;
                if (s == null) throw new IOException("No server listing");
                JSONObject p2p = s.optJSONObject("p2p");
                JSONObject relay = s.optJSONObject("relay");
                JSONObject direct = s.optJSONObject("direct");

                // Try direct ICE/STUN P2P first for real game joins (skip for status probes if relay exists)
                boolean hasLegacyEndpoint = (relay != null || direct != null);
                if (p2p != null && p2p.optInt("version", 0) == 1 && P2PBridge.isAvailable()
                        && (!"probe".equals(purpose) || !hasLegacyEndpoint)) {
                    String hostId = p2p.optString("host_id", "");
                    if (P2PBridge.connectGuest(API_BASE, token, ownerId, hostId, client, peekBuf, peekLen)) {
                        return;
                    }
                }

                boolean useRelay = relay != null;
                JSONObject endpoint = useRelay ? relay : direct;
                if (endpoint == null) throw new IOException("No endpoint");

                boolean ticketed = useRelay || s.optBoolean("direct_ticketed", false);
                String ticketStr = null;
                if (ticketed) {
                    JSONObject ticketResp = apiJson("/v1/servers/" + ownerId + "/join-ticket", "POST", new JSONObject());
                    ticketStr = ticketResp.optString("ticket", "");
                }

                upstream = openRemoteSocket(endpoint.getString("address"), endpoint.getInt("port"),
                                            endpoint.optBoolean("tls", false), 5000);
                OutputStream uOut = upstream.getOutputStream();
                if (ticketStr != null && !ticketStr.isEmpty()) {
                    JSONObject hello = new JSONObject();
                    hello.put("ticket", ticketStr);
                    hello.put("purpose", purpose);
                    if (useRelay) {
                        hello.put("fallback_reason", "probe".equals(purpose) ? "status_probe" : "p2p_not_advertised");
                    }
                    uOut.write((hello.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    uOut.flush();
                }
                if (peekLen > 0) {
                    uOut.write(peekBuf, 0, peekLen);
                    uOut.flush();
                }

                final Socket fClient = client;
                final Socket fUpstream = upstream;
                Thread pump = new Thread(() -> {
                    try {
                        pipeStreams(fUpstream.getInputStream(), fClient.getOutputStream(), fUpstream, fClient);
                    } catch (IOException ignored) {}
                }, "LceJoinDown-" + owner);
                pump.setDaemon(true);
                pump.start();
                pipeStreams(cIn, uOut, fClient, fUpstream);
            } catch (Exception ignored) {
                try { client.close(); } catch (IOException ignored2) {}
                if (upstream != null) try { upstream.close(); } catch (IOException ignored2) {}
            }
        }
    }

    private String fetchSkin(long id, long version) {
        long now = System.currentTimeMillis();
        String prev = skinRevisions.get(id);
        Long checked = skinCheckedAt.get(id);
        if (prev != null && checked != null && now - checked < 60000) {
            return prev;
        }
        skinCheckedAt.put(id, now);
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(API_BASE + "/v1/users/" + id + "/skin").openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            int code = conn.getResponseCode();
            if (code == 404) {
                conn.disconnect();
                new File(dir, "friend-" + id + ".skin.png").delete();
                skinRevisions.put(id, "0");
                return "0";
            }
            if (code == 200) {
                byte[] png = readBytes(conn.getInputStream(), 512 * 1024);
                conn.disconnect();
                if (png.length >= 24 && (png[0] & 0xFF) == 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G') {
                    String rev = String.valueOf(version > 0 ? version : now);
                    writeAtomically(dir, "friend-" + id + ".skin.png", png);
                    skinRevisions.put(id, rev);
                    return rev;
                }
            } else {
                conn.disconnect();
            }
        } catch (Exception ignored) {
        }
        return prev != null ? prev : "0";
    }

    private void refreshSocial() {
        try {
            JSONArray friends = apiJson("/v1/friends", "GET", null).optJSONArray("friends");
            JSONArray incoming = apiJson("/v1/friends/requests", "GET", null).optJSONArray("incoming");
            JSONArray sent = apiJson("/v1/friends/requests/sent", "GET", null).optJSONArray("sent");
            JSONArray invites = apiJson("/v1/game-invites", "GET", null).optJSONArray("invitations");

            JSONArray[] groups = new JSONArray[] { friends, incoming, sent, invites };
            String[] kinds = new String[] { "F", "R", "S", "I" };
            StringBuilder sb = new StringBuilder();
            Set<String> currentSeen = new HashSet<>();
            friendNames.clear();

            for (int g = 0; g < 4; g++) {
                JSONArray arr = groups[g];
                if (arr == null) continue;
                int limit = Math.min(arr.length(), 50);
                for (int i = 0; i < limit; i++) {
                    JSONObject raw = arr.optJSONObject(i);
                    if (raw == null) continue;
                    long id = (g == 3) ? raw.optLong("owner_id", 0) : raw.optLong("id", 0);
                    String username = (g == 3) ? raw.optString("owner", "") : raw.optString("username", "");
                    if (id <= 0 || username.isEmpty()) continue;

                    boolean online = (g == 3) || raw.optBoolean("online", false);
                    String presence = raw.optString("presence", "");
                    String activity = raw.optString("activity", "");
                    String liveWorld = joinableWorldNames.get(id);
                    boolean joinable = liveWorld != null;
                    String worldName = joinable ? liveWorld : raw.optString("name", "");
                    long cosmeticsVer = raw.optLong("cosmetics_updated_at", 0);
                    String rev = fetchSkin(id, cosmeticsVer);

                    if (g == 0) friendNames.put(id, username);

                    if (sb.length() > 0) sb.append('\n');
                    sb.append(kinds[g]).append('\t')
                      .append(id).append('\t')
                      .append(field(username)).append('\t')
                      .append(online ? 1 : 0).append('\t')
                      .append(field(presence)).append('\t')
                      .append(field(activity)).append('\t')
                      .append(rev).append('\t')
                      .append(joinable ? 1 : 0).append('\t')
                      .append(field(worldName));

                    if (g == 1 || g == 3) {
                        String key = kinds[g] + ":" + id + ":" + raw.optString("expires_at", "");
                        currentSeen.add(key);
                        if (seenKeys != null && !seenKeys.contains(key)) {
                            events.add((++eventSeq) + "\t" + kinds[g] + "\t" + id + "\t" + field(username) + "\t" + rev);
                            if (events.size() > 32) events.remove(0);
                        }
                    }
                }
            }
            seenKeys = currentSeen;
            StringBuilder ev = new StringBuilder();
            for (int i = 0; i < events.size(); i++) {
                if (i > 0) ev.append('\n');
                ev.append(events.get(i));
            }
            writeText("social-events.tsv", ev.toString());
            writeText("social.tsv", sb.toString());
            writeText("social-status.tsv", "ok\t" + System.currentTimeMillis() + "\t");
        } catch (Exception e) {
            try {
                writeText("social-status.tsv", "error\t" + System.currentTimeMillis() + "\tLive is unavailable. Retrying...");
            } catch (IOException ignored) {
            }
        }
    }

    private void processAction() {
        String raw = readText("social-action.tsv").trim();
        if (raw.isEmpty()) return;
        new File(dir, "social-action.tsv").delete();
        String[] parts = raw.split("\t", 3);
        if (parts.length < 3) return;
        String reqId = parts[0];
        String op = parts[1];
        String target = parts[2];
        try {
            if ("N".equals(op)) {
                JSONObject body = new JSONObject();
                body.put("username", target);
                apiJson("/v1/friends/requests", "POST", body);
            } else if ("A".equals(op)) {
                apiJson("/v1/friends/requests/" + target + "/accept", "POST", new JSONObject());
            } else if ("D".equals(op)) {
                apiJson("/v1/friends/requests/" + target, "DELETE", null);
            } else if ("C".equals(op)) {
                apiJson("/v1/friends/requests/sent/" + target, "DELETE", null);
            } else if ("X".equals(op)) {
                apiJson("/v1/game-invites/" + target, "DELETE", null);
            } else if ("V".equals(op)) {
                String fname = friendNames.get(Long.parseLong(target));
                if (fname == null) throw new IOException("Friend not found");
                JSONObject body = new JSONObject();
                body.put("username", fname);
                apiJson("/v1/servers/mine/invites", "POST", body);
            } else if ("J".equals(op)) {
                long ownerId = Long.parseLong(target);
                JoinTunnel tunnel = joinTunnels.get(ownerId);
                if (tunnel == null || tunnel.getLocalPort() <= 0) {
                    refreshWorlds();
                    tunnel = joinTunnels.get(ownerId);
                }
                if (tunnel == null || tunnel.getLocalPort() <= 0) {
                    throw new IOException("World unavailable");
                }
                writeText(rootDir, "join.txt", String.valueOf(tunnel.getLocalPort()));
                writeText("social-result.tsv", reqId + "\tok\tJoining...");
                return;
            } else {
                writeText("social-result.tsv", reqId + "\terror\tUnsupported Live action");
                return;
            }
            refreshSocial();
            writeText("social-result.tsv", reqId + "\tok\t" + ("V".equals(op) ? "Invitation sent" : "Done"));
        } catch (Exception e) {
            try {
                writeText("social-result.tsv", reqId + "\terror\tAction failed: " + e.getMessage());
            } catch (IOException ignored) {
            }
        }
    }

    private void refreshProfile() {
        String id = readText("social-profile.txt").trim();
        if (id.isEmpty() || id.equals(lastShownProfile)) return;
        lastShownProfile = id;
        try {
            JSONObject data = apiJson("/v1/users/" + id + "/achievements", "GET", null);
            JSONArray unlocked = data.optJSONArray("unlocked");
            StringBuilder ids = new StringBuilder();
            if (unlocked != null) {
                for (int i = 0; i < unlocked.length(); i++) {
                    JSONObject item = unlocked.optJSONObject(i);
                    if (item != null) {
                        if (ids.length() > 0) ids.append(',');
                        ids.append(item.optInt("id", 0));
                    }
                }
            }
            writeText("social-profile.tsv", id + "\tok\t" + ids);
        } catch (Exception e) {
            try {
                writeText("social-profile.tsv", id + "\terror\t");
            } catch (IOException ignored) {
            }
        }
    }

    private void syncAchievements() {
        try {
            String localRaw = readText("achievements.txt").trim();
            Set<Integer> merged = new TreeSet<>();
            if (!localRaw.isEmpty()) {
                for (String s : localRaw.split(",")) {
                    if (!s.isEmpty()) merged.add(Integer.parseInt(s.trim()));
                }
            }
            JSONObject remote = apiJson("/v1/me/achievements", "GET", null);
            JSONArray remArr = remote.optJSONArray("unlocked");
            if (remArr != null) {
                for (int i = 0; i < remArr.length(); i++) {
                    JSONObject item = remArr.optJSONObject(i);
                    if (item != null) merged.add(item.optInt("id", 0));
                }
            }
            StringBuilder sb = new StringBuilder();
            for (Integer id : merged) {
                if (sb.length() > 0) sb.append(',');
                sb.append(id);
            }
            writeText("achievements-cloud.txt", sb.length() > 0 ? sb.append('\n').toString() : "");
        } catch (Exception ignored) {
        }
    }
}
