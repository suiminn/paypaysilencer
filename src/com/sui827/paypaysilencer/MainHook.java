package com.sui827.paypaysilencer;

import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Collections;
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
    private static final Map<String, Boolean> classCache = new ConcurrentHashMap<>();
    private static final Set<MediaPlayer> muted =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<MediaPlayer, Boolean>()));
    private static volatile ClassLoader appLoader;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET.equals(lpparam.packageName) || !lpparam.isFirstApplication) return;
        if (!hooked.compareAndSet(false, true)) return;
        appLoader = lpparam.classLoader;
        XposedBridge.log(TAG + "loaded in " + lpparam.processName);

        XC_MethodHook muteOnPlay = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                MediaPlayer mp = (MediaPlayer) param.thisObject;
                if (muted.contains(mp) || fromPaymentFeedback()) {
                    muted.add(mp);
                    mp.setVolume(0f, 0f);
                }
            }
        };
        XposedHelpers.findAndHookMethod(MediaPlayer.class, "prepareAsync", muteOnPlay);
        XposedHelpers.findAndHookMethod(MediaPlayer.class, "prepare", muteOnPlay);
        XposedHelpers.findAndHookMethod(MediaPlayer.class, "start", muteOnPlay);

        // 同じ MediaPlayer が別の音に使い回されたら消音を解除する
        XC_MethodHook unmuteOnReset = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                muted.remove((MediaPlayer) param.thisObject);
            }
        };
        XposedHelpers.findAndHookMethod(MediaPlayer.class, "reset", unmuteOnReset);
        XposedHelpers.findAndHookMethod(MediaPlayer.class, "release", unmuteOnReset);

        XposedHelpers.findAndHookMethod(MediaPlayer.class, "setVolume", float.class, float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (muted.contains((MediaPlayer) param.thisObject)) {
                            param.args[0] = 0f;
                            param.args[1] = 0f;
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(AudioManager.class, "requestAudioFocus", AudioFocusRequest.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (fromPaymentFeedback()) {
                            param.setResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(AudioManager.class, "setStreamVolume", int.class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (fromPaymentFeedback()) {
                            param.setResult(null);
                        }
                    }
                });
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
