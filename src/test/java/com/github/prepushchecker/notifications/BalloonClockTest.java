package com.github.prepushchecker.notifications;

import junit.framework.TestCase;

public class BalloonClockTest extends TestCase {

    public void testDueAfterTheDelay() {
        BalloonClock c = new BalloonClock(3000, 0);
        assertFalse(c.tick(1000, false));
        assertFalse(c.tick(2900, false));
        assertTrue(c.tick(3000, false));
    }

    public void testPausedTimeDoesNotCount() {
        BalloonClock c = new BalloonClock(3000, 0);
        assertFalse(c.tick(1000, false));
        assertFalse(c.tick(60_000, true));  // IDE unfocused or pointer over the balloon
        assertFalse(c.tick(60_100, false)); // 1.1 s used
        assertFalse(c.tick(61_900, false));
        assertTrue(c.tick(62_100, false));
    }

    public void testPauseNearTheEndLeavesAMoment() {
        BalloonClock c = new BalloonClock(3000, 0);
        assertFalse(c.tick(2950, false));
        assertFalse(c.tick(3050, true));
        assertFalse(c.tick(3150, false)); // would be due at once without the grace time
        assertFalse(c.tick(3900, false));
        assertTrue(c.tick(3150 + BalloonClock.GRACE_MILLIS, false));
    }
}
