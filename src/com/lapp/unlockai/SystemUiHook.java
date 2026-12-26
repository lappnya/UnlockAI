package com.lapp.unlockai;

import android.app.Notification;
import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.AnimationDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ImageSpan;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class SystemUiHook {
    private static final int SPARKLE_ANIM_DRAWABLE_ID = 0x7e080baa;
    private static final int MESSAGING_TEXT_ID = 0x01020438;
    private static final String CLS_NOTIFICATION_ENTRY =
            "com.android.systemui.statusbar.notification.collection.NotificationEntry";
    private static final String CLS_EXPANDABLE_ROW =
            "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow";
    private static final Object REFLECT_MISSING = new Object();
    private static final ConcurrentHashMap<String, Object> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> METHOD_CACHE = new ConcurrentHashMap<>();
    private static volatile int cachedSparkleDrawableId = 0;
    private static volatile int cachedMessagingTextId = 0;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Map<TextView, Drawable.Callback> CALLBACK_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<TextView, OriginalTextState> ORIG_TEXT_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<AnimationDrawable, Boolean> STARTED_SPARKLES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static int cachedInternalTextId = 0;

    private static final class OriginalTextState {
        final CharSequence text;
        final int maxLines;

        OriginalTextState(CharSequence text, int maxLines) {
            this.text = text;
            this.maxLines = maxLines;
        }
    }

    private static final class WeakTextViewCallback implements Drawable.Callback {
        private final WeakReference<TextView> tvRef;

        WeakTextViewCallback(TextView tv) {
            this.tvRef = new WeakReference<>(tv);
        }

        private void cleanupDetachedDrawable(Drawable who) {
            if (who == null) {
                return;
            }
            if (who instanceof AnimationDrawable) {
                ((AnimationDrawable) who).stop();
            }
            who.setCallback(null);
            MAIN_HANDLER.removeCallbacksAndMessages(who);
        }

        @Override
        public void invalidateDrawable(Drawable who) {
            try {
                TextView tv = tvRef.get();
                if (tv != null) {
                    tv.invalidate();
                } else {
                    cleanupDetachedDrawable(who);
                }
            } catch (Throwable t) {
                HookEntry.logE("WeakTextViewCallback.invalidateDrawable failed", t);
            }
        }

        @Override
        public void scheduleDrawable(Drawable who, Runnable what, long when) {
            try {
                if (tvRef.get() != null) {
                    MAIN_HANDLER.postAtTime(what, who, when);
                } else {
                    cleanupDetachedDrawable(who);
                }
            } catch (Throwable t) {
                HookEntry.logE("WeakTextViewCallback.scheduleDrawable failed", t);
            }
        }

        @Override
        public void unscheduleDrawable(Drawable who, Runnable what) {
            try {
                MAIN_HANDLER.removeCallbacks(what, who);
            } catch (Throwable t) {
                HookEntry.logE("WeakTextViewCallback.unscheduleDrawable failed", t);
            }
        }
    }

    private SystemUiHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"com.android.systemui".equals(lpparam.processName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;

        // 1. Enable SettingsHelper.isEnableSummarize() in memory
        try {
            Class<?> settingsHelperCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.util.SettingsHelper", cl);
            if (settingsHelperCls != null) {
                XposedHelpers.findAndHookMethod(settingsHelperCls, "isEnableSummarize", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            param.setResult(Boolean.TRUE);
                        } catch (Throwable t) {
                            HookEntry.logE("SettingsHelper.isEnableSummarize hook failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("SystemUI SettingsHelper hook init failed", t);
        }

        final Class<?> rowCls = XposedHelpers.findClassIfExists(CLS_EXPANDABLE_ROW, cl);
        final Class<?> entryCls = XposedHelpers.findClassIfExists(CLS_NOTIFICATION_ENTRY, cl);
        Class<?> entryAdapterTmp = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.notification.row.entryadapter.EntryAdapter", cl);
        if (entryAdapterTmp == null) {
            entryAdapterTmp = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.collection.EntryAdapter", cl);
        }
        final Class<?> entryAdapterCls = entryAdapterTmp;

        // 2A & 2B. Prepare Builder placeholder text & inject live sparkle after inflation
        try {
            XC_MethodHook builderHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null) {
                            return;
                        }
                        Object entry = null;
                        Object entryAdapter = null;
                        Object row = null;
                        Object builderObj = null;
                        for (Object arg : param.args) {
                            if (arg == null) {
                                continue;
                            }
                            if (arg instanceof Notification.Builder) {
                                builderObj = arg;
                            } else if (isExpandableNotificationRow(arg, rowCls)) {
                                row = arg;
                            } else if (isNotificationEntry(arg, entryCls)) {
                                entry = arg;
                            } else if (isEntryAdapter(arg, entryAdapterCls)) {
                                entryAdapter = arg;
                            }
                        }
                        prepareBuilderForSummary(entry, entryAdapter, row, builderObj);
                    } catch (Throwable t) {
                        HookEntry.logE("Builder summary prepare failed", t);
                    }
                }
            };

            Class<?> companionCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderImpl$Companion",
                    cl);
            if (companionCls != null) {
                XposedBridge.hookAllMethods(companionCls, "access$beginInflationAsync", builderHook);
                XposedBridge.hookAllMethods(companionCls, "finishIfDone", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!Boolean.TRUE.equals(param.getResult()) || param.args == null) {
                                return;
                            }
                            Object entry = null;
                            Object entryAdapter = null;
                            Object row = null;
                            for (Object arg : param.args) {
                                if (arg == null) {
                                    continue;
                                }
                                if (isExpandableNotificationRow(arg, rowCls)) {
                                    row = arg;
                                } else if (isNotificationEntry(arg, entryCls)) {
                                    entry = arg;
                                } else if (isEntryAdapter(arg, entryAdapterCls)) {
                                    entryAdapter = arg;
                                }
                            }
                            if (row == null) {
                                return;
                            }
                            if (refreshParentGroupForRow(row, cl, "finishIfDone")) {
                                return;
                            }
                            String summary = getSummaryFromEntry(entry);
                            if (TextUtils.isEmpty(summary) && entryAdapter != null) {
                                summary = getSummaryFromEntryAdapter(entryAdapter);
                            }
                            if (TextUtils.isEmpty(summary)) {
                                summary = getSummaryFromRow(row);
                            }
                            if (TextUtils.isEmpty(summary)) {
                                restoreOriginalOnRow(row, "finishIfDone/noSummary");
                                return;
                            }
                            applySparkleToRow(row, summary, cl, "finishIfDone");
                        } catch (Throwable t) {
                            HookEntry.logE("finishIfDone after failed", t);
                        }
                    }
                });
            }

            Class<?> binderCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderImpl", cl);
            if (binderCls != null) {
                XposedBridge.hookAllMethods(binderCls, "inflateNotificationViews", builderHook);
            }
        } catch (Throwable t) {
            HookEntry.logE("SystemUI ContentBinder hooks init failed", t);
        }

        // Secondary guards on NotificationContentView child setters
        try {
            Class<?> contentViewCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.row.NotificationContentView", cl);
            if (contentViewCls != null) {
                XC_MethodHook childViewHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            View childView = param.args != null && param.args.length > 0 && param.args[0] instanceof View
                                    ? (View) param.args[0]
                                    : null;
                            if (childView == null || hasMessagingText(childView)) {
                                return;
                            }
                            Object row = XposedHelpers.getObjectField(param.thisObject, "mContainingNotification");
                            if (refreshParentGroupForRow(row, cl, "contentView")) {
                                return;
                            }
                            String summary = getSummaryFromRow(row);
                            if (TextUtils.isEmpty(summary)) {
                                restoreOriginalOnRow(row, "finishIfDone/noSummary");
                                return;
                            }
                            TextView tv = findSummaryTextView(childView, summary);
                            if (tv != null) {
                                cacheOriginalIfNeeded(tv, summary);
                                tv.setMaxLines(Math.max(3, tv.getMaxLines()));
                                applySparkleToLiveTextView(getRowContext(row), tv, summary, cl, "contentView");
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("NotificationContentView child hook failed", t);
                        }
                    }
                };
                XposedHelpers.findAndHookMethod(contentViewCls, "setContractedChild", View.class, childViewHook);
                XposedHelpers.findAndHookMethod(contentViewCls, "setHeadsUpChild", View.class, childViewHook);

                XposedBridge.hookAllMethods(contentViewCls, "setSingleLineView", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object hnv = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                            if (hnv == null) {
                                return;
                            }
                            Object row = XposedHelpers.getObjectField(param.thisObject, "mContainingNotification");
                            if (refreshParentGroupForRow(row, cl, "setSingleLineView")) {
                                return;
                            }
                            String summary = getSummaryFromRow(row);
                            if (TextUtils.isEmpty(summary)) {
                                restoreOriginalOnRow(row, "finishIfDone/noSummary");
                                return;
                            }
                            Object tvObj = XposedHelpers.getObjectField(hnv, "mTextView");
                            if (tvObj instanceof TextView) {
                                TextView tv = (TextView) tvObj;
                                cacheOriginalIfNeeded(tv, summary);
                                applySparkleToLiveTextView(getRowContext(row), tv, summary, cl, "setSingleLineView");
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("NotificationContentView.setSingleLineView hook failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("SystemUI NotificationContentView hooks init failed", t);
        }

        // 2C & 2D. Stacked group collapse/expand switching & sparkle animation replay
        try {
            Class<?> containerCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.stack.NotificationChildrenContainer", cl);

            if (containerCls != null) {
                XposedHelpers.findAndHookMethod(containerCls, "setChildrenExpanded", boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object exp = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                                    refreshChildrenContainer(param.thisObject, cl, "setChildrenExpanded(" + exp + ")");
                                } catch (Throwable t) {
                                    HookEntry.logE("setChildrenExpanded after failed", t);
                                }
                            }
                        });

                XposedHelpers.findAndHookMethod(containerCls, "updateChildrenAppearance",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    refreshChildrenContainer(param.thisObject, cl, "updateChildrenAppearance");
                                } catch (Throwable t) {
                                    HookEntry.logE("updateChildrenAppearance after failed", t);
                                }
                            }
                        });

                XposedBridge.hookAllMethods(containerCls, "removeNotification", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            refreshChildrenContainer(param.thisObject, cl, "removeNotification");
                        } catch (Throwable t) {
                            HookEntry.logE("removeNotification after failed", t);
                        }
                    }
                });
            }

            if (rowCls != null) {
                XposedBridge.hookAllMethods(rowCls, "addChildNotification", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object container = XposedHelpers.getObjectField(param.thisObject, "mChildrenContainer");
                            if (container != null) {
                                refreshChildrenContainer(container, cl, "addChildNotification");
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("addChildNotification after failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("SystemUI group container hooks init failed", t);
        }

        try {
            if (rowCls != null) {
                XposedBridge.hookAllMethods(rowCls, "summarizeIconAnimationStart", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (refreshParentGroupForRow(param.thisObject, cl, "animStart")) {
                                return;
                            }
                            if (!rowHasSummarization(param.thisObject)) {
                                return;
                            }
                            String summary = getSummaryFromRow(param.thisObject);
                            if (!TextUtils.isEmpty(summary)) {
                                applySparkleToRow(param.thisObject, summary, cl, "animStart");
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("summarizeIconAnimationStart after failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("SystemUI animStart hook init failed", t);
        }
    }

    private static void prepareBuilderForSummary(
            Object entry, Object entryAdapter, Object row, Object builderObj) {
        if ((entry == null && entryAdapter == null && row == null)
                || !(builderObj instanceof Notification.Builder)) {
            return;
        }
        try {
            StatusBarNotification sbn = resolveSbn(entry, entryAdapter, row);
            if (sbn != null && sbn.isGroup()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        String summary = getSummaryFromEntry(entry);
        if (TextUtils.isEmpty(summary) && entryAdapter != null) {
            summary = getSummaryFromEntryAdapter(entryAdapter);
        }
        if (TextUtils.isEmpty(summary) && row != null) {
            summary = getSummaryFromRow(row);
        }
        if (TextUtils.isEmpty(summary)) {
            return;
        }
        Notification.Builder builder = (Notification.Builder) builderObj;
        Object style = XposedHelpers.callMethod(builder, "getStyle");
        if (style instanceof Notification.MessagingStyle) {
            return;
        }
        Bundle extras = builder.getExtras();
        if (extras != null) {
            CharSequence origText = extras.getCharSequence(Notification.EXTRA_TEXT);
            CharSequence origBigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (style == null && origText != null && origText.length() > 0 && !summary.contentEquals(origText)) {
                CharSequence bigContent = (origBigText != null && origBigText.length() > 0)
                        ? origBigText
                        : origText;
                builder.setStyle(new Notification.BigTextStyle().bigText(bigContent));
                extras.putCharSequence(Notification.EXTRA_BIG_TEXT, bigContent);
            } else if (style instanceof Notification.BigTextStyle
                    && (origBigText == null || origBigText.length() == 0)
                    && origText != null && origText.length() > 0
                    && !summary.contentEquals(origText)) {
                ((Notification.BigTextStyle) style).bigText(origText);
                extras.putCharSequence(Notification.EXTRA_BIG_TEXT, origText);
            }
        }
    }

    private static boolean refreshParentGroupForRow(Object row, ClassLoader cl, String source) {
        if (row == null) {
            return false;
        }
        try {
            if (isRowChildInGroup(row)) {
                Object parent = getFieldOrNull(row, "mNotificationParent");
                Object container = parent != null
                        ? getFieldOrNull(parent, "mChildrenContainer")
                        : null;
                if (container != null) {
                    refreshChildrenContainer(container, cl, source);
                    return true;
                }
            }
            if (isRowSummaryWithChildren(row)) {
                Object container = getFieldOrNull(row, "mChildrenContainer");
                if (container != null) {
                    refreshChildrenContainer(container, cl, source + "Parent");
                    return true;
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("refreshParentGroupForRow failed", t);
        }
        return false;
    }

    private static void refreshChildrenContainer(Object container, ClassLoader cl, String source) {
        if (container == null) {
            return;
        }
        try {
            boolean expanded = XposedHelpers.getBooleanField(container, "mChildrenExpanded");
            Object childrenObj = XposedHelpers.getObjectField(container, "mAttachedChildren");
            if (!(childrenObj instanceof List<?>)) {
                return;
            }
            List<?> children = (List<?>) childrenObj;
            if (children.isEmpty()) {
                return;
            }
            Object firstChild = null;
            try {
                firstChild = XposedHelpers.callMethod(container, "getFirstChild");
            } catch (Throwable ignored) {
            }
            if (firstChild == null) {
                firstChild = children.get(0);
            }

            String groupSummary = getSummaryFromRow(firstChild);
            if (TextUtils.isEmpty(groupSummary)) {
                for (Object child : children) {
                    String s = getSummaryFromRow(child);
                    if (!TextUtils.isEmpty(s)) {
                        groupSummary = s;
                        break;
                    }
                }
            }

            for (Object child : children) {
                if (child == null) {
                    continue;
                }
                if (expanded) {
                    restoreOriginalOnRow(child, source + "/expanded");
                } else if (child == firstChild && !TextUtils.isEmpty(groupSummary)) {
                    applyGroupSummaryToTopChild(child, groupSummary, cl, source + "/collapsedTop");
                } else {
                    restoreOriginalOnRow(child, source + "/collapsedOther");
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("refreshChildrenContainer failed", t);
        }
    }

    private static void applyGroupSummaryToTopChild(
            Object childRow, String summary, ClassLoader cl, String source) {
        if (childRow == null || TextUtils.isEmpty(summary)) {
            return;
        }
        Context sysUiCtx = getRowContext(childRow);
        Object privateLayout = XposedHelpers.getObjectField(childRow, "mPrivateLayout");
        if (privateLayout == null) {
            privateLayout = XposedHelpers.callMethod(childRow, "getShowingLayout");
        }
        if (privateLayout == null) {
            return;
        }
        Object contracted = XposedHelpers.getObjectField(privateLayout, "mContractedChild");
        if (contracted instanceof View && !hasMessagingText((View) contracted)) {
            TextView tv = findSummaryTextView((View) contracted, summary);
            if (tv != null) {
                cacheOriginalIfNeeded(tv, summary);
                tv.setMaxLines(Math.max(3, tv.getMaxLines()));
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/contracted");
            }
        }
        Object headsUp = XposedHelpers.getObjectField(privateLayout, "mHeadsUpChild");
        if (headsUp instanceof View && !hasMessagingText((View) headsUp)) {
            TextView tv = findSummaryTextView((View) headsUp, summary);
            if (tv != null) {
                cacheOriginalIfNeeded(tv, summary);
                tv.setMaxLines(Math.max(3, tv.getMaxLines()));
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/headsUp");
            }
        }
        Object singleLine = XposedHelpers.getObjectField(privateLayout, "mSingleLineView");
        if (singleLine != null) {
            Object tvObj = XposedHelpers.getObjectField(singleLine, "mTextView");
            if (tvObj instanceof TextView) {
                TextView tv = (TextView) tvObj;
                cacheOriginalIfNeeded(tv, summary);
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/singleLine");
            }
        }
    }

    private static void restoreOriginalOnRow(Object childRow, String source) {
        if (childRow == null) {
            return;
        }
        Object privateLayout = XposedHelpers.getObjectField(childRow, "mPrivateLayout");
        if (privateLayout == null) {
            privateLayout = XposedHelpers.callMethod(childRow, "getShowingLayout");
        }
        if (privateLayout == null) {
            return;
        }
        Object contracted = XposedHelpers.getObjectField(privateLayout, "mContractedChild");
        if (contracted instanceof View && !hasMessagingText((View) contracted)) {
            TextView tv = findSparkledTextView((View) contracted);
            restoreTextViewIfSparkled(tv, childRow, source + "/contracted");
        }
        Object headsUp = XposedHelpers.getObjectField(privateLayout, "mHeadsUpChild");
        if (headsUp instanceof View && !hasMessagingText((View) headsUp)) {
            TextView tv = findSparkledTextView((View) headsUp);
            restoreTextViewIfSparkled(tv, childRow, source + "/headsUp");
        }
        Object singleLine = XposedHelpers.getObjectField(privateLayout, "mSingleLineView");
        if (singleLine != null) {
            Object tvObj = XposedHelpers.getObjectField(singleLine, "mTextView");
            if (tvObj instanceof TextView) {
                restoreTextViewIfSparkled((TextView) tvObj, childRow, source + "/singleLine");
            }
        }
    }

    private static void cacheOriginalIfNeeded(TextView tv, String summary) {
        if (tv == null || hasAnySparkleSpan(tv)) {
            return;
        }
        CharSequence current = tv.getText();
        if (!TextUtils.isEmpty(summary) && current != null && summary.contentEquals(current)) {
            OriginalTextState existing = ORIG_TEXT_CACHE.get(tv);
            int origMaxLines = existing != null ? existing.maxLines : tv.getMaxLines();
            ORIG_TEXT_CACHE.put(tv, new OriginalTextState(null, origMaxLines));
            return;
        }
        ORIG_TEXT_CACHE.put(tv, new OriginalTextState(current, tv.getMaxLines()));
    }

    private static void restoreTextViewIfSparkled(TextView tv, Object row, String source) {
        if (tv == null || !hasAnySparkleSpan(tv)) {
            return;
        }
        stopSparkleAnimationOnTextView(tv);
        OriginalTextState st = ORIG_TEXT_CACHE.get(tv);
        if (st != null) {
            tv.setMaxLines(st.maxLines);
            if (st.text != null) {
                tv.setText(st.text);
                return;
            }
        }
        CharSequence fallback = getOriginalTextFromRow(row);
        if (fallback != null) {
            tv.setText(fallback);
        }
    }

    private static TextView findSparkledTextView(View root) {
        TextView direct = findSummaryTextView(root, null);
        if (direct != null && hasAnySparkleSpan(direct)) {
            return direct;
        }
        return findSparkledTextViewRecursive(root);
    }

    private static TextView findSparkledTextViewRecursive(View view) {
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            if (hasAnySparkleSpan(tv)) {
                return tv;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView found = findSparkledTextViewRecursive(vg.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void stopSparkleAnimationOnTextView(TextView tv) {
        if (tv == null) {
            return;
        }
        CharSequence text = tv.getText();
        if (!(text instanceof Spanned)) {
            return;
        }
        Spanned sp = (Spanned) text;
        ImageSpan[] spans = sp.getSpans(0, sp.length(), ImageSpan.class);
        if (spans == null) {
            return;
        }
        for (ImageSpan span : spans) {
            Drawable d = span.getDrawable();
            if (d instanceof AnimationDrawable) {
                ((AnimationDrawable) d).stop();
                d.setCallback(null);
                MAIN_HANDLER.removeCallbacksAndMessages(d);
            }
        }
    }

    private static CharSequence getOriginalTextFromRow(Object row) {
        try {
            StatusBarNotification sbn = resolveSbn(null, null, row);
            if (sbn != null && sbn.getNotification() != null && sbn.getNotification().extras != null) {
                Bundle extras = sbn.getNotification().extras;
                CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
                if (!TextUtils.isEmpty(text)) {
                    return text;
                }
                CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                if (!TextUtils.isEmpty(bigText)) {
                    return bigText;
                }
                CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (lines != null && lines.length > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (CharSequence line : lines) {
                        if (!TextUtils.isEmpty(line)) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(line);
                        }
                    }
                    if (sb.length() > 0) {
                        return sb.toString();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean hasAnySparkleSpan(TextView tv) {
        if (tv == null) {
            return false;
        }
        CharSequence text = tv.getText();
        if (text instanceof Spanned) {
            Spanned sp = (Spanned) text;
            ImageSpan[] spans = sp.getSpans(0, sp.length(), ImageSpan.class);
            if (spans != null) {
                for (ImageSpan span : spans) {
                    if (span.getDrawable() instanceof AnimationDrawable) {
                        return true;
                    }
                }
            }
        }
        return text != null && text.toString().startsWith("\u2728 ");
    }

    private static Context getRowContext(Object row) {
        return (row instanceof View) ? ((View) row).getContext() : null;
    }

    private static void applySparkleToRow(Object row, String summary, ClassLoader cl, String source) {
        if (row == null || TextUtils.isEmpty(summary)) {
            return;
        }
        Context sysUiCtx = getRowContext(row);
        Object privateLayout = XposedHelpers.getObjectField(row, "mPrivateLayout");
        if (privateLayout == null) {
            privateLayout = XposedHelpers.callMethod(row, "getShowingLayout");
        }
        if (privateLayout == null) {
            return;
        }
        Object contracted = XposedHelpers.getObjectField(privateLayout, "mContractedChild");
        if (contracted instanceof View && !hasMessagingText((View) contracted)) {
            TextView tv = findSummaryTextView((View) contracted, summary);
            if (tv != null) {
                cacheOriginalIfNeeded(tv, summary);
                tv.setMaxLines(Math.max(3, tv.getMaxLines()));
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/contracted");
            }
        }
        Object headsUp = XposedHelpers.getObjectField(privateLayout, "mHeadsUpChild");
        if (headsUp instanceof View && !hasMessagingText((View) headsUp)) {
            TextView tv = findSummaryTextView((View) headsUp, summary);
            if (tv != null) {
                cacheOriginalIfNeeded(tv, summary);
                tv.setMaxLines(Math.max(3, tv.getMaxLines()));
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/headsUp");
            }
        }
        Object singleLine = XposedHelpers.getObjectField(privateLayout, "mSingleLineView");
        if (singleLine != null) {
            Object tvObj = XposedHelpers.getObjectField(singleLine, "mTextView");
            if (tvObj instanceof TextView) {
                TextView tv = (TextView) tvObj;
                cacheOriginalIfNeeded(tv, summary);
                applySparkleToLiveTextView(sysUiCtx, tv, summary, cl, source + "/singleLine");
            }
        }
    }

    private static boolean isExpandableNotificationRow(Object obj, Class<?> rowCls) {
        if (obj == null) {
            return false;
        }
        if (rowCls != null) {
            return rowCls.isInstance(obj);
        }
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (CLS_EXPANDABLE_ROW.equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNotificationEntry(Object obj, Class<?> entryCls) {
        if (obj == null) {
            return false;
        }
        if (entryCls != null) {
            return entryCls.isInstance(obj);
        }
        return CLS_NOTIFICATION_ENTRY.equals(obj.getClass().getName());
    }

    private static boolean isEntryAdapter(Object obj, Class<?> entryAdapterCls) {
        if (obj == null) {
            return false;
        }
        if (entryAdapterCls != null && entryAdapterCls.isInstance(obj)) {
            return true;
        }
        Class<?> cls = obj.getClass();
        if (cls.getSimpleName().contains("EntryAdapter")) {
            return true;
        }
        for (Class<?> iface : cls.getInterfaces()) {
            if ("EntryAdapter".equals(iface.getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    private static Object getFieldOrNull(Object target, String fieldName) {
        if (target == null || fieldName == null) {
            return null;
        }
        Class<?> cls = target.getClass();
        String key = cls.getName() + "#" + fieldName;
        Object cached = FIELD_CACHE.get(key);
        if (cached == null) {
            Field found = null;
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    found = c.getDeclaredField(fieldName);
                    found.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
            cached = found != null ? found : REFLECT_MISSING;
            FIELD_CACHE.putIfAbsent(key, cached);
        }
        if (cached == REFLECT_MISSING) {
            return null;
        }
        try {
            return ((Field) cached).get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object callZeroArgMethodOrNull(Object target, String methodName) {
        if (target == null || methodName == null) {
            return null;
        }
        Class<?> cls = target.getClass();
        String key = cls.getName() + "#" + methodName;
        Object cached = METHOD_CACHE.get(key);
        if (cached == null) {
            Method found = null;
            try {
                found = cls.getMethod(methodName);
                found.setAccessible(true);
            } catch (NoSuchMethodException ignored) {
                for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        found = c.getDeclaredMethod(methodName);
                        found.setAccessible(true);
                        break;
                    } catch (NoSuchMethodException ignored2) {
                    }
                }
            }
            cached = found != null ? found : REFLECT_MISSING;
            METHOD_CACHE.putIfAbsent(key, cached);
        }
        if (cached == REFLECT_MISSING) {
            return null;
        }
        try {
            return ((Method) cached).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getEntryAdapterFromRow(Object row) {
        if (row == null) {
            return null;
        }
        Object adapter = getFieldOrNull(row, "mEntryAdapter");
        if (adapter == null) {
            adapter = callZeroArgMethodOrNull(row, "getEntryAdapter");
        }
        return adapter;
    }

    private static boolean isRowChildInGroup(Object row) {
        Object direct = callZeroArgMethodOrNull(row, "isChildInGroup");
        if (direct instanceof Boolean) {
            return (Boolean) direct;
        }
        Object adapter = getEntryAdapterFromRow(row);
        if (adapter != null) {
            Object adapted = callZeroArgMethodOrNull(adapter, "rowIsChildInGroup");
            if (adapted instanceof Boolean) {
                return (Boolean) adapted;
            }
        }
        return false;
    }

    private static boolean isRowSummaryWithChildren(Object row) {
        Object direct = callZeroArgMethodOrNull(row, "isSummaryWithChildren");
        return Boolean.TRUE.equals(direct);
    }

    private static boolean rowHasSummarization(Object row) {
        Object direct = callZeroArgMethodOrNull(row, "hasSummarization");
        if (direct instanceof Boolean) {
            return (Boolean) direct;
        }
        Object adapter = getEntryAdapterFromRow(row);
        if (adapter != null) {
            Object adapted = callZeroArgMethodOrNull(adapter, "hasSummarization");
            if (adapted instanceof Boolean) {
                return (Boolean) adapted;
            }
        }
        return !TextUtils.isEmpty(getSummaryFromRow(row));
    }

    private static StatusBarNotification resolveSbn(Object entry, Object entryAdapter, Object row) {
        if (entry != null) {
            Object sbn = getFieldOrNull(entry, "mSbn");
            if (sbn == null) {
                sbn = callZeroArgMethodOrNull(entry, "getSbn");
            }
            if (sbn instanceof StatusBarNotification) {
                return (StatusBarNotification) sbn;
            }
        }
        if (entryAdapter != null) {
            Object sbn = callZeroArgMethodOrNull(entryAdapter, "getSbn");
            if (sbn instanceof StatusBarNotification) {
                return (StatusBarNotification) sbn;
            }
        }
        if (row != null) {
            Object adapter = getEntryAdapterFromRow(row);
            if (adapter != null) {
                Object sbn = callZeroArgMethodOrNull(adapter, "getSbn");
                if (sbn instanceof StatusBarNotification) {
                    return (StatusBarNotification) sbn;
                }
            }
            Object legacyEntry = getFieldOrNull(row, "mEntry");
            if (legacyEntry == null) {
                legacyEntry = callZeroArgMethodOrNull(row, "getEntryLegacy");
            }
            if (legacyEntry != null) {
                Object sbn = getFieldOrNull(legacyEntry, "mSbn");
                if (sbn == null) {
                    sbn = callZeroArgMethodOrNull(legacyEntry, "getSbn");
                }
                if (sbn instanceof StatusBarNotification) {
                    return (StatusBarNotification) sbn;
                }
            }
        }
        return null;
    }

    private static String trimSummary(Object raw) {
        if (!(raw instanceof CharSequence)) {
            return null;
        }
        String str = raw.toString().trim();
        return str.isEmpty() ? null : str;
    }

    private static String getSummaryFromRanking(Object ranking) {
        if (ranking == null) {
            return null;
        }
        return trimSummary(callZeroArgMethodOrNull(ranking, "getSummarization"));
    }

    private static String getSummaryFromEntryAdapter(Object adapter) {
        if (adapter == null) {
            return null;
        }
        String direct = trimSummary(callZeroArgMethodOrNull(adapter, "getSummarization"));
        if (direct != null) {
            return direct;
        }
        Object ranking = callZeroArgMethodOrNull(adapter, "getRanking");
        return getSummaryFromRanking(ranking);
    }

    private static String getSummaryFromRow(Object row) {
        if (row == null) {
            return null;
        }
        Object adapter = getEntryAdapterFromRow(row);
        if (adapter != null) {
            String adapted = getSummaryFromEntryAdapter(adapter);
            return adapted != null ? adapted : trimSummary(callZeroArgMethodOrNull(row, "getSummarization"));
        }
        Object entry = getFieldOrNull(row, "mEntry");
        if (entry == null) {
            entry = callZeroArgMethodOrNull(row, "getEntryLegacy");
        }
        if (entry != null) {
            String legacy = getSummaryFromEntry(entry);
            if (legacy != null) {
                return legacy;
            }
        }
        return trimSummary(callZeroArgMethodOrNull(row, "getSummarization"));
    }

    private static String getSummaryFromEntry(Object entry) {
        if (entry == null) {
            return null;
        }
        Object ranking = getFieldOrNull(entry, "mRanking");
        if (ranking == null) {
            ranking = callZeroArgMethodOrNull(entry, "getRanking");
        }
        String fromRanking = getSummaryFromRanking(ranking);
        if (fromRanking != null) {
            return fromRanking;
        }
        return trimSummary(callZeroArgMethodOrNull(entry, "getSummarization"));
    }

    private static TextView findSummaryTextView(View root, String summary) {
        if (root == null) {
            return null;
        }
        if (cachedInternalTextId == 0 && root.getResources() != null) {
            cachedInternalTextId = root.getResources().getIdentifier("text", "id", "android");
        }
        if (cachedInternalTextId != 0) {
            View direct = root.findViewById(cachedInternalTextId);
            if (direct instanceof TextView) {
                CharSequence current = ((TextView) direct).getText();
                if (TextUtils.isEmpty(current) || TextUtils.isEmpty(summary)
                        || current.toString().contains(summary)) {
                    return (TextView) direct;
                }
                TextView recursiveMatch = findMatchingTextViewRecursive(root, summary);
                return recursiveMatch != null ? recursiveMatch : (TextView) direct;
            }
        }
        if (TextUtils.isEmpty(summary)) {
            return null;
        }
        return findMatchingTextViewRecursive(root, summary);
    }

    private static TextView findMatchingTextViewRecursive(View view, String summary) {
        if (view instanceof TextView) {
            CharSequence txt = ((TextView) view).getText();
            if (txt != null && txt.toString().contains(summary)) {
                return (TextView) view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView found = findMatchingTextViewRecursive(vg.getChildAt(i), summary);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean hasActiveSparkleForSummary(TextView tv, String summary) {
        if (tv == null || summary == null) {
            return false;
        }
        CharSequence text = tv.getText();
        if (!(text instanceof Spanned)) {
            return false;
        }
        Spanned sp = (Spanned) text;
        ImageSpan[] spans = sp.getSpans(0, sp.length(), ImageSpan.class);
        if (spans == null || spans.length == 0) {
            return false;
        }
        for (ImageSpan span : spans) {
            if (span.getDrawable() instanceof AnimationDrawable) {
                int spanEnd = sp.getSpanEnd(span);
                if (spanEnd < 0 || spanEnd > text.length()) {
                    continue;
                }
                int start = (spanEnd < text.length() && text.charAt(spanEnd) == ' ')
                        ? spanEnd + 1 : spanEnd;
                CharSequence displayed = text.subSequence(start, text.length());
                if (TextUtils.equals(displayed, summary)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasMessagingText(View root) {
        if (root == null) {
            return false;
        }
        int id = resolveMessagingTextId(root);
        return id != 0 && root.findViewById(id) != null;
    }

    private static int resolveMessagingTextId(View view) {
        int id = cachedMessagingTextId;
        if (id != 0) {
            return id;
        }
        try {
            if (view != null && view.getResources() != null) {
                id = view.getResources().getIdentifier("message_text", "id", "android");
            }
        } catch (Throwable ignored) {
        }
        if (id == 0) {
            id = MESSAGING_TEXT_ID;
        }
        cachedMessagingTextId = id;
        return id;
    }

    private static int resolveSparkleDrawableId(Context resCtx) {
        int id = cachedSparkleDrawableId;
        if (id != 0) {
            return id;
        }
        if (resCtx != null && resCtx.getResources() != null) {
            try {
                id = resCtx.getResources().getIdentifier(
                        "ic_summarize_notification_animation",
                        "drawable",
                        "com.android.systemui");
                if (id == 0 && resCtx.getPackageName() != null) {
                    id = resCtx.getResources().getIdentifier(
                            "ic_summarize_notification_animation",
                            "drawable",
                            resCtx.getPackageName());
                }
            } catch (Throwable ignored) {
            }
        }
        if (id == 0) {
            id = SPARKLE_ANIM_DRAWABLE_ID;
        }
        cachedSparkleDrawableId = id;
        return id;
    }

    private static void applySparkleToLiveTextView(
            Context sysUiCtx, TextView tv, String summary, ClassLoader cl, String source) {
        if (tv == null || TextUtils.isEmpty(summary)) {
            return;
        }
        if (hasActiveSparkleForSummary(tv, summary)) {
            startSparkleAnimationOnTextView(tv);
            return;
        }
        stopSparkleAnimationOnTextView(tv);
        Context resCtx = sysUiCtx != null ? sysUiCtx : tv.getContext();
        Drawable icon = null;
        if (resCtx != null) {
            try {
                Drawable raw = resCtx.getDrawable(resolveSparkleDrawableId(resCtx));
                if (raw != null) {
                    icon = raw.mutate();
                }
            } catch (Throwable t) {
                HookEntry.logE("Failed to load sparkle animation drawable", t);
            }
        }

        if (icon != null) {
            if (icon instanceof AnimationDrawable) {
                AnimationDrawable animIcon = (AnimationDrawable) icon;
                STARTED_SPARKLES.remove(animIcon);
                animIcon.selectDrawable(0);
            }
            int tintColor = resolveSummaryTintColor(tv, cl);
            icon.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);

            int sizePx = Math.round(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 17f, resCtx.getResources().getDisplayMetrics()));
            if (sizePx <= 0) {
                sizePx = 45;
            }
            icon.setBounds(0, 0, sizePx, sizePx);

            SpannableStringBuilder ssb = new SpannableStringBuilder();
            ssb.append("  ", new ImageSpan(icon, ImageSpan.ALIGN_BOTTOM), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.append(" ");
            ssb.append(new SpannableString(summary));
            tv.setText(ssb);
            startSparkleAnimationOnTextView(tv);
        } else {
            tv.setText("\u2728 " + summary);
        }
    }

    private static int resolveSummaryTintColor(TextView tv, ClassLoader cl) {
        try {
            Class<?> depCls = XposedHelpers.findClassIfExists("com.android.systemui.Dependency", cl);
            Class<?> pickerCls = XposedHelpers.findClassIfExists("noticolorpicker.NotificationColorPicker", cl);
            if (depCls != null && pickerCls != null) {
                Object dep = XposedHelpers.getStaticObjectField(depCls, "sDependency");
                if (dep != null) {
                    Object picker = XposedHelpers.callMethod(dep, "getDependencyInner", pickerCls);
                    if (picker != null) {
                        Object color = XposedHelpers.callMethod(picker, "getTextColor", 0, false, true);
                        if (color instanceof Integer) {
                            int c = (Integer) color;
                            if ((c >>> 24) != 0) {
                                return c;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        int tvColor = tv.getCurrentTextColor();
        return (tvColor >>> 24) != 0 ? tvColor : 0xFF6B6B6B;
    }

    private static void startSparkleAnimationOnTextView(final TextView tv) {
        if (tv == null) {
            return;
        }
        CharSequence text = tv.getText();
        if (!(text instanceof Spanned)) {
            return;
        }
        Spanned spanned = (Spanned) text;
        ImageSpan[] spans = spanned.getSpans(0, spanned.length(), ImageSpan.class);
        if (spans == null || spans.length == 0) {
            return;
        }
        for (ImageSpan span : spans) {
            Drawable d = span.getDrawable();
            if (!(d instanceof AnimationDrawable)) {
                continue;
            }
            final AnimationDrawable anim = (AnimationDrawable) d;
            Drawable.Callback cb = CALLBACK_CACHE.get(tv);
            if (cb == null) {
                cb = new WeakTextViewCallback(tv);
                CALLBACK_CACHE.put(tv, cb);
            }
            final boolean callbackWasMissing = anim.getCallback() != cb;
            if (callbackWasMissing) {
                anim.setCallback(cb);
            }
            final boolean alreadyStarted = Boolean.TRUE.equals(STARTED_SPARKLES.get(anim));
            if (alreadyStarted && anim.isOneShot()) {
                if (!anim.isVisible()) {
                    anim.setVisible(true, false);
                }
                continue;
            }
            if (anim.isRunning()) {
                if (!anim.isVisible()) {
                    anim.setVisible(true, false);
                }
                continue;
            }
            tv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (anim.isRunning()) {
                            if (!anim.isVisible()) {
                                anim.setVisible(true, false);
                            }
                            return;
                        }
                        if (Boolean.TRUE.equals(STARTED_SPARKLES.get(anim)) && anim.isOneShot()) {
                            anim.setVisible(true, false);
                            return;
                        }
                        STARTED_SPARKLES.put(anim, Boolean.TRUE);
                        anim.stop();
                        anim.setVisible(false, false);
                        anim.setVisible(true, false);
                        anim.start();
                    } catch (Throwable t) {
                        HookEntry.logE("Sparkle animation start failed", t);
                    }
                }
            });
        }
    }
}
