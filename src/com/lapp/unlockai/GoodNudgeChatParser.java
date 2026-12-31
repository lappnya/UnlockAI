package com.lapp.unlockai;

import android.content.Context;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Structural heuristic chat parser for domestic IM apps inside Samsung Smart Suggestions.
 * Runs exclusively inside com.samsung.android.smartsuggestions — never injects into QQ/WeChat.
 * Uses reflection for @SystemApi ContentCaptureEvent / ViewNode access.
 * Privacy rule: NEVER log message text or chat titles.
 */
final class GoodNudgeChatParser {
    static final String PKG_QQ = "com.tencent.mobileqq";

    private static final String CLASS_CONVERSATION_VIEW =
            "com.samsung.android.smartsuggestions.service.deepscreencapture.screenunderstanding.ConversationView";
    private static final String CLASS_CONVERSATION_MESSAGE =
            "com.samsung.android.smartsuggestions.service.deepscreencapture.screenunderstanding.ConversationMessage";
    private static final String CLASS_PARSER_RESULT =
            "com.samsung.android.smartsuggestions.service.deepscreencapture.screenunderstanding.ParserResult";

    private static final Pattern PATTERN_MEMBER_COUNT = Pattern.compile("^\\(\\d+\\)$");
    private static final Pattern PATTERN_PURE_DIGITS = Pattern.compile("^\\d+$");
    private static final Pattern PATTERN_TIME_SHORT = Pattern.compile("^\\d{1,2}:\\d{2}$");

    private static volatile Class<?> sConvViewCls;
    private static volatile Class<?> sConvMsgCls;
    private static volatile Class<?> sParserResultCls;
    private static volatile Constructor<?> sConvViewCtor;
    private static volatile Constructor<?> sConvMsgCtor;
    private static volatile Constructor<?> sParserResultCtor;
    private static volatile Method sGetViewNodeMethod;
    private static volatile Method sGetAutofillIdMethod;
    private static volatile Method sGetParentAutofillIdMethod;
    private static volatile Method sGetClassNameMethod;
    private static volatile Method sGetIdEntryMethod;
    private static volatile Method sGetTextMethod;
    private static volatile Method sGetLeftMethod;
    private static volatile Method sGetTopMethod;
    private static volatile Method sGetWidthMethod;
    private static volatile Method sGetHeightMethod;
    private static volatile Method sGetVisibilityMethod;

    private static volatile int sLastLogSignature = Integer.MIN_VALUE;

    private GoodNudgeChatParser() {
    }

    private static final class NodeInfo {
        final Object rawViewNode;
        final Object afId;
        final Object parentAfId;
        final String className;
        final String idEntry;
        final String text;
        final int left;
        final int top;
        final int width;
        final int height;
        int absLeft;
        int absTop;
        int absRight;
        int absBottom;

        NodeInfo(
                Object rawViewNode,
                Object afId,
                Object parentAfId,
                String className,
                String idEntry,
                String text,
                int left,
                int top,
                int width,
                int height) {
            this.rawViewNode = rawViewNode;
            this.afId = afId;
            this.parentAfId = parentAfId;
            this.className = className != null ? className : "";
            this.idEntry = idEntry != null ? idEntry : "";
            this.text = text != null ? text : "";
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }
    }

    static Object parseQqConversation(Object parserObj, List<?> events, ClassLoader cl) {
        try {
            ensureClasses(cl);
            Class<?> convViewCls = sConvViewCls;
            Class<?> convMsgCls = sConvMsgCls;
            Class<?> parserResultCls = sParserResultCls;
            if (convViewCls == null || convMsgCls == null || parserResultCls == null) {
                return null;
            }
            if (events == null || events.isEmpty()) {
                logOnceChanged(-1, 0, 0, false);
                return emptyResult(parserResultCls);
            }

            int screenWidth = 1080;
            int screenHeight = 2340;
            float density = 3.0f;
            if (parserObj != null) {
                try {
                    Object ctxObj = XposedHelpers.getObjectField(parserObj, "context");
                    if (ctxObj instanceof Context) {
                        DisplayMetrics dm = ((Context) ctxObj).getResources().getDisplayMetrics();
                        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                            screenWidth = dm.widthPixels;
                            screenHeight = dm.heightPixels;
                        }
                        if (dm.density > 0f) {
                            density = dm.density;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            LinkedHashMap<Object, NodeInfo> nodesById = new LinkedHashMap<>();
            for (Object event : events) {
                if (event == null) {
                    continue;
                }
                Object viewNode = invokeGetViewNode(event);
                if (viewNode == null) {
                    continue;
                }
                initViewNodeMethods(viewNode);
                Object afId = callReflect(sGetAutofillIdMethod, viewNode);
                if (afId == null) {
                    continue;
                }
                Object visObj = callReflect(sGetVisibilityMethod, viewNode);
                int visibility = (visObj instanceof Integer) ? (Integer) visObj : 0;
                if (visibility != 0) {
                    continue;
                }
                Object parentAfId = callReflect(sGetParentAutofillIdMethod, viewNode);
                Object clsObj = callReflect(sGetClassNameMethod, viewNode);
                Object idObj = callReflect(sGetIdEntryMethod, viewNode);
                Object txtObj = callReflect(sGetTextMethod, viewNode);
                int left = toInt(callReflect(sGetLeftMethod, viewNode));
                int top = toInt(callReflect(sGetTopMethod, viewNode));
                int width = toInt(callReflect(sGetWidthMethod, viewNode));
                int height = toInt(callReflect(sGetHeightMethod, viewNode));

                nodesById.put(
                        afId,
                        new NodeInfo(
                                viewNode,
                                afId,
                                parentAfId,
                                clsObj instanceof CharSequence ? clsObj.toString() : "",
                                idObj instanceof CharSequence ? idObj.toString() : "",
                                txtObj instanceof CharSequence ? txtObj.toString() : "",
                                left,
                                top,
                                width,
                                height));
            }

            if (nodesById.isEmpty()) {
                logOnceChanged(-2, 0, 0, false);
                return emptyResult(parserResultCls);
            }

            // Compute absolute screen bounds by walking parentAutofillId up to 50 levels.
            for (NodeInfo node : nodesById.values()) {
                int x = node.left;
                int y = node.top;
                Object parentId = node.parentAfId;
                int depth = 0;
                while (parentId != null && depth < 50) {
                    NodeInfo parent = nodesById.get(parentId);
                    if (parent == null) {
                        break;
                    }
                    x += parent.left;
                    y += parent.top;
                    parentId = parent.parentAfId;
                    depth++;
                }
                node.absLeft = x;
                node.absTop = y;
                node.absRight = x + node.width;
                node.absBottom = y + node.height;
            }

            // Chat room guard: require QQ chat input box (or emo_btn + fun_btn pair).
            NodeInfo inputNode = null;
            boolean hasEmoBtn = false;
            boolean hasFunBtn = false;
            for (NodeInfo node : nodesById.values()) {
                if ("input".equals(node.idEntry) && node.className.contains("EditText")) {
                    inputNode = node;
                } else if ("emo_btn".equals(node.idEntry)) {
                    hasEmoBtn = true;
                } else if ("fun_btn".equals(node.idEntry)) {
                    hasFunBtn = true;
                }
            }
            if (inputNode == null && !(hasEmoBtn && hasFunBtn)) {
                logOnceChanged(0, 0, 0, false);
                return emptyResult(parserResultCls);
            }
            int inputTop = (inputNode != null && inputNode.absTop > screenHeight / 2)
                    ? inputNode.absTop
                    : (int) (screenHeight * 0.85f);

            // Extract chat title from header band (leftmost non-count TextView).
            int headerMinTop = (int) (screenHeight * 0.02f);
            int headerMaxBottom = (int) (screenHeight * 0.15f);
            int headerMinLeft = (int) (screenWidth * 0.08f);
            int headerMaxLeft = (int) (screenWidth * 0.70f);
            NodeInfo titleNode = null;
            for (NodeInfo node : nodesById.values()) {
                if (!isPlainTextView(node)) {
                    continue;
                }
                String trimmed = node.text.trim();
                if (trimmed.isEmpty() || "ivTitleBtnLeft".equals(node.idEntry)) {
                    continue;
                }
                if (PATTERN_MEMBER_COUNT.matcher(trimmed).matches()
                        || PATTERN_PURE_DIGITS.matcher(trimmed).matches()) {
                    continue;
                }
                if (node.width <= 0 || node.height <= 0) {
                    continue;
                }
                if (node.absTop >= headerMinTop
                        && node.absBottom <= headerMaxBottom
                        && node.absLeft >= headerMinLeft
                        && node.absLeft < headerMaxLeft) {
                    if (titleNode == null || node.absLeft < titleNode.absLeft) {
                        titleNode = node;
                    }
                }
            }
            if (titleNode == null) {
                logOnceChanged(0, 0, 0, false);
                return emptyResult(parserResultCls);
            }

            int chatTop = Math.max(titleNode.absBottom + 8, (int) (screenHeight * 0.09f));
            int chatBottom = Math.max(chatTop + 1, inputTop - 4);
            int minBadgeHeight = (int) (22 * density);

            // Check whether QQ message row containers (id=root) are present inside chat area.
            boolean hasRootContainers = false;
            for (NodeInfo node : nodesById.values()) {
                if ("root".equals(node.idEntry)
                        && node.absBottom > chatTop
                        && node.absTop < chatBottom) {
                    hasRootContainers = true;
                    break;
                }
            }

            List<NodeInfo> selectedNodes = new ArrayList<>();
            if (hasRootContainers) {
                Map<Object, List<NodeInfo>> groupedByRoot = new HashMap<>();
                for (NodeInfo node : nodesById.values()) {
                    if (!isPlainTextView(node)) {
                        continue;
                    }
                    String trimmed = node.text.trim();
                    if (trimmed.isEmpty() || node.width <= 0 || node.height <= 0) {
                        continue;
                    }
                    if (node.absTop < chatTop || node.absBottom > chatBottom) {
                        continue;
                    }
                    NodeInfo rootAncestor = findNearestRootAncestor(node, nodesById);
                    if (rootAncestor == null) {
                        continue;
                    }
                    List<NodeInfo> group = groupedByRoot.get(rootAncestor.afId);
                    if (group == null) {
                        group = new ArrayList<>();
                        groupedByRoot.put(rootAncestor.afId, group);
                    }
                    group.add(node);
                }

                for (List<NodeInfo> group : groupedByRoot.values()) {
                    NodeInfo best = null;
                    for (NodeInfo cand : group) {
                        if (best == null
                                || cand.absBottom > best.absBottom
                                || (cand.absBottom == best.absBottom
                                        && (long) cand.width * cand.height
                                                > (long) best.width * best.height)) {
                            best = cand;
                        }
                    }
                    if (best == null) {
                        continue;
                    }
                    if (group.size() > 1 && best.height < minBadgeHeight) {
                        continue;
                    }
                    if (!isNoiseSystemText(best, screenWidth)) {
                        selectedNodes.add(best);
                    }
                }
            } else {
                for (NodeInfo node : nodesById.values()) {
                    if (!isPlainTextView(node)) {
                        continue;
                    }
                    String trimmed = node.text.trim();
                    if (trimmed.isEmpty() || node.width <= 0 || node.height <= 0) {
                        continue;
                    }
                    if (node.absTop < chatTop || node.absBottom > chatBottom) {
                        continue;
                    }
                    if (node.height < minBadgeHeight) {
                        continue;
                    }
                    int distLeft = Math.max(0, node.absLeft);
                    int distRight = Math.max(0, screenWidth - node.absRight);
                    if (Math.abs(distLeft - distRight) < screenWidth * 0.08f) {
                        continue;
                    }
                    if (!isNoiseSystemText(node, screenWidth)) {
                        selectedNodes.add(node);
                    }
                }
            }

            selectedNodes.sort(Comparator.comparingInt(n -> n.absTop));

            List<Object> messages = new ArrayList<>(selectedNodes.size());
            int sentCount = 0;
            int recvCount = 0;
            for (NodeInfo node : selectedNodes) {
                int distLeft = Math.max(0, node.absLeft);
                int distRight = Math.max(0, screenWidth - node.absRight);
                boolean sent = distRight < distLeft;
                if (sent) {
                    sentCount++;
                } else {
                    recvCount++;
                }
                Object msgObj = sConvMsgCtor.newInstance(
                        PKG_QQ,
                        node.text.trim(),
                        sent,
                        node.absTop,
                        node.absBottom,
                        node.afId,
                        false,
                        false);
                messages.add(msgObj);
            }

            Object titleView = sConvViewCtor.newInstance(titleNode.rawViewNode);
            Rect threadRect = new Rect(0, chatTop, screenWidth, chatBottom);
            logOnceChanged(messages.size(), sentCount, recvCount, true);
            return sParserResultCtor.newInstance(titleView, messages, threadRect);
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeChatParser: parseQqConversation failed", t);
            return null;
        }
    }

    private static NodeInfo findNearestRootAncestor(
            NodeInfo node, Map<Object, NodeInfo> nodesById) {
        Object parentId = node.parentAfId;
        int depth = 0;
        while (parentId != null && depth < 50) {
            NodeInfo parent = nodesById.get(parentId);
            if (parent == null) {
                return null;
            }
            if ("root".equals(parent.idEntry)) {
                return parent;
            }
            parentId = parent.parentAfId;
            depth++;
        }
        return null;
    }

    private static boolean isPlainTextView(NodeInfo node) {
        return node.className.endsWith("TextView")
                && !node.className.contains("EditText")
                && !node.className.contains("Button");
    }

    private static boolean isNoiseSystemText(NodeInfo node, int screenWidth) {
        String trimmed = node.text.trim();
        if (PATTERN_TIME_SHORT.matcher(trimmed).matches()) {
            return true;
        }
        int distLeft = Math.max(0, node.absLeft);
        int distRight = Math.max(0, screenWidth - node.absRight);
        boolean centeredOrFull =
                node.width > screenWidth * 0.85f
                        || Math.abs(distLeft - distRight) < screenWidth * 0.08f;
        if (centeredOrFull
                && (trimmed.contains("撤回了一条消息")
                        || trimmed.contains("加入了群聊")
                        || trimmed.contains("邀请")
                        || trimmed.contains("拍了拍"))) {
            return true;
        }
        return false;
    }

    private static Object emptyResult(Class<?> parserResultCls) {
        try {
            return sParserResultCtor.newInstance(null, Collections.emptyList(), null);
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeChatParser: emptyResult failed", t);
            return null;
        }
    }

    private static void logOnceChanged(int total, int sent, int recv, boolean hasTitle) {
        int sig = ((total + 10) * 1_000_000) + (sent * 1_000) + (recv * 2) + (hasTitle ? 1 : 0);
        if (sig != sLastLogSignature) {
            sLastLogSignature = sig;
            if (total >= 0) {
                HookEntry.logI(
                        "GoodNudgeChatParser: QQ parsed msgs="
                                + total
                                + " (sent="
                                + sent
                                + ", recv="
                                + recv
                                + ", hasTitle="
                                + hasTitle
                                + ")");
            }
        }
    }

    private static void ensureClasses(ClassLoader cl) {
        if (sParserResultCtor != null && sConvMsgCtor != null && sConvViewCtor != null) {
            return;
        }
        Class<?> convViewCls = XposedHelpers.findClassIfExists(CLASS_CONVERSATION_VIEW, cl);
        Class<?> convMsgCls = XposedHelpers.findClassIfExists(CLASS_CONVERSATION_MESSAGE, cl);
        Class<?> parserResultCls = XposedHelpers.findClassIfExists(CLASS_PARSER_RESULT, cl);
        if (convViewCls == null || convMsgCls == null || parserResultCls == null) {
            return;
        }
        Constructor<?> viewCtor = null;
        for (Constructor<?> c : convViewCls.getDeclaredConstructors()) {
            if (c.getParameterCount() == 1) {
                c.setAccessible(true);
                viewCtor = c;
                break;
            }
        }
        Constructor<?> msgCtor = null;
        for (Constructor<?> c : convMsgCls.getDeclaredConstructors()) {
            if (c.getParameterCount() == 8) {
                c.setAccessible(true);
                msgCtor = c;
                break;
            }
        }
        Constructor<?> resCtor = null;
        for (Constructor<?> c : parserResultCls.getDeclaredConstructors()) {
            if (c.getParameterCount() == 3) {
                c.setAccessible(true);
                resCtor = c;
                break;
            }
        }
        if (viewCtor == null || msgCtor == null || resCtor == null) {
            return;
        }
        sConvViewCls = convViewCls;
        sConvMsgCls = convMsgCls;
        sParserResultCls = parserResultCls;
        sConvViewCtor = viewCtor;
        sConvMsgCtor = msgCtor;
        sParserResultCtor = resCtor;
    }

    private static Object invokeGetViewNode(Object event) {
        Method m = sGetViewNodeMethod;
        if (m == null) {
            try {
                m = event.getClass().getMethod("getViewNode");
                sGetViewNodeMethod = m;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return callReflect(m, event);
    }

    private static void initViewNodeMethods(Object viewNode) {
        if (sGetAutofillIdMethod != null) {
            return;
        }
        Class<?> cls = viewNode.getClass();
        sGetAutofillIdMethod = findNoArgMethod(cls, "getAutofillId");
        sGetParentAutofillIdMethod = findNoArgMethod(cls, "getParentAutofillId");
        sGetClassNameMethod = findNoArgMethod(cls, "getClassName");
        sGetIdEntryMethod = findNoArgMethod(cls, "getIdEntry");
        sGetTextMethod = findNoArgMethod(cls, "getText");
        sGetLeftMethod = findNoArgMethod(cls, "getLeft");
        sGetTopMethod = findNoArgMethod(cls, "getTop");
        sGetWidthMethod = findNoArgMethod(cls, "getWidth");
        sGetHeightMethod = findNoArgMethod(cls, "getHeight");
        sGetVisibilityMethod = findNoArgMethod(cls, "getVisibility");
    }

    private static Method findNoArgMethod(Class<?> cls, String name) {
        try {
            return cls.getMethod(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object callReflect(Method m, Object target) {
        if (m == null || target == null) {
            return null;
        }
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int toInt(Object obj) {
        return (obj instanceof Integer) ? (Integer) obj : 0;
    }
}
