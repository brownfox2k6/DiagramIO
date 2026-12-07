package com.diagramio.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.share.SharedDiagramView;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ConditionalRequestSupportTest {

    @Test
    void etagForDiagramIncludesIdVersionAndVisibility() {
        UUID id = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Diagram privateV1 = new Diagram(id, "Title", DiagramType.UML, DiagramData.EMPTY, 1,
                false, ownerId, ownerId, Instant.now(), Instant.now());
        Diagram privateV2 = new Diagram(id, "Title", DiagramType.UML, DiagramData.EMPTY, 2,
                false, ownerId, ownerId, Instant.now(), Instant.now());
        Diagram publicV2 = new Diagram(id, "Title", DiagramType.UML, DiagramData.EMPTY, 2,
                true, ownerId, ownerId, Instant.now(), Instant.now());

        assertThat(ConditionalRequestSupport.etagForDiagram(privateV1))
                .isEqualTo("\"d-" + id + "-v1-priv\"");
        assertThat(ConditionalRequestSupport.etagForDiagram(privateV2))
                .isEqualTo("\"d-" + id + "-v2-priv\"");
        assertThat(ConditionalRequestSupport.etagForDiagram(publicV2))
                .isEqualTo("\"d-" + id + "-v2-pub\"");
    }

    @Test
    void etagForSharedDiagramIncludesDiagramIdVersionVisibilityAndShareRole() {
        UUID diagramId = UUID.randomUUID();
        SharedDiagramView editView = new SharedDiagramView(diagramId, "Title", DiagramType.ERD,
                DiagramData.EMPTY, ShareRole.EDIT, 1, false, Instant.now(), Instant.now());
        SharedDiagramView readOnlyView = new SharedDiagramView(diagramId, "Title", DiagramType.ERD,
                DiagramData.EMPTY, ShareRole.VIEW, 1, false, Instant.now(), Instant.now());
        SharedDiagramView publicV2View = new SharedDiagramView(diagramId, "Title", DiagramType.ERD,
                DiagramData.EMPTY, ShareRole.VIEW, 2, true, Instant.now(), Instant.now());

        assertThat(ConditionalRequestSupport.etagForSharedDiagram(editView))
                .isEqualTo("\"s-" + diagramId + "-v1-priv-edit\"");
        assertThat(ConditionalRequestSupport.etagForSharedDiagram(readOnlyView))
                .isEqualTo("\"s-" + diagramId + "-v1-priv-view\"");
        assertThat(ConditionalRequestSupport.etagForSharedDiagram(publicV2View))
                .isEqualTo("\"s-" + diagramId + "-v2-pub-view\"");
    }

    @Test
    void matchesIfNoneMatchHandlesExactWeakCommaSeparatedWildcardAndNonMatches() {
        String etag = "\"d-123-v1-priv\"";

        assertThat(ConditionalRequestSupport.matchesIfNoneMatch(etag, etag)).isTrue();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("W/" + etag, etag)).isTrue();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("\"other\", W/" + etag + ", \"another\"", etag))
                .isTrue();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("*", etag)).isTrue();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch(" * ", etag)).isTrue();

        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("\"other\"", etag)).isFalse();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("\"d-123-v2-priv\"", etag)).isFalse();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("d-123-v1-priv", etag)).isFalse();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch(null, etag)).isFalse();
        assertThat(ConditionalRequestSupport.matchesIfNoneMatch("   ", etag)).isFalse();
    }

    @Test
    void respondReturnsPlain200WithoutEtagWhenFlagDisabled() {
        String etag = "\"d-123-v1-priv\"";

        ResponseEntity<String> exactRes = ConditionalRequestSupport.respond(
                FeatureFlags.allDisabled(), etag, etag, () -> "payload");
        assertThat(exactRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exactRes.getHeaders().getETag()).isNull();
        assertThat(exactRes.getBody()).isEqualTo("payload");

        ResponseEntity<String> wildcardRes = ConditionalRequestSupport.respond(
                FeatureFlags.allDisabled(), "*", etag, () -> "payload");
        assertThat(wildcardRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(wildcardRes.getHeaders().getETag()).isNull();
        assertThat(wildcardRes.getBody()).isEqualTo("payload");
    }

    @Test
    void respondReturns304WithoutInvokingBodySupplierWhenFlagEnabledAndMatched() {
        String etag = "\"d-123-v1-priv\"";
        AtomicBoolean called = new AtomicBoolean(false);

        ResponseEntity<String> res = ConditionalRequestSupport.respond(
                etagEnabledFlags(), etag, etag, () -> {
                    called.set(true);
                    return "payload";
                });

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(res.getHeaders().getETag()).isEqualTo(etag);
        assertThat(res.getBody()).isNull();
        assertThat(called).isFalse();
    }

    @Test
    void respondReturns200WithEtagWhenFlagEnabledAndNotMatchedOrHeaderMissing() {
        String etag = "\"d-123-v2-priv\"";

        ResponseEntity<String> noHeader = ConditionalRequestSupport.respond(
                etagEnabledFlags(), null, etag, () -> "payload");
        assertThat(noHeader.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(noHeader.getHeaders().getETag()).isEqualTo(etag);
        assertThat(noHeader.getBody()).isEqualTo("payload");

        ResponseEntity<String> stale = ConditionalRequestSupport.respond(
                etagEnabledFlags(), "\"d-123-v1-priv\"", etag, () -> "payload");
        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stale.getHeaders().getETag()).isEqualTo(etag);
        assertThat(stale.getBody()).isEqualTo("payload");
    }

    private static FeatureFlags etagEnabledFlags() {
        return new FeatureFlags(false, false, false, true, false, false, false, false);
    }
}
