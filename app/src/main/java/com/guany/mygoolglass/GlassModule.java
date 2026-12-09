package com.guany.mygoolglass;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.PixelCopy;
import android.view.Window;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class GlassModule implements IXposedHookLoadPackage {
    private static final String TARGET = "com.lemonfish.mycoolapkgo";
    private static final String HOST = "dev.oneo.nsgo.NsgoView";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam load) {
        XposedBridge.log("MyGool Glass 0.8: callback package=" + load.packageName
                + " process=" + load.processName);
        if (!TARGET.equals(load.packageName)) return;
        Set<View> installed = Collections.newSetFromMap(new java.util.WeakHashMap<>());
        XposedHelpers.findAndHookMethod(Activity.class, "onPostResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity screen = (Activity) param.thisObject;
                if (!TARGET.equals(screen.getPackageName())) return;
                View decor = screen.getWindow().getDecorView();
                if (!installed.add(decor)) return;
                XposedBridge.log("MyGool Glass 0.8: activity " + screen.getClass().getName());
                Controller controller = new Controller(screen.getWindow(), decor);
                decor.getViewTreeObserver().addOnPreDrawListener(controller);
                decor.addOnAttachStateChangeListener(controller);
            }
        });
    }

    private static final class Controller implements ViewTreeObserver.OnPreDrawListener,
            View.OnAttachStateChangeListener {
        private final View decor;
        private final Window window;
        private final int originalStatusColor;
        private Bar statusBar;
        private Bar headerGlass;
        private final Rect headerBand = new Rect();
        private final int originalNavigationColor;
        private final boolean originalNavigationContrast;
        private final Drawable statusBackdrop = new Drawable() {
            @Override public void draw(Canvas canvas) {
                if (statusBar != null) statusBar.drawSurface(canvas, getBounds(), false);
            }
            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter filter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        private final Map<View, Bar> bars = new IdentityHashMap<>();
        private View host;
        private long nextScan;
        private boolean announcedHost;
        private int reportedBars = -1;
        private boolean reportedCandidates;

        Controller(Window window, View decor) {
            this.window = window;
            this.decor = decor;
            originalStatusColor = window.getStatusBarColor();
            originalNavigationColor = window.getNavigationBarColor();
            originalNavigationContrast = window.isNavigationBarContrastEnforced();
        }

        int dp(float value) {
            return Math.round(decor.getResources().getDisplayMetrics().density * value);
        }

        @Override
        public boolean onPreDraw() {
            try {
                if (host == null || !host.isAttachedToWindow()) host = findHost(decor);
                if (host == null || host.getWidth() == 0) return true;
                if (!announcedHost) {
                    announcedHost = true;
                    XposedBridge.log("MyGool Glass 0.8: NSGo host found");
                }
                long now = android.os.SystemClock.uptimeMillis();
                if (now >= nextScan) {
                    nextScan = now + 200;
                    Set<View> visible = Collections.newSetFromMap(new IdentityHashMap<>());
                    findSemanticBars(visible);
                    findBars(host, visible);
                    findDetailAndHomePanels(host, visible);
                    removeNestedPanels(visible);
                    if (reportedBars != visible.size()) {
                        reportedBars = visible.size();
                        XposedBridge.log("MyGool Glass 0.8: matched bars=" + reportedBars);
                    }
                    bars.entrySet().removeIf(entry -> {
                        if (visible.contains(entry.getKey())) return false;
                        entry.getValue().restore();
                        return true;
                    });
                }
                updateHeaderBand();
                updateStatusBackdrop();
                for (Bar bar : bars.values()) bar.capture();
            } catch (RuntimeException error) {
                XposedBridge.log(error);
                onViewDetachedFromWindow(decor);
            }
            return true;
        }

        private View findHost(View view) {
            for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
                if (HOST.equals(type.getName())) return view;
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View result = findHost(group.getChildAt(i));
                    if (result != null) return result;
                }
            }
            return null;
        }

        private void findBars(View view, Set<View> visible) {
            if (!view.isShown() || view.getAlpha() < 0.8f) return;
            if (!(view instanceof ViewGroup group)) return;
            Rect location = new Rect();
            if (!group.getGlobalVisibleRect(location)) return;
            Rect window = new Rect();
            if (!host.getGlobalVisibleRect(window)) return;
            int height = group.getHeight();
            boolean wide = group.getWidth() >= window.width() * 0.89f;
            CharSequence label = nodeLabel(group);
            boolean bottom = wide && height >= dp(40) && height <= dp(135)
                    && location.bottom >= window.bottom - dp(62)
                    && ("�ᰲ".contentEquals(label == null ? "" : label) || hasMainTabs(group));
            boolean top = wide && height >= dp(42) && height <= dp(120)
                    && location.top <= window.top + dp(80)
                    && (hasHeaderContent(group) || Math.abs(height - dp(56)) <= dp(4));
            if (visible.contains(group)) return;
            if (group != host && (top || bottom) && !overlapsMatched(group, visible)) {
                View container = top && !bottom ? topContainer(group) : group;
                install(container, bottom, visible);
                Bar bar = bars.get(container);
                if (container != group) bar.clearStrip(group);
                return;
            }
            for (int i = group.getChildCount() - 1; i >= 0; i--) findBars(group.getChildAt(i), visible);
        }

        private void findSemanticBars(Set<View> visible) {
            Object value;
            try {
                value = XposedHelpers.getObjectField(host, "byView");
            } catch (NoSuchFieldError missing) {
                if (!reportedCandidates) {
                    XposedBridge.log("MyGool Glass 0.8: NSGo node registry unavailable");
                    reportedCandidates = true;
                }
                return;
            }
            if (!(value instanceof Map<?, ?> registry)) return;
            Rect window = new Rect();
            if (!host.getGlobalVisibleRect(window)) return;
            View bottom = null;
            int bottomEdge = Integer.MIN_VALUE;
            StringBuilder candidates = new StringBuilder();
            for (Map.Entry<?, ?> entry : registry.entrySet()) {
                if (!(entry.getKey() instanceof View view) || entry.getValue() == null) continue;
                Object node = entry.getValue();
                try {
                    int role = XposedHelpers.getIntField(node, "role");
                    String label = (String) XposedHelpers.getObjectField(node, "label");
                    if (role != 12 && !"酷安".equals(label)) continue;
                    Rect frame = new Rect();
                    if (!view.isShown() || view.getAlpha() < 0.8f || !view.getGlobalVisibleRect(frame)) continue;
                    if (candidates.length() < 500) {
                        candidates.append(" role=").append(role).append(" frame=").append(frame.toShortString());
                    }
                    if (role == 12 && "酷安".equals(label)
                            && frame.width() >= window.width() * 0.60f
                            && frame.height() >= dp(30) && frame.height() <= dp(150)
                            && frame.centerY() >= window.centerY() && frame.bottom > bottomEdge) {
                        bottom = view;
                        bottomEdge = frame.bottom;
                    }
                } catch (NoSuchFieldError mismatch) {
                    break;
                }
            }
            if (!reportedCandidates && (bottom != null || candidates.length() > 0)) {
                reportedCandidates = true;
                XposedBridge.log("MyGool Glass 0.8: host " + window.toShortString()
                        + " tab candidates:" + candidates);
            }
            if (bottom != null) install(bottom, true, visible);
        }

        private void findDetailAndHomePanels(View view, Set<View> visible) {
            if (!view.isShown() || view.getAlpha() < 0.85f || visible.size() >= 8) return;
            Rect frame = new Rect();
            Rect window = new Rect();
            if (!view.getGlobalVisibleRect(frame) || !host.getGlobalVisibleRect(window)) return;
            int height = view.getHeight();
            boolean nearTop = frame.top <= window.top + dp(265);
            boolean wide = view.getWidth() >= window.width() * 0.72f;
            String label = String.valueOf(nodeLabel(view));
            String tag = String.valueOf(view.getTag());
            String style = null;
            if ("post-bar".equals(tag)) {
                style = "post-actions";
            } else if (nearTop && height >= dp(32) && height <= dp(67)
                    && view.getWidth() >= window.width() * 0.40f
                    && ("搜索".equals(label) || (view instanceof ViewGroup
                    && containsText(view, "搜索", 1) && containsText(view, "提交搜索", 1)))) {
                style = "search";
            } else if (nearTop && wide && height >= dp(28) && height <= dp(105)) {
                if ((containsText(view, "头条", 4) || containsText(view, "热榜", 4))
                        && (containsText(view, "关注", 4) || containsText(view, "热榜", 4))) {
                    style = "channels";
                } else if ("comments-start".equals(tag) || containsText(view, "评论排序", 3)
                        || containsText(view, "回答排序", 3)) {
                    style = "sticky";
                } else if (frame.top >= window.top + dp(42) && (containsText(view, "关注", 3)
                        || containsText(view, "已关注", 3) || containsText(view, "取消关注", 3))) {
                    style = "author";
                }
            }
            if (style != null && !visible.contains(view)) {
                View panel = "author".equals(style) ? topContainer(view) : view;
                install(panel, false, style, visible);
                if (panel != view) bars.get(panel).clearStrip(view);
                if ("search".equals(style) || "author".equals(style)) return;
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    findDetailAndHomePanels(group.getChildAt(i), visible);
                }
            }
        }

        private void removeNestedPanels(Set<View> visible) {
            Set<View> remove = Collections.newSetFromMap(new IdentityHashMap<>());
            for (View view : visible) {
                Bar child = bars.get(view);
                if (child == null || child.bottom) continue;
                for (android.view.ViewParent p = view.getParent(); p instanceof View parent; p = parent.getParent()) {
                    Bar outer = bars.get(parent);
                    if (visible.contains(parent) && outer != null && !outer.bottom) {
                        remove.add(view);
                        break;
                    }
                }
            }
            for (View view : remove) {
                Bar child = bars.remove(view);
                if (child != null) child.restore();
                visible.remove(view);
            }
        }

        private void install(View view, boolean bottom, Set<View> visible) {
            install(view, bottom, bottom ? "navigation" : "header", visible);
        }

        private void install(View view, boolean bottom, String style, Set<View> visible) {
            visible.add(view);
            Bar bar = bars.get(view);
            if (bar == null) {
                bar = new Bar(this, view, bottom, style);
                bars.put(view, bar);
                XposedBridge.log("MyGool Glass 0.8: styled " + style);
            }
            bar.apply();
        }

        private View topContainer(View selected) {
            View top = selected;
            while (top.getParent() instanceof View parent && parent != host
                    && parent.getWidth() >= selected.getWidth() * 0.9f
                    && parent.getHeight() >= selected.getHeight() && parent.getHeight() <= dp(140)) {
                top = parent;
            }
            return top;
        }

        private void updateHeaderBand() {
            headerGlass = null;
            headerBand.setEmpty();
            Rect frame = new Rect();
            int[] position = new int[2];
            boolean navigation = false;
            for (Bar bar : bars.values()) {
                navigation |= bar.bottom;
                if (!"header".equals(bar.style) && !"channels".equals(bar.style)) continue;
                bar.view.getLocationInWindow(position);
                frame.set(position[0], position[1], position[0] + bar.view.getWidth(),
                        position[1] + bar.view.getHeight());
                headerBand.union(frame);
                if (headerGlass == null || "header".equals(bar.style)) headerGlass = bar;
            }
            if (headerGlass != null) headerBand.top = 0;
            window.setNavigationBarColor(navigation ? android.graphics.Color.TRANSPARENT : originalNavigationColor);
            window.setNavigationBarContrastEnforced(!navigation && originalNavigationContrast);
        }

        private void updateStatusBackdrop() {
            Bar next = null;
            int height = 0;
            int[] origin = new int[2];
            decor.getLocationInWindow(origin);
            for (Bar bar : bars.values()) {
                if (!"header".equals(bar.style)) continue;
                int[] location = new int[2];
                bar.view.getLocationInWindow(location);
                int gap = location[1] - origin[1];
                if (gap > 0 && gap <= dp(72) && (next == null || gap < height)) {
                    next = bar;
                    height = gap;
                }
            }
            if (next == null) {
                if (statusBar != null) {
                    decor.getOverlay().remove(statusBackdrop);
                    window.setStatusBarColor(originalStatusColor);
                }
                statusBar = null;
                return;
            }
            if (statusBar == null) {
                window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
                decor.getOverlay().add(statusBackdrop);
            }
            statusBar = next;
            statusBackdrop.setBounds(0, 0, decor.getWidth(), height);
        }

        private boolean overlapsMatched(View view, Set<View> visible) {
            Rect bounds = new Rect();
            if (!view.getGlobalVisibleRect(bounds)) return false;
            for (View matched : visible) {
                Rect other = new Rect();
                if (matched.getGlobalVisibleRect(other) && Rect.intersects(bounds, other)) return true;
            }
            return false;
        }

        private boolean hasMainTabs(ViewGroup group) {
            return containsText(group, "��ҳ", 5) && containsText(group, "����", 5)
                    && containsText(group, "����", 5) && containsText(group, "�ҵ�", 5);
        }

        private boolean hasHeaderContent(ViewGroup group) {
            return containsText(group, "����", 4) || containsText(group, "����", 4)
                    || containsText(group, "����", 4) || containsText(group, "����", 4)
                    || containsText(group, "�ҵ�", 4) || containsText(group, "�ᰲ", 4);
        }

        private CharSequence nodeLabel(View view) {
            try {
                Object registry = XposedHelpers.getObjectField(host, "byView");
                if (registry instanceof Map<?, ?> entries) {
                    Object node = entries.get(view);
                    if (node != null) {
                        String label = (String) XposedHelpers.getObjectField(node, "label");
                        if (label != null && !label.isEmpty()) return label;
                        String text = (String) XposedHelpers.getObjectField(node, "text");
                        if (text != null && !text.isEmpty()) return text;
                    }
                }
            } catch (NoSuchFieldError ignored) {
                // Other NSGo revisions can still expose the native description.
            }
            return view.getContentDescription();
        }

        private boolean containsText(View view, String expected, int depth) {
            if (!view.isShown()) return false;
            CharSequence description = nodeLabel(view);
            if (description != null && expected.contentEquals(description)) return true;
            if (view instanceof TextView text && expected.contentEquals(text.getText())) return true;
            if (depth > 0 && view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (containsText(group.getChildAt(i), expected, depth - 1)) return true;
                }
            }
            return false;
        }

        @Override
        public void onViewAttachedToWindow(View view) {}

        @Override
        public void onViewDetachedFromWindow(View view) {
            ViewTreeObserver observer = decor.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnPreDrawListener(this);
            decor.removeOnAttachStateChangeListener(this);
            window.setNavigationBarColor(originalNavigationColor);
            window.setNavigationBarContrastEnforced(originalNavigationContrast);
            if (statusBar != null) {
                decor.getOverlay().remove(statusBackdrop);
                window.setStatusBarColor(originalStatusColor);
                statusBar = null;
            }
            for (Bar bar : bars.values()) bar.restore();
            bars.clear();
        }
    }

    private static final class Bar extends Drawable {
        private final Controller controller;
        private final View view;
        private final boolean bottom;
        private final String style;
        private final float originalTranslation;
        private final float originalElevation;
        private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF shape = new RectF();
        private final android.graphics.Path clip = new android.graphics.Path();
        private final RenderNode blur = new RenderNode("MyGoolApk glass");
        private final int[] hostPosition = new int[2];
        private final int[] barPosition = new int[2];
        private Drawable original;
        private Bitmap sample;
        private long nextSample;
        private boolean sampleReady;
        private Bitmap pendingSample;
        private boolean pending;
        private boolean restored;
        private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        private final Map<View, Drawable> clearedStrips = new IdentityHashMap<>();
        private final Map<View, Drawable> transparentStrips = new IdentityHashMap<>();

        Bar(Controller controller, View view, boolean bottom, String style) {
            this.controller = controller;
            this.view = view;
            this.bottom = bottom;
            this.style = style;
            originalTranslation = view.getTranslationY();
            originalElevation = view.getElevation();
            float radius = Math.max(1f, controller.dp(16) / 4f);
            blur.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
        }

        void apply() {
            if (view.getBackground() != this) {
                original = view.getBackground();
                view.setBackground(this);
            }
            if (bottom) {
                view.setTranslationY(originalTranslation - controller.dp(14));
                view.setElevation(originalElevation + controller.dp(3));
                for (android.view.ViewParent ancestor = view.getParent();
                        ancestor instanceof View parent && parent != controller.host
                        && parent.getHeight() <= controller.dp(190)
                        && parent.getWidth() >= view.getWidth() * 0.9f; ancestor = parent.getParent()) {
                    clearStrip(parent);
                }
                if (view instanceof ViewGroup group) styleTabIndicators(group);
            } else if ("channels".equals(style) || "author".equals(style)) {
                clearPanelStrips(view, 2);
            } else if ("header".equals(style) && view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View strip = group.getChildAt(i);
                    if (strip.getWidth() >= view.getWidth() * 0.9f
                            && strip.getHeight() >= controller.dp(18)
                            && strip.getHeight() <= controller.dp(100)) clearStrip(strip);
                }
            }
        }

        private void clearPanelStrips(View root, int depth) {
            if (depth == 0 || !(root instanceof ViewGroup group)) return;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getHeight() >= controller.dp(24)
                        && ("channels".equals(style) || child.getWidth() >= view.getWidth() * 0.72f)) {
                    if (!controller.bars.containsKey(child)) clearStrip(child);
                    clearPanelStrips(child, depth - 1);
                }
            }
        }

        private void styleTabIndicators(ViewGroup navigation) {
            for (int i = 0; i < navigation.getChildCount(); i++) {
                View item = navigation.getChildAt(i);
                String label = String.valueOf(controller.nodeLabel(item));
                if (!("首页".equals(label) || "数码".equals(label) || "发现".equals(label) || "我的".equals(label))) continue;
                if (!(item instanceof ViewGroup tab) || tab.getChildCount() == 0
                        || !(tab.getChildAt(0) instanceof ViewGroup iconFrame) || iconFrame.getChildCount() == 0) continue;
                View indicator = iconFrame.getChildAt(0);
                if (indicator.getWidth() < controller.dp(38) || indicator.getHeight() > controller.dp(42)) continue;
                Drawable replacement = transparentStrips.get(indicator);
                if (replacement == null) {
                    boolean dark = (view.getResources().getConfiguration().uiMode & 0x30) == 0x20;
                    android.graphics.drawable.GradientDrawable tint = new android.graphics.drawable.GradientDrawable();
                    tint.setCornerRadius(controller.dp(24));
                    tint.setColor(dark ? 0x405DDDB2 : 0x333EBB91);
                    tint.setStroke(controller.dp(1), dark ? 0x6092ECCC : 0x5055AD91);
                    replacement = tint;
                    transparentStrips.put(indicator, replacement);
                }
                if (indicator.getBackground() != replacement) {
                    clearedStrips.put(indicator, indicator.getBackground());
                    indicator.setBackground(replacement);
                }
            }
        }

        void clearStrip(View strip) {
            if (strip.getBackground() instanceof Bar) return;
            Drawable marker = transparentStrips.get(strip);
            if (marker == null) {
                marker = new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT);
                transparentStrips.put(strip, marker);
            }
            if (strip.getBackground() != marker) {
                clearedStrips.put(strip, strip.getBackground());
                strip.setBackground(marker);
            }
        }

        void restore() {
            restored = true;
            for (Map.Entry<View, Drawable> entry : clearedStrips.entrySet()) {
                if (entry.getKey().getBackground() == transparentStrips.get(entry.getKey())) {
                    entry.getKey().setBackground(entry.getValue());
                }
            }
            clearedStrips.clear();
            transparentStrips.clear();
            if (view.getBackground() == this) view.setBackground(original);
            if (bottom) {
                view.setTranslationY(originalTranslation);
                view.setElevation(originalElevation);
            }
            blur.discardDisplayList();
            sample = null;
            sampleReady = false;
        }

        @Override
        public void draw(Canvas canvas) {
            drawSurface(canvas, getBounds(), bottom || "search".equals(style));
        }

        void drawSurface(Canvas canvas, Rect bounds, boolean capsule) {
            if (bounds.isEmpty()) return;
            int sides = capsule && bottom ? controller.dp(12) : 0;
            shape.set(bounds.left + sides, bounds.top, bounds.right - sides, bounds.bottom);
            if (shape.isEmpty()) return;
            float radius = capsule ? ("author".equals(style) ? controller.dp(15) : shape.height() / 2f) : 0f;
            clip.reset();
            clip.addRoundRect(shape, radius, radius, android.graphics.Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            boolean shared = ("header".equals(style) || "channels".equals(style)) && controller.headerGlass != null;
            Bar source = shared ? controller.headerGlass : this;
            boolean drewBlur = canvas.isHardwareAccelerated() && source.sampleReady && source.sample != null;
            if (drewBlur) {
                int imageSave = canvas.save();
                if (shared) {
                    if (bounds == getBounds()) view.getLocationInWindow(barPosition);
                    else controller.decor.getLocationInWindow(barPosition);
                    Rect band = controller.headerBand;
                    canvas.translate(band.left - barPosition[0], band.top - barPosition[1]);
                    canvas.scale(band.width() / (float) source.sample.getWidth(), band.height() / (float) source.sample.getHeight());
                } else {
                    canvas.translate(bounds.left, bounds.top);
                    canvas.scale(bounds.width() / (float) source.sample.getWidth(), bounds.height() / (float) source.sample.getHeight());
                }
                canvas.drawRenderNode(source.blur);
                canvas.restoreToCount(imageSave);
            }
            boolean dark = (view.getResources().getConfiguration().uiMode & 0x30) == 0x20;
            tint.setColor(dark ? (drewBlur ? 0x85202329 : 0xB0262930)
                    : (drewBlur ? 0x80F6F8FB : 0xB2F2F4F8));
            canvas.drawRoundRect(shape, radius, radius, tint);
            if (capsule) {
                outline.setStyle(Paint.Style.STROKE);
                outline.setStrokeWidth(controller.dp(1));
                outline.setColor(dark ? 0x407F8999 : 0x66FFFFFF);
                canvas.drawRoundRect(shape, radius, radius, outline);
            }
            canvas.restoreToCount(save);
        }

        void capture() {
            if ("channels".equals(style) && controller.headerGlass != null && controller.headerGlass != this) return;
            if (pending || restored || !view.isShown() || view.getWindowVisibility() != View.VISIBLE) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (now < nextSample) return;
            View host = controller.host;
            if (host == null || !host.isAttachedToWindow() || view.getWidth() < 2 || view.getHeight() < 2) return;
            nextSample = now + 42;

            host.getLocationInWindow(hostPosition);
            view.getLocationInWindow(barPosition);
            int hostTop = hostPosition[1];
            int hostBottom = hostTop + host.getHeight();
            int requestedHeight = controller.headerGlass == this ? controller.headerBand.height() : view.getHeight();
            int sourceHeight = Math.min(requestedHeight, host.getHeight());
            int sourceTop = (bottom || "post-actions".equals(style)) ? barPosition[1] - sourceHeight : barPosition[1] + view.getHeight();
            if (controller.headerGlass == this) sourceTop = controller.headerBand.bottom;
            sourceTop = Math.max(hostTop, Math.min(sourceTop, hostBottom - sourceHeight));
            int left = Math.max(hostPosition[0], barPosition[0]);
            int right = Math.min(hostPosition[0] + host.getWidth(), barPosition[0] + view.getWidth());
            if (right <= left || sourceHeight < 2) return;
            Rect area = new Rect(left, sourceTop, right, sourceTop + sourceHeight);
            // Window pixels must exclude every active glass panel to prevent feedback.
            boolean moved;
            int passes = 0;
            do {
                moved = false;
                for (Bar panel : controller.bars.values()) {
                    int[] location = new int[2];
                    panel.view.getLocationInWindow(location);
                    Rect panelBounds = new Rect(location[0], location[1],
                            location[0] + panel.view.getWidth(), location[1] + panel.view.getHeight());
                    if (!Rect.intersects(area, panelBounds)) continue;
                    int top = (bottom || "post-actions".equals(style))
                            ? panelBounds.top - area.height() : panelBounds.bottom;
                    if (top < hostTop || top + area.height() > hostBottom) return;
                    area.offsetTo(area.left, top);
                    moved = true;
                }
            } while (moved && ++passes < controller.bars.size() + 1);
            if (moved) return;
            int width = Math.max(1, area.width() / 4);
            int height = Math.max(1, area.height() / 4);
            if (pendingSample == null || pendingSample.getWidth() != width || pendingSample.getHeight() != height) {
                pendingSample = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            Bitmap target = pendingSample;
            pending = true;
            try {
                PixelCopy.request(controller.window, area, target, result -> {
                    pending = false;
                    if (restored || !view.isAttachedToWindow()) return;
                    if (result == PixelCopy.SUCCESS) {
                        pendingSample = sample;
                        sample = target;
                        blur.setPosition(0, 0, width, height);
                        Canvas recording = blur.beginRecording(width, height);
                        try {
                            recording.drawBitmap(sample, 0, 0, image);
                        } finally {
                            blur.endRecording();
                        }
                        sampleReady = true;
                        invalidateSelf();
                        if (controller.headerGlass == this) {
                            for (Bar bar : controller.bars.values()) {
                                if ("channels".equals(bar.style)) bar.invalidateSelf();
                            }
                        }
                        if (controller.statusBar == this) controller.statusBackdrop.invalidateSelf();
                    }
                    view.postInvalidateDelayed(Math.max(1L, nextSample - android.os.SystemClock.uptimeMillis()));
                }, handler);
            } catch (IllegalArgumentException unavailable) {
                pending = false;
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

