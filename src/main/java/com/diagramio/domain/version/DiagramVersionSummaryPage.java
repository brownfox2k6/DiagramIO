package com.diagramio.domain.version;

import java.util.List;

public record DiagramVersionSummaryPage(List<DiagramVersionSummary> items, long totalElements) {
}
