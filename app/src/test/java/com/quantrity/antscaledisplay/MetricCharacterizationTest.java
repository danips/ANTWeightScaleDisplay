package com.quantrity.antscaledisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class MetricCharacterizationTest {
    @Test
    public void metricCodesAreStableAndUnique() {
        Set<Integer> codes = new HashSet<>();
        for (Metric metric : Metric.values()) {
            assertTrue("Duplicate code for " + metric, codes.add(metric.getMetricCode()));
        }
        assertEquals(-1, Metric.UNDEFINED.getMetricCode());
        assertEquals(1, Metric.WEIGHT.getMetricCode());
        assertEquals(21, Metric.RIGHTLEGMUSCLEMASS.getMetricCode());
    }

    @Test
    public void everySupportedMetricMapsToGraphAndIconResources() {
        for (Metric metric : Metric.values()) {
            if (metric == Metric.UNDEFINED || metric == Metric.HEIGHT) continue;
            assertNotEquals(0, metric.getGraphId());
            assertNotEquals(0, metric.getIconRes());
            assertNotEquals(0, metric.getLabelRes());
            assertEquals(metric, Metric.fromGraphId(metric.getGraphId()));
        }
    }

    @Test
    public void representativeMappingsRemainStable() {
        assertEquals(R.id.graph_weight, Metric.WEIGHT.getGraphId());
        assertEquals(R.id.graph_percentFat, Metric.PERCENTFAT.getGraphId());
        assertEquals(R.id.graph_leftLegMuscleMass, Metric.LEFTLEGMUSCLEMASS.getGraphId());
        assertEquals(R.drawable.ic_weight, Metric.WEIGHT.getIconRes());
        assertEquals(R.drawable.ic_left_leg, Metric.LEFTLEGMUSCLEMASS.getIconRes());
    }
}
