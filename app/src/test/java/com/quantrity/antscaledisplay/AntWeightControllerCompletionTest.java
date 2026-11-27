package com.quantrity.antscaledisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AntWeightControllerCompletionTest {
    @Test
    public void detachedListenerReceivesPersistenceFailureOnceAfterReattaching() {
        AntWeightController.CompletionDelivery delivery = new AntWeightController.CompletionDelivery();
        RecordingListener listener = new RecordingListener();
        delivery.deliverTo(listener);
        delivery.retain(current -> current.onAntPersistenceFailure("Disk full"));
        delivery.deliverTo(null);
        assertFalse(delivery.wasClaimed());

        delivery.deliverTo(listener);
        assertTrue(delivery.wasClaimed());
        assertEquals("Disk full", listener.failure);
        delivery.retain(current -> current.onAntSuccess(new Weight(), new User(), false));
        delivery.deliverTo(listener);
        assertEquals(1, listener.calls);
    }

    @Test
    public void savedMeasurementIsDeliveredOnlyOnce() {
        AntWeightController.CompletionDelivery delivery = new AntWeightController.CompletionDelivery();
        RecordingListener listener = new RecordingListener();
        delivery.retain(current -> current.onAntSuccess(new Weight(), new User(), false));
        delivery.deliverTo(listener);
        delivery.deliverTo(listener);
        assertTrue(delivery.wasClaimed());
        assertEquals(1, listener.calls);
    }

    private static final class RecordingListener implements AntWeightListener {
        int calls;
        String failure;

        @Override public void onAntProgress(AntWeightSession.Progress progress) {}
        @Override public void onAntDeviceInfo(AntDeviceInfo deviceInfo) {}
        @Override public void onAntFailure(AntWeightSession.Failure failure, String detail) {}
        @Override public void onAntSuccess(Weight weight, User user, boolean compositionUnavailable) {
            calls++;
        }

        @Override public void onAntPersistenceFailure(String message) {
            calls++;
            failure = message;
        }
    }
}
