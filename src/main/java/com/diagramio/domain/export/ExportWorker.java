package com.diagramio.domain.export;

public class ExportWorker {

    private final ExportQueuePort queue;
    private final DiagramRenderer renderer;

    public ExportWorker(ExportQueuePort queue, DiagramRenderer renderer) {
        this.queue = queue;
        this.renderer = renderer;
    }

    public void processNext() {
        queue.claim().ifPresent(this::process);
    }

    private void process(ExportQueuePort.Claim claim) {
        byte[] result;
        try {
            result = renderer.render(claim.format(), claim.snapshot());
            if (result.length == 0 || result.length > DiagramRenderer.MAX_RESULT_BYTES) {
                throw new IllegalArgumentException("Export result exceeds the configured size limit");
            }
        } catch (RuntimeException failure) {
            queue.retryOrFail(claim);
            return;
        }
        queue.complete(claim, result);
    }
}
