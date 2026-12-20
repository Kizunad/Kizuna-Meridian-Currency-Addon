package dev.kizuna.meridian.currency.client;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/** 界面绘制的兜底：正式包里画错一帧不崩游戏，同类错误只警告一次；开发和测试环境照抛，好当场抓到。 */
final class FrameGuard {
    private final boolean strict;
    private final BiConsumer<String, RuntimeException> warning;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    FrameGuard(boolean strict, BiConsumer<String, RuntimeException> warning) {
        this.strict = strict;
        this.warning = warning;
    }

    /** 画成返回 true；出错且兜住时返回 false，由调用方收拾这一帧。 */
    boolean draw(String entry, Runnable body) {
        try {
            body.run();
            return true;
        } catch (RuntimeException failure) {
            if (strict) {
                throw failure;
            }
            var trace = failure.getStackTrace();
            String where = trace.length > 0 ? trace[0].toString() : "?";
            if (warned.add(entry + failure.getClass().getName() + where)) {
                warning.accept(entry, failure);
            }
            return false;
        }
    }
}
