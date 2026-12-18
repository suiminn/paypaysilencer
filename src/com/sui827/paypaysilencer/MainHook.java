package com.sui827.paypaysilencer;

import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * PayPay の決済完了音を消音する。
 *
 * 決済音は SystemServicePaymentCompletionSensoryFeedbackProvider
 * （5.77.2 では難読化名 d2w）が MediaPlayer で再生している。
 * 難読化名はバージョンごとに変わるため、クラス名ではなく、
 * そのクラスのコルーチンに残る Kotlin の @DebugMetadata（実行時保持の注釈）に
 * 元のソース名が含まれているかをコールスタック上で判定する。
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TARGET = "jp.ne.paypay.android.app";
    private static final String MARKER = "PaymentCompletionSensoryFeedback";
    private static final String TAG = "[PayPaySilencer] ";

    // フックはプロセス単位で一度だけ入れるので、状態もプロセス単位（static）で持つ
    private static final AtomicBoolean hooked = new AtomicBoolean();
    private static final AtomicBoolean loggedMute = new AtomicBoolean();
    private static final Map<String, Boolean> classCache = new ConcurrentHashMap<>();
    private static final Set<MediaPlayer> muted =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<MediaPlayer, Boolean>()));
    // アプリが要求した音量。reset() で消音を解除するときに戻す
    private static final Map<MediaPlayer, float[]> appVolume =
            Collections.synchronizedMap(new WeakHashMap<MediaPlayer, float[]>());
    // このモジュール自身が setVolume を呼んでいる間は true（要求音量として記録しない）
    private static final ThreadLocal<Boolean> internalSetVolume = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };
    private static volatile ClassLoader appLoader;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET.equals(lpparam.packageName) || !lpparam.isFirstApplication) return;
        if (!hooked.compareAndSet(false, true)) return;
        appLoader = lpparam.classLoader;
        XposedBridge.log(TAG + "loaded in " + lpparam.processName);

        installHooks();
    }

    private void installHooks() {
        // 消音に必須な MediaPlayer 系のフック。1 本でも失敗したら全部外して何もしない
        List<XC_MethodHook.Unhook> coreHooks = new ArrayList<>();
        try {
            XC_MethodHook muteOnPlay = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    MediaPlayer mp = (MediaPlayer) param.thisObject;
                    if (muted.contains(mp) || fromPaymentFeedback()) {
                        muted.add(mp);
                        mute(mp);
                    }
                }
            };
            hookRequired(coreHooks, MediaPlayer.class, "prepareAsync", muteOnPlay);
            hookRequired(coreHooks, MediaPlayer.class, "prepare", muteOnPlay);
            hookRequired(coreHooks, MediaPlayer.class, "start", muteOnPlay);

            hookRequired(coreHooks, MediaPlayer.class, "setVolume", float.class, float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            MediaPlayer mp = (MediaPlayer) param.thisObject;
                            if (!internalSetVolume.get()) {
                                appVolume.put(mp, new float[] {
                                        ((Float) param.args[0]), ((Float) param.args[1]) });
                            }
                            if (muted.contains(mp)) {
                                param.args[0] = 0f;
                                param.args[1] = 0f;
                            }
                        }
                    });

            // 同じ MediaPlayer が別の音に使い回されたら消音を解除し、アプリが要求した音量へ戻す
            hookRequired(coreHooks, MediaPlayer.class, "reset", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    MediaPlayer mp = (MediaPlayer) param.thisObject;
                    if (muted.remove(mp)) {
                        float[] v = appVolume.remove(mp);
                        setVolumeQuietly(mp, v != null ? v[0] : 1f, v != null ? v[1] : 1f);
                    } else {
                        appVolume.remove(mp);
                    }
                }
            });
            hookRequired(coreHooks, MediaPlayer.class, "release", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    MediaPlayer mp = (MediaPlayer) param.thisObject;
                    muted.remove(mp);
                    appVolume.remove(mp);
                }
            });
        } catch (Throwable t) {
            for (XC_MethodHook.Unhook u : coreHooks) {
                try {
                    u.unhook();
                } catch (Throwable ignored) {
                }
            }
            XposedBridge.log(TAG + "required hooks failed; module disabled in this process");
            XposedBridge.log(t);
            hooked.set(false);
            return;
        }

        // 補助的なフック。無い ROM でも消音自体は動くので失敗はログだけ
        hookOptional(MediaPlayer.class, "playerSetVolume", boolean.class, float.class, float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (muted.contains((MediaPlayer) param.thisObject)) {
                            param.args[1] = 0f;
                            param.args[2] = 0f;
                        }
                    }
                });

        XC_MethodHook grantFocus = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (fromPaymentFeedback()) {
                    param.setResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
                }
            }
        };
        hookOptional(AudioManager.class, "requestAudioFocus", AudioFocusRequest.class, grantFocus);
        hookOptional(AudioManager.class, "requestAudioFocus",
                AudioManager.OnAudioFocusChangeListener.class, int.class, int.class, grantFocus);

        hookOptional(AudioManager.class, "setStreamVolume", int.class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (fromPaymentFeedback()) {
                            param.setResult(null);
                        }
                    }
                });
    }

    private static void hookRequired(List<XC_MethodHook.Unhook> installed, Class<?> clazz,
                                     String name, Object... args) throws Throwable {
        try {
            XC_MethodHook.Unhook h = XposedHelpers.findAndHookMethod(clazz, name, args);
            if (h != null) installed.add(h);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "required hook failed: " + clazz.getName() + "#" + name);
            throw t;
        }
    }

    private static void hookOptional(Class<?> clazz, String name, Object... args) {
        try {
            XposedHelpers.findAndHookMethod(clazz, name, args);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "optional hook unavailable: " + clazz.getName() + "#" + name);
        }
    }

    private static void mute(MediaPlayer mp) {
        if (loggedMute.compareAndSet(false, true)) {
            XposedBridge.log(TAG + "payment feedback detected; muting MediaPlayer");
        }
        setVolumeQuietly(mp, 0f, 0f);
    }

    private static void setVolumeQuietly(MediaPlayer mp, float left, float right) {
        Boolean prev = internalSetVolume.get();
        internalSetVolume.set(Boolean.TRUE);
        try {
            mp.setVolume(left, right);
        } catch (RuntimeException ignored) {
            // release 済みなど不正な状態でもクラッシュさせない
        } finally {
            internalSetVolume.set(prev);
        }
    }

    private static boolean fromPaymentFeedback() {
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            if (isPaymentClass(e.getClassName())) return true;
        }
        return false;
    }

    private static boolean isPaymentClass(String name) {
        if (name.startsWith("java.") || name.startsWith("android.") || name.startsWith("dalvik.")
                || name.startsWith("com.android.") || name.startsWith("de.robv.")
                || name.startsWith("com.sui827.paypaysilencer.") || name.startsWith("kotlin")
                || name.startsWith("androidx.") || name.startsWith("com.google.")
                || name.startsWith("okhttp3.")
                || name.startsWith("LSP") || name.startsWith("org.lsposed.")) {
            return false;
        }
        Boolean cached = classCache.get(name);
        if (cached != null) return cached;
        boolean hit = false;
        try {
            Class<?> c = Class.forName(name, false, appLoader);
            for (Annotation a : c.getDeclaredAnnotations()) {
                if (annotationMentions(a)) {
                    hit = true;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        classCache.put(name, hit);
        return hit;
    }

    private static boolean annotationMentions(Annotation a) {
        for (Method m : a.annotationType().getDeclaredMethods()) {
            if (m.getReturnType() != String.class || m.getParameterTypes().length != 0) continue;
            try {
                Object v = m.invoke(a);
                if (v instanceof String && ((String) v).contains(MARKER)) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }
}
