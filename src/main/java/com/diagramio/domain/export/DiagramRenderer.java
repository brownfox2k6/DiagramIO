package com.diagramio.domain.export;

import com.diagramio.domain.diagram.DiagramData;

public interface DiagramRenderer {
    int MAX_RESULT_BYTES = 4 * 1024 * 1024;

    byte[] render(ExportFormat format, DiagramData diagram);
}
