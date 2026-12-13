package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.export.DiagramExportService;
import com.diagramio.domain.export.ExportQueuePort;
import com.diagramio.domain.export.ExportWorker;
import com.diagramio.infrastructure.export.GraphDiagramRenderer;
import com.diagramio.infrastructure.export.PostgresExportStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
class DiagramExportConfig {

    @Bean
    PostgresExportStore postgresExportStore(JdbcTemplate jdbc) {
        return new PostgresExportStore(jdbc);
    }

    @Bean
    DiagramExportService diagramExportService(DiagramRepository diagrams, FeatureFlags flags, PostgresExportStore store,
                                               TransactionRunner transactions) {
        return new DiagramExportService(new DiagramAccess(diagrams, flags), store, store, transactions);
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("export-worker")
    @EnableScheduling
    static class WorkerConfig {

        @Bean
        ExportSchedule exportSchedule(ExportQueuePort queue, ObjectMapper mapper) {
            ExportWorker worker = new ExportWorker(queue, new GraphDiagramRenderer(mapper));
            return new ExportSchedule(worker, queue);
        }
    }

    static class ExportSchedule {

        private final ExportWorker worker;
        private final ExportQueuePort queue;

        ExportSchedule(ExportWorker worker, ExportQueuePort queue) {
            this.worker = worker;
            this.queue = queue;
        }

        @Scheduled(fixedDelayString = "${diagramio.exports.poll-delay-ms:250}")
        void process() {
            worker.processNext();
        }

        @Scheduled(fixedDelay = 30_000)
        void cleanup() {
            queue.removeExpired();
        }
    }
}
