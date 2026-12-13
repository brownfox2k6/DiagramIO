package com.diagramio.domain.export;

import java.util.Locale;

public enum ExportFormat {
    JSON, SVG, PNG;

    public String extension() {
        return name().toLowerCase(Locale.ROOT);
    }
}
