package com.agy.bridge;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class BridgeHttpServer {
    private static final String TAG = "AgyBridgeHttp";

    private final BridgeAccessibilityService mService;
    private final int mPort;
    private volatile boolean mRunning = false;
    private ServerSocket mServerSocket;
    private ExecutorService mPool;

    public BridgeHttpServer(BridgeAccessibilityService service, int port) {
        mService = service;
        mPort = port;
    }

    public void start() throws IOException {
        mRunning = true;
        mPool = Executors.newCachedThreadPool();
        mServerSocket = new ServerSocket(mPort, 32, InetAddress.getByName("127.0.0.1"));
        mServerSocket.setReuseAddress(true);

        Thread acceptThread = new Thread(() -> {
            while (mRunning) {
                try {
                    Socket client = mServerSocket.accept();
                    mPool.execute(() -> handleClient(client));
                } catch (IOException e) {
                    if (mRunning) {
                        Log.e(TAG, "Accept error", e);
                    }
                }
            }
        }, "AgyBridgeAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        mRunning = false;
        if (mServerSocket != null) {
            try {
                mServerSocket.close();
            } catch (IOException ignored) {
            }
        }
        if (mPool != null) {
            mPool.shutdownNow();
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(10000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase();
            String rawTarget = parts[1];

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase();
                    String v = line.substring(colon + 1).trim();
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Integer.parseInt(v);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            String bodyStr = "";
            if (contentLength > 0 && contentLength < 1024 * 1024) {
                byte[] buf = new byte[contentLength];
                int readTotal = 0;
                while (readTotal < contentLength) {
                    int n = in.read(buf, readTotal, contentLength - readTotal);
                    if (n < 0) break;
                    readTotal += n;
                }
                bodyStr = new String(buf, 0, readTotal, StandardCharsets.UTF_8);
            }

            String path = rawTarget;
            Map<String, String> query = new HashMap<>();
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                parseQuery(rawTarget.substring(qIdx + 1), query);
            }

            JSONObject jsonBody = new JSONObject();
            if (!bodyStr.trim().isEmpty()) {
                try {
                    jsonBody = new JSONObject(bodyStr);
                } catch (Exception e) {
                    sendJson(out, 400, new JSONObject().put("ok", false).put("error", "Invalid JSON body"));
                    return;
                }
            }

            JSONObject response = dispatch(method, path, query, jsonBody);
            int code = response.optBoolean("ok", true) ? 200 : 400;
            sendJson(out, code, response);
        } catch (Exception e) {
            Log.e(TAG, "Client handling error", e);
        }
    }

    private JSONObject dispatch(String method, String path, Map<String, String> q, JSONObject body) throws Exception {
        switch (path) {
            case "/health":
            case "/status":
            case "/":
                return mService.getStatusJson();

            case "/screen":
            case "/tree": {
                boolean full = "1".equals(q.get("full")) || "true".equalsIgnoreCase(q.get("full")) || body.optBoolean("full", false);
                String pkg = strParam(q, body, "pkg");
                return mService.getScreenJson(full, pkg);
            }

            case "/tap":
            case "/click": {
                Integer x = intParam(q, body, "x");
                Integer y = intParam(q, body, "y");
                String text = strParam(q, body, "text");
                String desc = strParam(q, body, "desc");
                String rid = strParam(q, body, "rid");
                String pkg = strParam(q, body, "pkg");
                boolean exact = "1".equals(q.get("exact")) || body.optBoolean("exact", false);
                return mService.tap(x, y, text, desc, rid, pkg, exact);
            }

            case "/type":
            case "/input": {
                String text = strParam(q, body, "text");
                String targetText = strParam(q, body, "target_text");
                String targetRid = strParam(q, body, "target_rid");
                String pkg = strParam(q, body, "pkg");
                boolean send = "1".equals(q.get("send")) || "true".equalsIgnoreCase(q.get("send")) || body.optBoolean("send", false);
                return mService.typeText(text, targetText, targetRid, pkg, send);
            }

            case "/scroll":
            case "/swipe": {
                String dir = strParam(q, body, "direction");
                Integer x1 = intParam(q, body, "x1");
                Integer y1 = intParam(q, body, "y1");
                Integer x2 = intParam(q, body, "x2");
                Integer y2 = intParam(q, body, "y2");
                Integer dur = intParam(q, body, "duration");
                return mService.scroll(dir, x1, y1, x2, y2, dur != null ? dur : 260);
            }

            case "/global": {
                String action = strParam(q, body, "action");
                return mService.globalAction(action);
            }

            case "/open": {
                String pkg = strParam(q, body, "package");
                if (pkg == null) pkg = strParam(q, body, "pkg");
                String uri = strParam(q, body, "uri");
                return mService.openAppOrUri(pkg, uri);
            }

            case "/batch": {
                long t0 = System.currentTimeMillis();
                JSONArray steps = body.optJSONArray("steps");
                if (steps == null) {
                    return new JSONObject().put("ok", false).put("error", "Missing 'steps' array");
                }
                JSONArray results = new JSONArray();
                boolean allOk = true;
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject step = steps.getJSONObject(i);
                    String action = step.optString("action", "");
                    JSONObject stepRes;
                    if ("sleep".equals(action) || "wait".equals(action)) {
                        long ms = Math.min(10000, Math.max(0, step.optLong("ms", 300)));
                        Thread.sleep(ms);
                        stepRes = new JSONObject().put("ok", true).put("slept_ms", ms);
                    } else {
                        String subPath = action.startsWith("/") ? action : "/" + action;
                        stepRes = dispatch("POST", subPath, new HashMap<>(), step);
                    }
                    results.put(stepRes);
                    if (!stepRes.optBoolean("ok", false)) {
                        allOk = false;
                        if (step.optBoolean("stop_on_error", true)) break;
                    }
                }
                return new JSONObject()
                        .put("ok", allOk)
                        .put("elapsed_ms", System.currentTimeMillis() - t0)
                        .put("results", results);
            }

            default:
                return new JSONObject().put("ok", false).put("error", "Unknown endpoint: " + path);
        }
    }

    private static String strParam(Map<String, String> q, JSONObject body, String key) {
        if (body.has(key) && !body.isNull(key)) {
            return body.optString(key);
        }
        return q.get(key);
    }

    private static Integer intParam(Map<String, String> q, JSONObject body, String key) {
        if (body.has(key) && !body.isNull(key)) {
            return body.optInt(key);
        }
        String v = q.get(key);
        if (v != null && !v.isEmpty()) {
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static void parseQuery(String qs, Map<String, String> map) {
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    map.put(k, v);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
        }
        if (b == -1 && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }

    private static void sendJson(OutputStream out, int status, JSONObject json) throws IOException {
        byte[] payload = json.toString().getBytes(StandardCharsets.UTF_8);
        String statusText = status == 200 ? "OK" : "Bad Request";
        String headers = "HTTP/1.1 " + status + " " + statusText + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }
}
