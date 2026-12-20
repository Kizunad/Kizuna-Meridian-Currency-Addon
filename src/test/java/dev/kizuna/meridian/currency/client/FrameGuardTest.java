package dev.kizuna.meridian.currency.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import org.junit.Test;

public final class FrameGuardTest {
    private final ArrayList<RuntimeException> warnings = new ArrayList<>();

    private static void broken() {
        throw new IllegalArgumentException("rectangle size must be positive");
    }

    @Test
    public void releaseSkipsTheFrameAndWarnsOnce() {
        var guard = new FrameGuard(false /* strict */, (entry, failure) -> warnings.add(failure));
        for (int frame = 0; frame < 3; frame++) {
            assertFalse(guard.draw("交易窗", FrameGuardTest::broken));
        }
        assertEquals(1, warnings.size());
        assertFalse(guard.draw("交易窗", () -> {
            throw new IllegalStateException("另一类错误");
        }));
        assertEquals(2, warnings.size());
        assertTrue(guard.draw("交易窗", () -> { }));
    }

    @Test
    public void developmentStillThrows() {
        var guard = new FrameGuard(true /* strict */, (entry, failure) -> warnings.add(failure));
        var failure = new IllegalStateException("画错了");
        assertSame(failure, assertThrows(IllegalStateException.class, () -> guard.draw("交易窗", () -> {
            throw failure;
        })));
        assertTrue(warnings.isEmpty());
    }
}
