package com.fr3ts0n.ecu.gui.androbd.fuel;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FuelEconomyCalculatorTest {
    @Test public void calculatesPetrolEconomy() {
        assertEquals(20.0, FuelEconomyCalculator.petrolKmPerLitre(200, 10), 0.0001);
    }
    @Test public void calculatesCngEconomy() {
        assertEquals(25.0, FuelEconomyCalculator.cngKmPerKg(250, 10), 0.0001);
    }
    @Test public void calculatesCostPerKm() {
        assertEquals(5.0, FuelEconomyCalculator.costPerKm(500, 100), 0.0001);
    }
    @Test public void integratesSpeedAndFuelRate() {
        assertEquals(1.0, FuelEconomyCalculator.distanceFromSpeed(60, 60), 0.0001);
        assertEquals(0.1, FuelEconomyCalculator.litresFromFuelRate(6, 60), 0.0001);
    }
    @Test public void invalidFuelVolumeIsNotReportedAsEconomy() {
        assertTrue(Double.isNaN(FuelEconomyCalculator.petrolKmPerLitre(100, 0)));
    }
}
