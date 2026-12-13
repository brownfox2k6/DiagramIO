package com.diagramio.domain.export;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.diagram.DiagramMetadata;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.NotFoundException;
import java.util.UUID;

public class DiagramExportService {

    public record Download(ExportFormat format, byte[] content) {}

    private final DiagramAccess access;
    private final ExportJobRepository jobs;
    private final ExportQueuePort queue;
    private final TransactionRunner transactions;

    public DiagramExportService(DiagramAccess access, ExportJobRepository jobs, ExportQueuePort queue,
                                TransactionRunner transactions) {
        this.access = access;
        this.jobs = jobs;
        this.queue = queue;
        this.transactions = transactions;
    }

    public ExportJob request(UUID diagramId, Caller caller, ExportFormat format) {
        return transactions.inTransaction(() -> {
            DiagramWriteMetadata diagram = access.requireWriteMetadata(diagramId, caller, Permission.VIEW);
            ExportJob job = new ExportJob(UUID.randomUUID(), format, ExportJob.Status.PENDING,
                    diagram.isPublic());
            queue.enqueue(diagramId, job, diagram.version());
            return job;
        });
    }

    public ExportJob status(UUID diagramId, Caller caller, UUID jobId) {
        DiagramMetadata diagram = access.requireMetadata(diagramId, caller, Permission.VIEW);
        ExportJob job = jobs.find(diagramId, jobId).orElseThrow(DiagramExportService::missingJob);
        if (diagram.isPublic() && !job.publicSnapshot()) {
            access.check(diagram, caller, Permission.VIEW_HISTORY);
        }
        return job;
    }

    public Download download(UUID diagramId, Caller caller, UUID jobId) {
        ExportJob job = status(diagramId, caller, jobId);
        if (job.status() != ExportJob.Status.COMPLETED) {
            throw new ConflictException("Export result is not available");
        }
        return new Download(job.format(),
                jobs.findCompletedResult(diagramId, jobId).orElseThrow(DiagramExportService::missingJob));
    }

    private static NotFoundException missingJob() {
        return new NotFoundException("Export job not found");
    }
}
