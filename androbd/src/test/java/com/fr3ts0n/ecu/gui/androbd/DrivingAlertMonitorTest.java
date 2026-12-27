package com.fr3ts0n.ecu.gui.androbd;

import org.junit.Test;
import static org.junit.Assert.*;

public class DrivingAlertMonitorTest {

    @Test
    public void noAlertWhenWithinLimits() {
        DrivingAlertMonitor m = new DrivingAlertMonitor(true, 80, true, 3500, true);
        DrivingAlertMonitor.AlertState st = m.evaluate(1000L, 65.0, 2600.0);
        assertFalse(st.speedExceeded);
        assertFalse(st.rpmExceeded);
        assertFalse(st.shouldBeep);
        assertEquals(DrivingAlertMonitor.BeepType.NONE, st.beepType);
    }

    @Test
    public void triggersSpeedBeepAndRespectsCooldown() {
        DrivingAlertMonitor m = new DrivingAlertMonitor(true, 80, true, 3500, true);

        DrivingAlertMonitor.AlertState st1 = m.evaluate(1000L, 84.0, 2900.0);
        assertTrue(st1.speedExceeded);
        assertFalse(st1.rpmExceeded);
        assertTrue(st1.shouldBeep);
        assertEquals(DrivingAlertMonitor.BeepType.SPEED, st1.beepType);

        // Within 2500ms cooldown -> still active visually, no duplicate beep
        DrivingAlertMonitor.AlertState st2 = m.evaluate(2500L, 86.0, 2900.0);
        assertTrue(st2.speedExceeded);
        assertFalse(st2.shouldBeep);

        // After 2500ms cooldown -> repeats beep
        DrivingAlertMonitor.AlertState st3 = m.evaluate(3600L, 85.0, 2900.0);
        assertTrue(st3.speedExceeded);
        assertTrue(st3.shouldBeep);
        assertEquals(DrivingAlertMonitor.BeepType.SPEED, st3.beepType);
    }

    @Test
    public void triggersRpmAndCombinedAlerts() {
        DrivingAlertMonitor m = new DrivingAlertMonitor(true, 80, true, 3500, true);

        DrivingAlertMonitor.AlertState rpmOnly = m.evaluate(1000L, 50.0, 3800.0);
        assertFalse(rpmOnly.speedExceeded);
        assertTrue(rpmOnly.rpmExceeded);
        assertTrue(rpmOnly.shouldBeep);
        assertEquals(DrivingAlertMonitor.BeepType.RPM, rpmOnly.beepType);

        DrivingAlertMonitor.AlertState both = m.evaluate(4000L, 92.0, 4100.0);
        assertTrue(both.speedExceeded);
        assertTrue(both.rpmExceeded);
        assertTrue(both.shouldBeep);
        assertEquals(DrivingAlertMonitor.BeepType.BOTH, both.beepType);
    }

    @Test
    public void hysteresisClearsAlertOnlyBelowClearThreshold() {
        DrivingAlertMonitor m = new DrivingAlertMonitor(true, 80, true, 3500, true);

        assertTrue(m.evaluate(1000L, 82.0, 2000.0).speedExceeded);
        // 78.5 km/h stays latched inside the 3 km/h hysteresis band (80 - 3 = 77)
        assertTrue(m.evaluate(1500L, 78.5, 2000.0).speedExceeded);
        // 76.5 km/h clears latch
        assertFalse(m.evaluate(2000L, 76.5, 2000.0).speedExceeded);
        // Re-breach immediately triggers beep again
        DrivingAlertMonitor.AlertState rebreach = m.evaluate(2200L, 83.0, 2000.0);
        assertTrue(rebreach.speedExceeded);
        assertTrue(rebreach.shouldBeep);
    }

    @Test
    public void mutedSoundKeepsVisualWarningWithoutBeep() {
        DrivingAlertMonitor m = new DrivingAlertMonitor(true, 80, true, 3500, false);
        DrivingAlertMonitor.AlertState st = m.evaluate(1000L, 100.0, 4500.0);
        assertTrue(st.speedExceeded);
        assertTrue(st.rpmExceeded);
        assertFalse(st.shouldBeep);
    }
}