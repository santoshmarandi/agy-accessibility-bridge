package com.agy.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class BridgeAccessibilityService extends AccessibilityService {
    private static final String TAG = "AgyBridge";
    public static final int PORT = 17321;

    private static volatile BridgeAccessibilityService sInstance;
    private BridgeHttpServer mServer;
    private volatile String mLastPackage = "";
    private volatile long mLastEventTime = 0L;

    public static BridgeAccessibilityService getInstance() {
        return sInstance;
    }

    public static boolean isConnected() {
        return sInstance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        try {
            if (mServer != null) {
                mServer.stop();
            }
            mServer = new BridgeHttpServer(this, PORT);
            mServer.start();
            Log.i(TAG, "Bridge HTTP server started on 127.0.0.1:" + PORT);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start BridgeHttpServer", e);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            mLastPackage = event.getPackageName().toString();
            mLastEventTime = System.currentTimeMillis();
        }
    }

    @Override
    public void onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        if (mServer != null) {
            mServer.stop();
            mServer = null;
        }
        sInstance = null;
    }

    private static void safeRecycle(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) {
            try {
                node.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    private List<AccessibilityNodeInfo> getRootNodes() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root != null) {
                        roots.add(root);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) {
                roots.add(active);
            }
        }
        return roots;
    }

    public JSONObject getStatusJson() throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("ok", true);
        obj.put("service_connected", true);
        obj.put("port", PORT);
        obj.put("last_package", mLastPackage);
        obj.put("last_event_age_ms", mLastEventTime > 0 ? (System.currentTimeMillis() - mLastEventTime) : -1);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        obj.put("width", dm.widthPixels);
        obj.put("height", dm.heightPixels);
        obj.put("sdk", Build.VERSION.SDK_INT);
        List<AccessibilityWindowInfo> wins = null;
        try {
            wins = getWindows();
        } catch (Throwable ignored) {
        }
        obj.put("windows", wins != null ? wins.size() : 0);
        return obj;
    }

    public JSONObject getScreenJson(boolean full, String filterPkg) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONArray elements = new JSONArray();
        JSONArray packages = new JSONArray();
        List<String> seenPkgs = new ArrayList<>();

        List<AccessibilityNodeInfo> roots = getRootNodes();
        int[] counter = new int[]{0};

        try {
            for (AccessibilityNodeInfo root : roots) {
                CharSequence rPkgCs = root.getPackageName();
                String rPkg = rPkgCs != null ? rPkgCs.toString() : "";
                if (!rPkg.isEmpty() && !seenPkgs.contains(rPkg)) {
                    seenPkgs.add(rPkg);
                    packages.put(rPkg);
                }
                if (filterPkg != null && !filterPkg.isEmpty() && !filterPkg.equals(rPkg)) {
                    continue;
                }
                traverseCollect(root, full, elements, counter);
            }
        } finally {
            for (AccessibilityNodeInfo root : roots) {
                safeRecycle(root);
            }
        }

        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("elapsed_ms", System.currentTimeMillis() - t0);
        res.put("last_package", mLastPackage);
        res.put("packages", packages);
        res.put("count", elements.length());
        res.put("elements", elements);
        return res;
    }

    private void traverseCollect(AccessibilityNodeInfo node, boolean full, JSONArray out, int[] counter) throws Exception {
        if (node == null) return;

        boolean visible = node.isVisibleToUser();
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);

        if (visible && rect.width() > 0 && rect.height() > 0) {
            String text = csToStr(node.getText());
            String desc = csToStr(node.getContentDescription());
            String hint = Build.VERSION.SDK_INT >= 26 ? csToStr(node.getHintText()) : "";
            String rid = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
            String pkg = csToStr(node.getPackageName());
            String cls = csToStr(node.getClassName());
            boolean clickable = node.isClickable();
            boolean editable = node.isEditable();
            boolean scrollable = node.isScrollable();

            boolean meaningful = full
                    || !text.isEmpty()
                    || !desc.isEmpty()
                    || !hint.isEmpty()
                    || clickable
                    || editable
                    || scrollable;

            if (meaningful) {
                JSONObject item = new JSONObject();
                item.put("id", counter[0]++);
                if (!pkg.isEmpty()) item.put("pkg", pkg);
                if (!cls.isEmpty()) {
                    int dot = cls.lastIndexOf('.');
                    item.put("cls", dot >= 0 ? cls.substring(dot + 1) : cls);
                }
                if (!rid.isEmpty()) item.put("rid", rid);
                if (!text.isEmpty()) item.put("text", text);
                if (!desc.isEmpty()) item.put("desc", desc);
                if (!hint.isEmpty()) item.put("hint", hint);

                JSONArray b = new JSONArray();
                b.put(rect.left);
                b.put(rect.top);
                b.put(rect.right);
                b.put(rect.bottom);
                item.put("bounds", b);
                item.put("cx", rect.centerX());
                item.put("cy", rect.centerY());

                if (clickable) item.put("clickable", true);
                if (editable) item.put("editable", true);
                if (scrollable) item.put("scrollable", true);
                if (node.isCheckable()) item.put("checked", node.isChecked());
                if (node.isFocused()) item.put("focused", true);
                if (!node.isEnabled()) item.put("enabled", false);

                out.put(item);
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    traverseCollect(child, full, out, counter);
                } finally {
                    safeRecycle(child);
                }
            }
        }
    }

    public JSONObject tap(Integer x, Integer y, String text, String desc, String rid, String pkg, boolean exact) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONObject res = new JSONObject();

        if (x != null && y != null) {
            boolean ok = dispatchTap(x, y, 40);
            res.put("ok", ok);
            res.put("method", "gesture");
            res.put("x", x);
            res.put("y", y);
            res.put("elapsed_ms", System.currentTimeMillis() - t0);
            return res;
        }

        List<AccessibilityNodeInfo> roots = getRootNodes();
        AccessibilityNodeInfo match = null;
        try {
            match = findBestNode(roots, text, desc, rid, pkg, exact, false);
            if (match == null) {
                res.put("ok", false);
                res.put("error", "No matching visible element found");
                res.put("elapsed_ms", System.currentTimeMillis() - t0);
                return res;
            }

            Rect rect = new Rect();
            match.getBoundsInScreen(rect);
            int cx = rect.centerX();
            int cy = rect.centerY();

            boolean clicked = tryPerformClick(match);
            if (clicked) {
                res.put("ok", true);
                res.put("method", "action_click");
            } else {
                boolean gestured = dispatchTap(cx, cy, 40);
                res.put("ok", gestured);
                res.put("method", "gesture_fallback");
            }
            res.put("x", cx);
            res.put("y", cy);
            res.put("matched_text", csToStr(match.getText()));
            res.put("matched_desc", csToStr(match.getContentDescription()));
            res.put("elapsed_ms", System.currentTimeMillis() - t0);
            return res;
        } finally {
            safeRecycle(match);
            for (AccessibilityNodeInfo r : roots) {
                if (r != match) safeRecycle(r);
            }
        }
    }

    public JSONObject typeText(String text, String targetText, String targetRid, String pkg, boolean send) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONObject res = new JSONObject();
        if (text == null) {
            res.put("ok", false);
            res.put("error", "Missing 'text' parameter");
            return res;
        }

        List<AccessibilityNodeInfo> roots = getRootNodes();
        AccessibilityNodeInfo target = null;
        try {
            if ((targetText != null && !targetText.isEmpty()) || (targetRid != null && !targetRid.isEmpty())) {
                target = findBestNode(roots, targetText, targetText, targetRid, pkg, false, true);
            }
            if (target == null) {
                target = findFocusedOrFirstEditable(roots, pkg);
            }
            if (target == null) {
                res.put("ok", false);
                res.put("error", "No editable field found");
                res.put("elapsed_ms", System.currentTimeMillis() - t0);
                return res;
            }

            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            boolean setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);

            res.put("ok", setOk);
            res.put("typed", text);

            if (setOk && send) {
                Thread.sleep(80);
                boolean sent = trySendAction(roots, target, pkg);
                res.put("sent", sent);
            }
            res.put("elapsed_ms", System.currentTimeMillis() - t0);
            return res;
        } finally {
            safeRecycle(target);
            for (AccessibilityNodeInfo r : roots) {
                if (r != target) safeRecycle(r);
            }
        }
    }

    private boolean trySendAction(List<AccessibilityNodeInfo> roots, AccessibilityNodeInfo inputNode, String pkg) {
        // 1. Try finding a visible Send button by contentDescription or text
        String[] sendLabels = new String[]{"Send", "Send message", "Submit"};
        for (String label : sendLabels) {
            AccessibilityNodeInfo btn = findBestNode(roots, null, label, null, pkg, true, false);
            if (btn == null) {
                btn = findBestNode(roots, label, null, null, pkg, true, false);
            }
            if (btn != null) {
                try {
                    Rect r = new Rect();
                    btn.getBoundsInScreen(r);
                    if (tryPerformClick(btn) || dispatchTap(r.centerX(), r.centerY(), 40)) {
                        return true;
                    }
                } finally {
                    safeRecycle(btn);
                }
            }
        }
        // 2. Fallback to ACTION_IME_ENTER on API 30+
        if (Build.VERSION.SDK_INT >= 30 && inputNode != null) {
            return inputNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        }
        return false;
    }

    public JSONObject scroll(String direction, Integer x1, Integer y1, Integer x2, Integer y2, int durationMs) throws Exception {
        long t0 = System.currentTimeMillis();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;

        int sx, sy, ex, ey;
        if (x1 != null && y1 != null && x2 != null && y2 != null) {
            sx = x1; sy = y1; ex = x2; ey = y2;
        } else {
            String dir = direction != null ? direction.toLowerCase() : "down";
            switch (dir) {
                case "up":
                    sx = w / 2; sy = (int) (h * 0.30);
                    ex = w / 2; ey = (int) (h * 0.75);
                    break;
                case "left":
                    sx = (int) (w * 0.80); sy = h / 2;
                    ex = (int) (w * 0.20); ey = h / 2;
                    break;
                case "right":
                    sx = (int) (w * 0.20); sy = h / 2;
                    ex = (int) (w * 0.80); ey = h / 2;
                    break;
                case "down":
                default:
                    sx = w / 2; sy = (int) (h * 0.75);
                    ex = w / 2; ey = (int) (h * 0.30);
                    break;
            }
        }

        boolean ok = dispatchSwipe(sx, sy, ex, ey, Math.max(50, durationMs));
        JSONObject res = new JSONObject();
        res.put("ok", ok);
        res.put("elapsed_ms", System.currentTimeMillis() - t0);
        return res;
    }

    public JSONObject globalAction(String action) throws Exception {
        long t0 = System.currentTimeMillis();
        String a = action != null ? action.toLowerCase() : "";
        int code;
        switch (a) {
            case "back": code = GLOBAL_ACTION_BACK; break;
            case "home": code = GLOBAL_ACTION_HOME; break;
            case "recents": code = GLOBAL_ACTION_RECENTS; break;
            case "notifications": code = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": code = GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "lock_screen":
                code = Build.VERSION.SDK_INT >= 28 ? GLOBAL_ACTION_LOCK_SCREEN : -1;
                break;
            case "screenshot":
                code = Build.VERSION.SDK_INT >= 28 ? GLOBAL_ACTION_TAKE_SCREENSHOT : -1;
                break;
            default:
                code = -1;
        }
        JSONObject res = new JSONObject();
        if (code < 0) {
            res.put("ok", false);
            res.put("error", "Unknown or unsupported global action: " + action);
        } else {
            res.put("ok", performGlobalAction(code));
            res.put("action", a);
        }
        res.put("elapsed_ms", System.currentTimeMillis() - t0);
        return res;
    }

    public JSONObject openAppOrUri(String pkg, String uri) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONObject res = new JSONObject();
        Intent intent = null;
        if (uri != null && !uri.isEmpty()) {
            intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            if (pkg != null && !pkg.isEmpty()) {
                intent.setPackage(pkg);
            }
        } else if (pkg != null && !pkg.isEmpty()) {
            intent = getPackageManager().getLaunchIntentForPackage(pkg);
        }

        if (intent == null) {
            res.put("ok", false);
            res.put("error", "Could not resolve launch intent");
            return res;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        res.put("ok", true);
        res.put("elapsed_ms", System.currentTimeMillis() - t0);
        return res;
    }

    private boolean tryPerformClick(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        AccessibilityNodeInfo parent = node.getParent();
        int depth = 0;
        while (parent != null && depth < 5) {
            if (parent.isClickable()) {
                boolean ok = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                safeRecycle(parent);
                return ok;
            }
            AccessibilityNodeInfo next = parent.getParent();
            safeRecycle(parent);
            parent = next;
            depth++;
        }
        safeRecycle(parent);
        return false;
    }

    private boolean dispatchTap(int x, int y, long durationMs) {
        return dispatchSwipe(x, y, x, y, durationMs);
    }

    private boolean dispatchSwipe(int x1, int y1, int x2, int y2, long durationMs) {
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) {
            path.lineTo(x2, y2);
        }
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, durationMs);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean completed = new AtomicBoolean(false);
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                completed.set(true);
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                completed.set(false);
                latch.countDown();
            }
        }, null);

        if (!accepted) return false;
        try {
            latch.await(2000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        return completed.get();
    }

    private AccessibilityNodeInfo findBestNode(List<AccessibilityNodeInfo> roots, String text, String desc, String rid, String pkg, boolean exact, boolean preferEditable) {
        for (AccessibilityNodeInfo root : roots) {
            if (pkg != null && !pkg.isEmpty()) {
                String rp = csToStr(root.getPackageName());
                if (!pkg.equals(rp)) continue;
            }
            AccessibilityNodeInfo found = findRecursive(root, text, desc, rid, exact, preferEditable, true);
            if (found != null) return found;
        }
        if (!exact) {
            for (AccessibilityNodeInfo root : roots) {
                if (pkg != null && !pkg.isEmpty()) {
                    String rp = csToStr(root.getPackageName());
                    if (!pkg.equals(rp)) continue;
                }
                AccessibilityNodeInfo found = findRecursive(root, text, desc, rid, false, preferEditable, false);
                if (found != null) return found;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findRecursive(AccessibilityNodeInfo node, String text, String desc, String rid, boolean exact, boolean preferEditable, boolean strictPass) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) {
                boolean match = true;
                if (preferEditable && !node.isEditable()) {
                    match = false;
                }
                if (match && rid != null && !rid.isEmpty()) {
                    String nrid = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
                    match = strictPass ? nrid.equals(rid) : nrid.contains(rid);
                }
                if (match && text != null && !text.isEmpty()) {
                    String nt = csToStr(node.getText());
                    String nh = Build.VERSION.SDK_INT >= 26 ? csToStr(node.getHintText()) : "";
                    if (strictPass || exact) {
                        match = nt.equalsIgnoreCase(text) || nh.equalsIgnoreCase(text);
                    } else {
                        String q = text.toLowerCase();
                        match = nt.toLowerCase().contains(q) || nh.toLowerCase().contains(q);
                    }
                }
                if (match && desc != null && !desc.isEmpty()) {
                    String nd = csToStr(node.getContentDescription());
                    if (strictPass || exact) {
                        match = nd.equalsIgnoreCase(desc);
                    } else {
                        match = nd.toLowerCase().contains(desc.toLowerCase());
                    }
                }
                if (match && ((text != null && !text.isEmpty()) || (desc != null && !desc.isEmpty()) || (rid != null && !rid.isEmpty()))) {
                    return AccessibilityNodeInfo.obtain(node);
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    AccessibilityNodeInfo res = findRecursive(child, text, desc, rid, exact, preferEditable, strictPass);
                    if (res != null) return res;
                } finally {
                    safeRecycle(child);
                }
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findFocusedOrFirstEditable(List<AccessibilityNodeInfo> roots, String pkg) {
        AccessibilityNodeInfo firstEditable = null;
        for (AccessibilityNodeInfo root : roots) {
            if (pkg != null && !pkg.isEmpty() && !pkg.equals(csToStr(root.getPackageName()))) {
                continue;
            }
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused != null && focused.isEditable() && focused.isVisibleToUser()) {
                return focused;
            }
            safeRecycle(focused);
            if (firstEditable == null) {
                firstEditable = findFirstEditableRecursive(root);
            }
        }
        return firstEditable;
    }

    private AccessibilityNodeInfo findFirstEditableRecursive(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEditable()) {
            return AccessibilityNodeInfo.obtain(node);
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    AccessibilityNodeInfo res = findFirstEditableRecursive(child);
                    if (res != null) return res;
                } finally {
                    safeRecycle(child);
                }
            }
        }
        return null;
    }

    private static String csToStr(CharSequence cs) {
        return cs != null ? cs.toString() : "";
    }
}
