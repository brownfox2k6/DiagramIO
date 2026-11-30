package com.diagramio.domain.diagram;

import java.util.List;

public record DiagramSummaryPage(List<DiagramSummary> items, long totalElements) {

    public DiagramSummaryPage {
        items = List.copyOf(items);
    }
}
