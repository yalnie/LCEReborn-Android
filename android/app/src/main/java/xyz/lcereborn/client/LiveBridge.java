package xyz.lcereborn.client;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public class LiveBridge {
    private static final String API_BASE = "https://api.lcereborn.xyz";
    private static final String CATALOG = "lce-wiiu-v1";

    private final File dir;
    private final String token;
    private volatile boolean running = false;
    private Thread worker;

    private final Map<Long, String> skinRevisions = new HashMap<>();
    private final Map<Long, Long> skinCheckedAt = new HashMap<>();
    private final Map<Long, String> friendNames = new HashMap<>();
    private final List<String> events = new ArrayList<>();
    private Set<String> seenKeys = null;
    private long eventSeq = System.currentTimeMillis();
    private String lastShownProfile = "";
    private long lastSocialPoll = 0;
    private long lastPresence = 0;
    private long lastAchievementSync = 0;

    public LiveBridge(File dir, String token) {
        this.dir = dir;
        this.token = token;
    }

    public void start() {
        if (running || token == null || token.isEmpty()) return;
        dir.mkdirs();
        try {
            writeText("auth.state", "ready\n");
        } catch (IOException ignored) {
        }
        running = true;
        worker = new Thread(this::loop, "LceLiveBridge");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void loop() {
        while (running) {
            long now = System.currentTimeMillis();
            try {
                if (now - lastPresence >= 30000) {
                    lastPresence = now;
                    sendPresence();
                }
                if (now - lastSocialPoll >= 5000) {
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
                Thread.sleep(400);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private String field(String value) {
        if (value == null) return "";
        String clean = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        return clean.length() > 96 ? clean.substring(0, 96) : clean;
    }

    private void writeAtomically(String name, byte[] bytes) throws IOException {
        File tmp = new File(dir, name + ".tmp");
        File dst = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
        }
        if (dst.exists()) dst.delete();
        tmp.renameTo(dst);
    }

    private void writeText(String name, String text) throws IOException {
        writeAtomically(name, text.getBytes(StandardCharsets.UTF_8));
    }

    private String readText(String name) {
        File f = new File(dir, name);
        if (!f.isFile() || f.length() > 65536) return "";
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            return readStream(in);
        } catch (IOException e) {
            return "";
        }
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
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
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
                    writeAtomically("friend-" + id + ".skin.png", png);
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
                    String worldName = raw.optString("name", "");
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
                      .append(0).append('\t')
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
            } else {
                writeText("social-result.tsv", reqId + "\terror\tRelay join not yet supported on Android");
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
