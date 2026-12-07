package com.diagramio.api;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.share.SharedDiagramView;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Shared HTTP Conditional Request (ETag / If-None-Match -> 304 Not Modified) helper for API controllers.
 * Callers must authorize and load the target resource BEFORE calling {@link #respond}.
 */
public final class ConditionalRequestSupport {

    private ConditionalRequestSupport() {
    }

    public static String etagForDiagram(Diagram diagram) {
        return "\"d-" + diagram.getId()
                + "-v" + diagram.getVersion()
                + "-" + (diagram.isPublic() ? "pub" : "priv")
                + "\"";
    }

    public static String etagForSharedDiagram(SharedDiagramView view) {
        return "\"s-" + view.getDiagramId()
                + "-v" + view.getVersion()
                + "-" + (view.isPublic() ? "pub" : "priv")
                + "-" + view.getRole().value()
                + "\"";
    }

    public static boolean matchesIfNoneMatch(String ifNoneMatchHeader, String currentEtag) {
        if (ifNoneMatchHeader == null || ifNoneMatchHeader.isBlank() || currentEtag == null) {
            return false;
        }
        boolean inQuotes = false;
        boolean escaped = false;
        int start = 0;
        for (int i = 0; i < ifNoneMatchHeader.length(); i++) {
            char ch = ifNoneMatchHeader.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\' && inQuotes) {
                escaped = true;
                continue;
            }
            if (ch == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (ch == ',' && !inQuotes) {
                if (tokenMatches(ifNoneMatchHeader.substring(start, i), currentEtag)) {
                    return true;
                }
                start = i + 1;
            }
        }
        return tokenMatches(ifNoneMatchHeader.substring(start), currentEtag);
    }

    public static <T> ResponseEntity<T> respond(
            FeatureFlags featureFlags,
            String ifNoneMatchHeader,
            String etag,
            Supplier<T> bodySupplier) {
        if (featureFlags == null || !featureFlags.etag()) {
            return ResponseEntity.ok(bodySupplier.get());
        }
        if (matchesIfNoneMatch(ifNoneMatchHeader, etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).build();
        }
        return ResponseEntity.ok().eTag(etag).body(bodySupplier.get());
    }

    private static boolean tokenMatches(String rawToken, String currentEtag) {
        String token = rawToken.trim();
        if (token.isEmpty()) {
            return false;
        }
        if ("*".equals(token)) {
            return true;
        }
        String candidate = token.startsWith("W/") ? token.substring(2) : token;
        return currentEtag.equals(candidate);
    }
}
