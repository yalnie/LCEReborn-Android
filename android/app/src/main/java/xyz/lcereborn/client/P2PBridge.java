package xyz.lcereborn.client;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class P2PBridge {
    private static final String CHANNEL_LABEL = "lcereborn-stream-v1";
    private static final int CHUNK_BYTES = 16 * 1024;
    private static final int WINDOW_BYTES = 256 * 1024;

    private static volatile PeerConnectionFactory sFactory;

    public static synchronized boolean init(Context context) {
        if (sFactory != null) return true;
        try {
            PeerConnectionFactory.InitializationOptions opts =
                PeerConnectionFactory.InitializationOptions.builder(context.getApplicationContext())
                    .createInitializationOptions();
            PeerConnectionFactory.initialize(opts);
            sFactory = PeerConnectionFactory.builder().createPeerConnectionFactory();
            return sFactory != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAvailable() {
        return sFactory != null;
    }

    private static JSONObject apiJson(String apiBase, String token, String path, String method, JSONObject body, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(apiBase + "/v1" + path).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setConnectTimeout(Math.min(timeoutMs, 5000));
        conn.setReadTimeout(timeoutMs);
        if (body != null) {
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = "";
        if (stream != null) {
            try (InputStream s = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
                resp = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + " " + resp);
        }
        return resp.isEmpty() ? new JSONObject() : new JSONObject(resp);
    }

    private static List<PeerConnection.IceServer> parseIceServers(JSONArray arr) {
        List<PeerConnection.IceServer> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String url = arr.optString(i, "");
                if (url.toLowerCase().startsWith("stun:")) {
                    list.add(PeerConnection.IceServer.builder(url).createIceServer());
                }
            }
        }
        return list;
    }

    private static class RtcPeerSession {
        final String attemptId;
        final String role;
        final String apiBase;
        final String token;
        final boolean initiator;
        final PeerConnection pc;
        volatile DataChannel channel;
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicBoolean descriptionSent = new AtomicBoolean(false);
        final AtomicBoolean remoteDescSet = new AtomicBoolean(false);
        final AtomicBoolean channelOpen = new AtomicBoolean(false);
        final AtomicBoolean appReady = new AtomicBoolean(false);
        final CountDownLatch readyLatch = new CountDownLatch(1);
        final CountDownLatch openLatch = new CountDownLatch(1);
        final AtomicInteger seq = new AtomicInteger(0);
        final List<JSONObject> earlyCandidates = new ArrayList<>();
        final List<IceCandidate> pendingRemoteCandidates = new ArrayList<>();
        final Object sendLock = new Object();
        final Object creditLock = new Object();
        int sendCredit = 0;
        int receiveCredit = 0;
        volatile Socket boundSocket;
        volatile OutputStream boundOut;
        Thread pollThread;

        RtcPeerSession(String apiBase, String token, String attemptId, String role, JSONArray iceServersJson) throws IOException {
            if (sFactory == null) throw new IOException("WebRTC unavailable");
            this.apiBase = apiBase;
            this.token = token;
            this.attemptId = attemptId;
            this.role = role;
            this.initiator = "guest".equals(role);

            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(parseIceServers(iceServersJson));
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            this.pc = sFactory.createPeerConnection(config, new PeerConnection.Observer() {
                @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
                @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                    if (s == PeerConnection.IceConnectionState.FAILED || s == PeerConnection.IceConnectionState.CLOSED) {
                        close();
                    }
                }
                @Override public void onIceConnectionReceivingChange(boolean b) {}
                @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
                @Override public void onIceCandidate(IceCandidate c) {
                    if (closed.get() || c == null || c.sdp == null || c.sdp.contains("typ relay")) return;
                    try {
                        JSONObject msg = new JSONObject();
                        msg.put("type", "candidate");
                        msg.put("candidate", c.sdp);
                        msg.put("mid", c.sdpMid != null ? c.sdpMid : "0");
                        sendSignal(msg);
                    } catch (Exception ignored) {}
                }
                @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
                @Override public void onAddStream(MediaStream s) {}
                @Override public void onRemoveStream(MediaStream s) {}
                @Override public void onDataChannel(DataChannel dc) {
                    if (!initiator) attachChannel(dc);
                }
                @Override public void onRenegotiationNeeded() {}
                @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
            });
            if (this.pc == null) throw new IOException("Failed to create PeerConnection");

            if (initiator) {
                DataChannel.Init dcInit = new DataChannel.Init();
                dcInit.ordered = true;
                attachChannel(pc.createDataChannel(CHANNEL_LABEL, dcInit));
                pc.createOffer(new SimpleSdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription sdp) {
                        pc.setLocalDescription(new SimpleSdpObserver() {
                            @Override public void onSetSuccess() {
                                try {
                                    JSONObject msg = new JSONObject();
                                    msg.put("type", "description");
                                    msg.put("description_type", "offer");
                                    msg.put("sdp", sdp.description);
                                    sendSignal(msg);
                                } catch (Exception ignored) {}
                            }
                        }, sdp);
                    }
                }, new MediaConstraints());
            }

            pollThread = new Thread(this::pollSignals, "LceP2PSignal-" + role);
            pollThread.setDaemon(true);
            pollThread.start();
        }

        private void attachChannel(DataChannel dc) {
            if (dc == null || !CHANNEL_LABEL.equals(dc.label())) return;
            this.channel = dc;
            dc.registerObserver(new DataChannel.Observer() {
                @Override public void onBufferedAmountChange(long prev) {
                    synchronized (creditLock) { creditLock.notifyAll(); }
                }
                @Override public void onStateChange() {
                    if (dc.state() == DataChannel.State.OPEN) {
                        if (channelOpen.compareAndSet(false, true)) {
                            sendCreditUpdate(WINDOW_BYTES);
                            openLatch.countDown();
                        }
                    } else if (dc.state() == DataChannel.State.CLOSED) {
                        close();
                    }
                }
                @Override public void onMessage(DataChannel.Buffer buffer) {
                    handleChannelMessage(buffer);
                }
            });
            if (dc.state() == DataChannel.State.OPEN && channelOpen.compareAndSet(false, true)) {
                sendCreditUpdate(WINDOW_BYTES);
                openLatch.countDown();
            }
        }

        private void sendSignal(JSONObject msg) {
            List<JSONObject> batch = new ArrayList<>();
            synchronized (sendLock) {
                if (closed.get()) return;
                String type = msg.optString("type");
                if ("candidate".equals(type) && !descriptionSent.get()) {
                    earlyCandidates.add(msg);
                    return;
                }
                try {
                    msg.put("seq", seq.incrementAndGet());
                    batch.add(msg);
                    if ("description".equals(type)) {
                        descriptionSent.set(true);
                        for (JSONObject early : earlyCandidates) {
                            early.put("seq", seq.incrementAndGet());
                            batch.add(early);
                        }
                        earlyCandidates.clear();
                    }
                } catch (Exception ignored) {}
            }
            if (batch.isEmpty()) return;
            Thread t = new Thread(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("role", role);
                    body.put("messages", new JSONArray(batch));
                    apiJson(apiBase, token, "/p2p/" + attemptId + "/signals", "POST", body, 4000);
                } catch (Exception ignored) {}
            }, "LceP2PSendSig");
            t.setDaemon(true);
            t.start();
        }

        private void pollSignals() {
            int cursor = 0;
            while (!closed.get() && !appReady.get()) {
                try {
                    JSONObject res = apiJson(apiBase, token,
                        "/p2p/" + attemptId + "/signals?role=" + role + "&after=" + cursor + "&wait=15000",
                        "GET", null, 18000);
                    JSONArray msgs = res.optJSONArray("messages");
                    if (msgs == null) continue;
                    for (int i = 0; i < msgs.length(); i++) {
                        if (closed.get()) return;
                        JSONObject m = msgs.optJSONObject(i);
                        if (m == null) continue;
                        int mSeq = m.optInt("seq", 0);
                        if (mSeq <= cursor) continue;
                        cursor = mSeq;
                        acceptSignal(m);
                    }
                } catch (Exception e) {
                    if (closed.get() || appReady.get()) return;
                    try { Thread.sleep(250); } catch (InterruptedException ignored) { return; }
                }
            }
        }

        private void acceptSignal(JSONObject m) {
            String type = m.optString("type");
            if ("description".equals(type)) {
                String descType = m.optString("description_type");
                String sdpStr = m.optString("sdp");
                SessionDescription.Type sdpType = "offer".equals(descType)
                    ? SessionDescription.Type.OFFER : SessionDescription.Type.ANSWER;
                pc.setRemoteDescription(new SimpleSdpObserver() {
                    @Override public void onSetSuccess() {
                        remoteDescSet.set(true);
                        synchronized (pendingRemoteCandidates) {
                            for (IceCandidate c : pendingRemoteCandidates) pc.addIceCandidate(c);
                            pendingRemoteCandidates.clear();
                        }
                        if (!initiator) {
                            pc.createAnswer(new SimpleSdpObserver() {
                                @Override public void onCreateSuccess(SessionDescription ans) {
                                    pc.setLocalDescription(new SimpleSdpObserver() {
                                        @Override public void onSetSuccess() {
                                            try {
                                                JSONObject out = new JSONObject();
                                                out.put("type", "description");
                                                out.put("description_type", "answer");
                                                out.put("sdp", ans.description);
                                                sendSignal(out);
                                            } catch (Exception ignored) {}
                                        }
                                    }, ans);
                                }
                            }, new MediaConstraints());
                        }
                    }
                }, new SessionDescription(sdpType, sdpStr));
            } else if ("candidate".equals(type)) {
                String cand = m.optString("candidate");
                String mid = m.optString("mid", "0");
                if (cand.isEmpty() || cand.contains("typ relay")) return;
                IceCandidate ic = new IceCandidate(mid, 0, cand);
                if (remoteDescSet.get()) {
                    pc.addIceCandidate(ic);
                } else {
                    synchronized (pendingRemoteCandidates) {
                        pendingRemoteCandidates.add(ic);
                    }
                }
            }
        }

        private void sendTextControl(JSONObject obj) {
            DataChannel dc = channel;
            if (dc == null || dc.state() != DataChannel.State.OPEN) return;
            byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);
            dc.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false));
        }

        private void sendCreditUpdate(int bytes) {
            if (bytes <= 0) return;
            try {
                JSONObject obj = new JSONObject();
                obj.put("v", 1);
                obj.put("t", "credit");
                obj.put("bytes", bytes);
                sendTextControl(obj);
            } catch (Exception ignored) {}
        }

        void sendAppControl(String appType) {
            try {
                JSONObject data = new JSONObject();
                data.put("type", appType);
                JSONObject obj = new JSONObject();
                obj.put("v", 1);
                obj.put("t", "app");
                obj.put("data", data);
                sendTextControl(obj);
            } catch (Exception ignored) {}
        }

        private void handleChannelMessage(DataChannel.Buffer buffer) {
            if (closed.get()) return;
            ByteBuffer bb = buffer.data;
            byte[] bytes = new byte[bb.remaining()];
            bb.get(bytes);
            if (!buffer.binary) {
                try {
                    JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    String t = obj.optString("t");
                    if ("credit".equals(t)) {
                        int add = obj.optInt("bytes", 0);
                        if (add > 0) {
                            synchronized (creditLock) {
                                sendCredit += add;
                                creditLock.notifyAll();
                            }
                        }
                    } else if ("app".equals(t)) {
                        JSONObject data = obj.optJSONObject("data");
                        if (data != null && "ready".equals(data.optString("type"))) {
                            appReady.set(true);
                            readyLatch.countDown();
                        } else if (data != null && "error".equals(data.optString("type"))) {
                            close();
                        }
                    } else if ("fin".equals(t)) {
                        try {
                            JSONObject ack = new JSONObject();
                            ack.put("v", 1);
                            ack.put("t", "fin-ack");
                            sendTextControl(ack);
                        } catch (Exception ignored) {}
                        close();
                    }
                } catch (Exception ignored) {}
            } else {
                OutputStream out = boundOut;
                if (out != null && bytes.length > 0) {
                    try {
                        out.write(bytes);
                        out.flush();
                        receiveCredit += bytes.length;
                        if (receiveCredit >= WINDOW_BYTES / 4) {
                            int grant = receiveCredit;
                            receiveCredit = 0;
                            sendCreditUpdate(grant);
                        }
                    } catch (IOException e) {
                        close();
                    }
                }
            }
        }

        void sendBinary(byte[] data, int offset, int length) throws IOException {
            int pos = offset;
            int end = offset + length;
            while (pos < end && !closed.get()) {
                DataChannel dc = channel;
                if (dc == null || dc.state() != DataChannel.State.OPEN) {
                    throw new IOException("DataChannel closed");
                }
                int count;
                synchronized (creditLock) {
                    while (!closed.get() && (sendCredit <= 0 || dc.bufferedAmount() > 128 * 1024)) {
                        try { creditLock.wait(50); } catch (InterruptedException e) { throw new IOException("Interrupted"); }
                    }
                    if (closed.get()) throw new IOException("Closed");
                    count = Math.min(CHUNK_BYTES, Math.min(sendCredit, end - pos));
                    sendCredit -= count;
                }
                byte[] slice = new byte[count];
                System.arraycopy(data, pos, slice, 0, count);
                dc.send(new DataChannel.Buffer(ByteBuffer.wrap(slice), true));
                pos += count;
            }
        }

        void bridgeSocket(Socket socket, byte[] initialData, int initialLen) throws IOException {
            this.boundSocket = socket;
            this.boundOut = socket.getOutputStream();
            if (initialData != null && initialLen > 0) {
                sendBinary(initialData, 0, initialLen);
            }
            InputStream in = socket.getInputStream();
            byte[] buf = new byte[CHUNK_BYTES];
            try {
                int n;
                while (!closed.get() && (n = in.read(buf)) > 0) {
                    sendBinary(buf, 0, n);
                }
            } finally {
                close();
            }
        }

        void deleteAttemptAsync() {
            Thread t = new Thread(() -> {
                try { apiJson(apiBase, token, "/p2p/" + attemptId, "DELETE", null, 3000); } catch (Exception ignored) {}
            }, "LceP2PDel");
            t.setDaemon(true);
            t.start();
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            openLatch.countDown();
            readyLatch.countDown();
            synchronized (creditLock) { creditLock.notifyAll(); }
            if (boundSocket != null) {
                try { boundSocket.close(); } catch (IOException ignored) {}
            }
            try { if (channel != null) channel.close(); } catch (Throwable ignored) {}
            try { pc.close(); } catch (Throwable ignored) {}
        }
    }

    public static boolean connectGuest(String apiBase, String token, long ownerId, String hostId,
                                       Socket clientSocket, byte[] peekBuf, int peekLen) {
        if (!isAvailable() || hostId == null || hostId.isEmpty()) return false;
        RtcPeerSession session = null;
        try {
            JSONObject req = new JSONObject();
            req.put("version", 1);
            req.put("host_id", hostId);
            JSONObject attempt = apiJson(apiBase, token, "/servers/" + ownerId + "/p2p", "POST", req, 4000);
            String attemptId = attempt.getString("id");
            JSONArray iceServers = attempt.optJSONArray("ice_servers");
            session = new RtcPeerSession(apiBase, token, attemptId, "guest", iceServers);
            if (!session.openLatch.await(8, TimeUnit.SECONDS) || session.closed.get()) {
                session.deleteAttemptAsync();
                session.close();
                return false;
            }
            if (!session.readyLatch.await(4, TimeUnit.SECONDS) || !session.appReady.get()) {
                session.deleteAttemptAsync();
                session.close();
                return false;
            }
            session.deleteAttemptAsync();
            session.bridgeSocket(clientSocket, peekBuf, peekLen);
            return true;
        } catch (Exception e) {
            if (session != null) {
                session.deleteAttemptAsync();
                session.close();
            }
            return false;
        }
    }

    public static class HostSession {
        private final String apiBase;
        private final String token;
        private final String name;
        private final String visibility;
        private final JSONObject matchmaking;
        private final int gamePort;
        private volatile boolean active = true;
        private volatile String hostId = "";
        private volatile JSONArray iceServers = new JSONArray();
        private final Set<String> seenOffers = Collections.synchronizedSet(new HashSet<>());
        private final Set<RtcPeerSession> activePeers = Collections.synchronizedSet(new HashSet<>());
        private Thread pollThread;
        private Thread leaseThread;

        public HostSession(String apiBase, String token, String name, String visibility, JSONObject matchmaking, int gamePort) {
            this.apiBase = apiBase;
            this.token = token;
            this.name = name;
            this.visibility = visibility;
            this.matchmaking = matchmaking;
            this.gamePort = gamePort;
        }

        public void start() {
            if (!isAvailable()) return;
            pollThread = new Thread(this::runHost, "LceP2PHost");
            pollThread.setDaemon(true);
            pollThread.start();
        }

        public void stop() {
            active = false;
            for (RtcPeerSession peer : new ArrayList<>(activePeers)) {
                peer.close();
            }
            activePeers.clear();
            String id = hostId;
            if (id != null && !id.isEmpty()) {
                Thread t = new Thread(() -> {
                    try { apiJson(apiBase, token, "/p2p/host?host_id=" + id, "DELETE", null, 3000); } catch (Exception ignored) {}
                }, "LceP2PHostUnreg");
                t.setDaemon(true);
                t.start();
            }
            if (pollThread != null) pollThread.interrupt();
            if (leaseThread != null) leaseThread.interrupt();
        }

        private void runHost() {
            int leaseMs = 60000;
            while (active) {
                try {
                    JSONObject meta = new JSONObject();
                    meta.put("version", 1);
                    meta.put("name", name);
                    meta.put("visibility", visibility);
                    meta.put("matchmaking", matchmaking);
                    JSONObject reg = apiJson(apiBase, token, "/p2p/host", "PUT", meta, 5000);
                    hostId = reg.getString("host_id");
                    leaseMs = reg.optInt("lease_ms", 60000);
                    iceServers = reg.optJSONArray("ice_servers");
                    break;
                } catch (Exception e) {
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) { return; }
                }
            }
            if (!active || hostId.isEmpty()) return;

            final int renewInterval = Math.max(2000, Math.min(20000, leaseMs / 3));
            leaseThread = new Thread(() -> {
                while (active) {
                    try { Thread.sleep(renewInterval); } catch (InterruptedException ignored) { return; }
                    if (!active) return;
                    try {
                        JSONObject meta = new JSONObject();
                        meta.put("version", 1);
                        meta.put("name", name);
                        meta.put("visibility", visibility);
                        meta.put("matchmaking", matchmaking);
                        meta.put("host_id", hostId);
                        apiJson(apiBase, token, "/p2p/host", "PUT", meta, 5000);
                    } catch (Exception ignored) {}
                }
            }, "LceP2PLease");
            leaseThread.setDaemon(true);
            leaseThread.start();

            int cursor = 0;
            while (active) {
                try {
                    JSONObject res = apiJson(apiBase, token,
                        "/p2p/host/offers?host_id=" + hostId + "&after=" + cursor + "&wait=15000",
                        "GET", null, 18000);
                    JSONArray offers = res.optJSONArray("offers");
                    if (offers != null) {
                        for (int i = 0; i < offers.length(); i++) {
                            JSONObject offer = offers.optJSONObject(i);
                            if (offer == null) continue;
                            cursor = Math.max(cursor, offer.optInt("seq", cursor));
                            String offerId = offer.optString("id", "");
                            if (offerId.isEmpty() || !seenOffers.add(offerId)) continue;
                            handleOffer(offerId);
                        }
                    }
                    cursor = Math.max(cursor, res.optInt("cursor", cursor));
                } catch (Exception e) {
                    if (!active) return;
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { return; }
                }
            }
        }

        private void handleOffer(String offerId) {
            Thread t = new Thread(() -> {
                RtcPeerSession session = null;
                Socket game = null;
                try {
                    session = new RtcPeerSession(apiBase, token, offerId, "host", iceServers);
                    activePeers.add(session);
                    if (!session.openLatch.await(12, TimeUnit.SECONDS) || session.closed.get()) {
                        session.close();
                        return;
                    }
                    game = new Socket();
                    game.connect(new InetSocketAddress("127.0.0.1", gamePort), 3000);
                    game.setTcpNoDelay(true);
                    session.appReady.set(true);
                    session.sendAppControl("ready");
                    session.bridgeSocket(game, null, 0);
                } catch (Exception e) {
                    if (session != null) {
                        session.sendAppControl("error");
                        session.close();
                    }
                    if (game != null) try { game.close(); } catch (IOException ignored) {}
                } finally {
                    if (session != null) activePeers.remove(session);
                }
            }, "LceP2PHostPeer-" + offerId);
            t.setDaemon(true);
            t.start();
        }
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String s) {}
        @Override public void onSetFailure(String s) {}
    }
}
