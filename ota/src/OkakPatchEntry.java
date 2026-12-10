package com.okak.patch;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.ReplacementSpan;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

public final class OkakPatchEntry {

    private static final String TAG = "OkakTimeFixPatch";
    private static final AtomicBoolean APPLIED = new AtomicBoolean(false);
    private static final ThreadLocal<ArrayDeque<DrawFrame>> DRAW_STACK = new ThreadLocal<>();

    private static float density = 3.0f;

    private static final class DrawFrame {
        final boolean isOkakEncrypted;
        final boolean isOut;
        final boolean onMedia;
        boolean preDraw = true;

        DrawFrame(boolean isOkakEncrypted, boolean isOut, boolean onMedia) {
            this.isOkakEncrypted = isOkakEncrypted;
            this.isOut = isOut;
            this.onMedia = onMedia;
        }
    }

    @SuppressWarnings("deprecation")
    private static final class OkakTimeStaticLayout extends StaticLayout {
        private final float lockReservePx;

        OkakTimeStaticLayout(CharSequence source, TextPaint paint, int width, float lockReservePx) {
            super(source, paint, width, Layout.Alignment.ALIGN_NORMAL, 1.0f, 0.0f, false);
            this.lockReservePx = lockReservePx;
        }

        @Override
        public float getLineWidth(int line) {
            float w = super.getLineWidth(line);
            if (line == 0) {
                ArrayDeque<DrawFrame> stack = DRAW_STACK.get();
                DrawFrame top = stack != null ? stack.peek() : null;
                if (top != null && top.preDraw && top.isOkakEncrypted) {
                    return w + lockReservePx;
                }
            }
            return w;
        }

        @Override
        public void draw(Canvas canvas) {
            ArrayDeque<DrawFrame> stack = DRAW_STACK.get();
            DrawFrame top = stack != null ? stack.peek() : null;
            if (top != null) {
                top.preDraw = false;
            }
            super.draw(canvas);
        }
    }

    private static int dp(float value) {
        if (value == 0f) return 0;
        return (int) Math.ceil(density * value);
    }

    public static void apply(Context context, int currentAccount) {
        if (!APPLIED.compareAndSet(false, true)) {
            return;
        }
        try {
            if (context != null && context.getResources() != null && context.getResources().getDisplayMetrics() != null) {
                density = context.getResources().getDisplayMetrics().density;
            }
            ClassLoader cl = context != null ? context.getClassLoader() : OkakPatchEntry.class.getClassLoader();
            final Class<?> cellCls = Class.forName("org.telegram.ui.Cells.ChatMessageCell", true, cl);

            // Skip runtime hooks on newer APKs where the source fix is already compiled in.
            try {
                cellCls.getDeclaredMethod("getOkakEncryptedLockReserve");
                Log.i(TAG, "Built-in fix detected; skipping runtime hooks");
                return;
            } catch (NoSuchMethodException ignored) {
            }

            final Class<?> msgCls = Class.forName("org.telegram.messenger.MessageObject", true, cl);
            final Class<?> themeCls = Class.forName("org.telegram.ui.ActionBar.Theme", true, cl);
            final Class<?> encCls = Class.forName("com.exteragram.messenger.OkakPeerEncryption", true, cl);

            try {
                Class<?> auCls = Class.forName("org.telegram.messenger.AndroidUtilities", true, cl);
                Field fDensity = auCls.getDeclaredField("density");
                fDensity.setAccessible(true);
                float d = fDensity.getFloat(null);
                if (d > 0f) {
                    density = d;
                }
            } catch (Throwable ignored) {
            }

            final Field fCurrentMessageObject = cellCls.getDeclaredField("currentMessageObject");
            final Field fCurrentTimeString = cellCls.getDeclaredField("currentTimeString");
            final Field fTimeTextWidth = cellCls.getDeclaredField("timeTextWidth");
            final Field fTimeWidth = cellCls.getDeclaredField("timeWidth");
            final Field fTimeLayout = cellCls.getDeclaredField("timeLayout");
            fCurrentMessageObject.setAccessible(true);
            fCurrentTimeString.setAccessible(true);
            fTimeTextWidth.setAccessible(true);
            fTimeWidth.setAccessible(true);
            fTimeLayout.setAccessible(true);

            final Field fOkakEncrypted = msgCls.getDeclaredField("okakEncrypted");
            final Field fNoTime = msgCls.getDeclaredField("notime");
            final Method mIsOutOwner = msgCls.getDeclaredMethod("isOutOwner");
            fOkakEncrypted.setAccessible(true);
            fNoTime.setAccessible(true);
            mIsOutOwner.setAccessible(true);

            final Field fChatTimePaint = themeCls.getDeclaredField("chat_timePaint");
            fChatTimePaint.setAccessible(true);

            final Method mShouldDrawTimeOnMedia = cellCls.getDeclaredMethod("shouldDrawTimeOnMedia");
            mShouldDrawTimeOnMedia.setAccessible(true);

            final Method mMeasureTime = cellCls.getDeclaredMethod("measureTime", msgCls);
            final Method mOnLayout = cellCls.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class);
            final Method mDrawTimeInternal = cellCls.getDeclaredMethod("drawTimeInternal",
                    Canvas.class, float.class, boolean.class, float.class, StaticLayout.class, float.class, boolean.class);
            final Method mDrawStatusDrawable = cellCls.getDeclaredMethod("drawStatusDrawable",
                    Canvas.class, boolean.class, boolean.class, boolean.class, boolean.class, float.class, boolean.class,
                    float.class, float.class, float.class, boolean.class, boolean.class);
            final Method mDrawLockBadge = encCls.getDeclaredMethod("drawLockBadge",
                    Canvas.class, float.class, float.class, float.class, int.class, float.class);

            XposedBridge.hookMethod(mMeasureTime, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object cell = param.thisObject;
                    if (cell == null) return;

                    CharSequence cs = (CharSequence) fCurrentTimeString.get(cell);
                    TextPaint paint = (TextPaint) fChatTimePaint.get(null);
                    if (cs instanceof Spanned && cs.length() > 0 && cs.charAt(0) == '\u200D') {
                        ReplacementSpan[] spans = ((Spanned) cs).getSpans(0, 1, ReplacementSpan.class);
                        int spanWidth = 0;
                        if (spans != null && spans.length > 0 && spans[0] != null && paint != null) {
                            spanWidth = spans[0].getSize(paint, cs, 0, 1, null);
                        }
                        if (spanWidth <= 0) {
                            spanWidth = dp(12f);
                        }
                        fTimeTextWidth.setInt(cell, fTimeTextWidth.getInt(cell) + spanWidth);
                        fTimeWidth.setInt(cell, fTimeWidth.getInt(cell) + spanWidth);
                    }

                    Object curMsg = fCurrentMessageObject.get(cell);
                    Object argMsg = param.args != null && param.args.length > 0 ? param.args[0] : null;
                    if (curMsg != null) {
                        if (fOkakEncrypted.getBoolean(curMsg) && !fNoTime.getBoolean(curMsg)) {
                            // Built-in 13.4.6 measureTime already adds dp(12); add dp(2) to match dp(14) lock reserve.
                            int extra = dp(14f) - dp(12f);
                            if (extra > 0) {
                                fTimeWidth.setInt(cell, fTimeWidth.getInt(cell) + extra);
                            }
                        }
                    } else if (argMsg != null && fOkakEncrypted.getBoolean(argMsg) && !fNoTime.getBoolean(argMsg)) {
                        fTimeWidth.setInt(cell, fTimeWidth.getInt(cell) + dp(14f));
                    }
                }
            });

            XposedBridge.hookMethod(mOnLayout, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object cell = param.thisObject;
                    if (cell == null) return;
                    Object msg = fCurrentMessageObject.get(cell);
                    if (msg == null || !fOkakEncrypted.getBoolean(msg) || fNoTime.getBoolean(msg)) return;
                    Object tl = fTimeLayout.get(cell);
                    if (tl == null || tl instanceof OkakTimeStaticLayout) return;
                    CharSequence cs = (CharSequence) fCurrentTimeString.get(cell);
                    TextPaint paint = (TextPaint) fChatTimePaint.get(null);
                    if (cs == null || paint == null) return;
                    int layoutWidthArg = Math.max(1, fTimeTextWidth.getInt(cell) + dp(100f));
                    fTimeLayout.set(cell, new OkakTimeStaticLayout(cs, paint, layoutWidthArg, (float) dp(14f)));
                }
            });

            XposedBridge.hookMethod(mDrawTimeInternal, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object cell = param.thisObject;
                    if (cell == null) return;
                    Object msg = fCurrentMessageObject.get(cell);
                    boolean enc = msg != null && fOkakEncrypted.getBoolean(msg) && !fNoTime.getBoolean(msg);
                    boolean out = enc && (Boolean) mIsOutOwner.invoke(msg);
                    boolean onMedia = enc && out && (Boolean) mShouldDrawTimeOnMedia.invoke(cell);
                    ArrayDeque<DrawFrame> stack = DRAW_STACK.get();
                    if (stack == null) {
                        stack = new ArrayDeque<>();
                        DRAW_STACK.set(stack);
                    }
                    stack.push(new DrawFrame(enc, out, onMedia));
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    ArrayDeque<DrawFrame> stack = DRAW_STACK.get();
                    if (stack != null && !stack.isEmpty()) {
                        stack.pop();
                    }
                }
            });

            XposedBridge.hookMethod(mDrawStatusDrawable, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object cell = param.thisObject;
                    if (cell == null || param.args == null || param.args.length == 0 || !(param.args[0] instanceof Canvas)) return;
                    Object msg = fCurrentMessageObject.get(cell);
                    if (msg != null && fOkakEncrypted.getBoolean(msg) && !fNoTime.getBoolean(msg) && (Boolean) mIsOutOwner.invoke(msg)) {
                        Canvas canvas = (Canvas) param.args[0];
                        canvas.save();
                        canvas.translate(-(float) (dp(13f) - dp(11.5f)), 0f);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object cell = param.thisObject;
                    if (cell == null || param.args == null || param.args.length == 0 || !(param.args[0] instanceof Canvas)) return;
                    Object msg = fCurrentMessageObject.get(cell);
                    if (msg != null && fOkakEncrypted.getBoolean(msg) && !fNoTime.getBoolean(msg) && (Boolean) mIsOutOwner.invoke(msg)) {
                        ((Canvas) param.args[0]).restore();
                    }
                }
            });

            XposedBridge.hookMethod(mDrawLockBadge, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof Float)) return;
                    ArrayDeque<DrawFrame> stack = DRAW_STACK.get();
                    DrawFrame top = stack != null ? stack.peek() : null;
                    if (top != null && top.isOkakEncrypted && top.isOut) {
                        float shift = top.onMedia ? (float) (dp(23f) - dp(19f)) : (float) (dp(20.5f) - dp(19f));
                        param.args[1] = ((Float) param.args[1]) - shift;
                    }
                }
            });

            Log.i(TAG, "Applied ChatMessageCell time & lock layout hooks successfully");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to apply OkakTimeFixPatch", t);
        }
    }
}
