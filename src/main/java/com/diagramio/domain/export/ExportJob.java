package com.diagramio.domain.export;

import java.util.UUID;

public record ExportJob(UUID id, ExportFormat format, Status status, boolean publicSnapshot) {
    public enum Status {
        PENDING, PROCESSING, COMPLETED, FAILED
    }
}
