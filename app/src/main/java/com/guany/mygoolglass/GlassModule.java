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
        XposedBridge.log("MyGool Glass 0.4: callback package=" + load.packageName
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
                XposedBridge.log("MyGool Glass 0.4: activity " + screen.getClass().getName());
                Controller controller = new Controller(decor);
                decor.getViewTreeObserver().addOnPreDrawListener(controller);
                decor.addOnAttachStateChangeListener(controller);
            }
        });
    }

    private static final class Controller implements ViewTreeObserver.OnPreDrawListener,
            View.OnAttachStateChangeListener {
        private final View decor;
        private final Map<View, Bar> bars = new IdentityHashMap<>();
        private View host;
        private long nextScan;
        private boolean capturing;
        private boolean announcedHost;
        private int reportedBars = -1;
        private boolean reportedCandidates;

        Controller(View decor) { this.decor = decor; }

        int dp(float value) {
            return Math.round(decor.getResources().getDisplayMetrics().density * value);
        }

        @Override
        public boolean onPreDraw() {
            if (capturing) return true;
            try {
                if (host == null || !host.isAttachedToWindow()) host = findHost(decor);
                if (host == null || host.getWidth() == 0) return true;
                if (!announcedHost) {
                    announcedHost = true;
                    XposedBridge.log("MyGool Glass 0.4: NSGo host found");
                }
                long now = android.os.SystemClock.uptimeMillis();
                if (now >= nextScan) {
                    nextScan = now + 200;
                    Set<View> visible = Collections.newSetFromMap(new IdentityHashMap<>());
                    findSemanticBars(visible);
                    findBars(host, visible);
                    if (reportedBars != visible.size()) {
                        reportedBars = visible.size();
                        XposedBridge.log("MyGool Glass 0.4: matched bars=" + reportedBars);
                    }
                    bars.entrySet().removeIf(entry -> {
                        if (visible.contains(entry.getKey())) return false;
                        entry.getValue().restore();
                        return true;
                    });
                }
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
                install(group, bottom, visible);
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
                    XposedBridge.log("MyGool Glass 0.4: NSGo node registry unavailable");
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
                XposedBridge.log("MyGool Glass 0.4: host " + window.toShortString()
                        + " tab candidates:" + candidates);
            }
            if (bottom != null) install(bottom, true, visible);
        }

        private void install(View view, boolean bottom, Set<View> visible) {
            visible.add(view);
            Bar bar = bars.get(view);
            if (bar == null) {
                bar = new Bar(this, view, bottom);
                bars.put(view, bar);
                XposedBridge.log("MyGool Glass 0.4: styled " + (bottom ? "bottom" : "top"));
            }
            bar.apply();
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
            for (Bar bar : bars.values()) bar.restore();
            bars.clear();
        }
    }

    private static final class Bar extends Drawable {
        private final Controller controller;
        private final View view;
        private final boolean bottom;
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
        private boolean samplingUnavailable;

        Bar(Controller controller, View view, boolean bottom) {
            this.controller = controller;
            this.view = view;
            this.bottom = bottom;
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
            }
        }

        void restore() {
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
            if (controller.capturing) return;
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            int sides = bottom ? controller.dp(12) : 0;
            shape.set(bounds.left + sides, bounds.top, bounds.right - sides, bounds.bottom);
            if (shape.isEmpty()) return;
            float radius = bottom ? shape.height() / 2f : 0f;
            clip.reset();
            clip.addRoundRect(shape, radius, radius, android.graphics.Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            boolean drewBlur = canvas.isHardwareAccelerated() && capture();
            if (drewBlur) {
                int imageSave = canvas.save();
                canvas.translate(bounds.left, bounds.top);
                canvas.scale(bounds.width() / (float) sample.getWidth(), bounds.height() / (float) sample.getHeight());
                canvas.drawRenderNode(blur);
                canvas.restoreToCount(imageSave);
            }
            boolean dark = (view.getResources().getConfiguration().uiMode & 0x30) == 0x20;
            tint.setColor(dark ? (drewBlur ? 0xAE202329 : 0xFF262930)
                    : (drewBlur ? 0xA8F6F8FB : 0xFFF2F4F8));
            canvas.drawRoundRect(shape, radius, radius, tint);
            if (bottom) {
                outline.setStyle(Paint.Style.STROKE);
                outline.setStrokeWidth(controller.dp(1));
                outline.setColor(dark ? 0x407F8999 : 0x66FFFFFF);
                canvas.drawRoundRect(shape, radius, radius, outline);
            }
            canvas.restoreToCount(save);
        }

        private boolean capture() {
            if (samplingUnavailable) return false;
            long now = android.os.SystemClock.uptimeMillis();
            if (now < nextSample) return sampleReady;
            nextSample = now + 45;
            View host = controller.host;
            if (host == null || !host.isAttachedToWindow()) return false;
            int width = Math.max(1, getBounds().width() / 4);
            int height = Math.max(1, getBounds().height() / 4);
            if (sample == null || sample.getWidth() != width || sample.getHeight() != height) {
                sample = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            sample.eraseColor(0);
            host.getLocationInWindow(hostPosition);
            view.getLocationInWindow(barPosition);
            int left = barPosition[0] - hostPosition[0];
            int top = barPosition[1] - hostPosition[1];
            // Fixed NSGo chrome can reserve space. Sample the adjacent scrolling strip.
            int sampleTop = bottom ? top - view.getHeight() : top + view.getHeight();
            sampleTop = Math.max(0, Math.min(sampleTop, host.getHeight() - view.getHeight()));
            Canvas bitmapCanvas = new Canvas(sample);
            bitmapCanvas.scale(width / (float) getBounds().width(), height / (float) getBounds().height());
            bitmapCanvas.translate(-left, -sampleTop);
            controller.capturing = true;
            try {
                host.draw(bitmapCanvas);
            } catch (RuntimeException error) {
                samplingUnavailable = true;
                sampleReady = false;
                XposedBridge.log("MyGool Glass sample fallback: " + error.getClass().getSimpleName());
                return false;
            } finally {
                controller.capturing = false;
            }
            blur.setPosition(0, 0, width, height);
            Canvas recording = blur.beginRecording(width, height);
            try {
                recording.drawBitmap(sample, 0, 0, image);
            } finally {
                blur.endRecording();
            }
            sampleReady = true;
            return true;
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

