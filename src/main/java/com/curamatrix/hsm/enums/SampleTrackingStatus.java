package com.curamatrix.hsm.enums;

import java.util.Set;

public enum SampleTrackingStatus {
    PENDING_COLLECTION,
    COLLECTED,
    DISPATCHED,
    RECEIVED_EXTERNAL,
    PROCESSING,
    REJECTED,
    RECOLLECTION_REQUIRED,
    COMPLETED,
    CANCELLED;

    public boolean canTransitionTo(SampleTrackingStatus target) {
        if (target == null || this == target) return false;
        if (target == CANCELLED) return this != COMPLETED && this != CANCELLED;
        return switch (this) {
            case PENDING_COLLECTION -> Set.of(COLLECTED, REJECTED, RECOLLECTION_REQUIRED).contains(target);
            case COLLECTED -> Set.of(DISPATCHED, PROCESSING, RECEIVED_EXTERNAL, REJECTED, RECOLLECTION_REQUIRED, COMPLETED).contains(target);
            case DISPATCHED -> Set.of(RECEIVED_EXTERNAL, PROCESSING, REJECTED, RECOLLECTION_REQUIRED, COMPLETED).contains(target);
            case RECEIVED_EXTERNAL -> Set.of(PROCESSING, REJECTED, RECOLLECTION_REQUIRED, COMPLETED).contains(target);
            case PROCESSING -> Set.of(COMPLETED, REJECTED, RECOLLECTION_REQUIRED).contains(target);
            case REJECTED -> Set.of(RECOLLECTION_REQUIRED, COLLECTED).contains(target);
            case RECOLLECTION_REQUIRED -> Set.of(COLLECTED).contains(target);
            case COMPLETED, CANCELLED -> false;
        };
    }
}
