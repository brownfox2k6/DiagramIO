package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.features.etag=true")
class EtagConditionalRequestE2eTest extends E2eTestBase {

    @Test
    void diagramGetReturnsEtag304OnMatchAndChangesOnPutVisibilityAndRestore() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode v1Payload = dataWith("v1");

        // GET v1 -> 200 + ETag
        Res getV1 = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(getV1, 200);
        String etag1 = getV1.header("ETag");
        assertThat(etag1).isEqualTo("\"d-" + id + "-v1-priv\"");

        // Matching If-None-Match variants -> 304 empty body + ETag
        for (String header : new String[] {etag1, "W/" + etag1, "\"other\", " + etag1, "*"}) {
            Res notModified = get(API + "/diagrams/" + id)
                    .as(owner)
                    .header("If-None-Match", header)
                    .send();
            assertStatus(notModified, 304);
            assertThat(notModified.body()).isEmpty();
            assertThat(notModified.header("ETag")).isEqualTo(etag1);
        }

        // PUT v1 -> v2 invalidates old ETag
        JsonNode v2Payload = dataWith("v2");
        assertStatus(updateDiagram(owner, id, "Updated", "UML", 1, v2Payload, false), 200);
        Res getV2 = get(API + "/diagrams/" + id)
                .as(owner)
                .header("If-None-Match", etag1)
                .send();
        assertStatus(getV2, 200);
        String etag2 = getV2.header("ETag");
        assertThat(etag2).isEqualTo("\"d-" + id + "-v2-priv\"").isNotEqualTo(etag1);
        assertThat(getV2.json().path("version").asInt()).isEqualTo(2);
        assertThat(getV2.json().path("data")).isEqualTo(v2Payload);

        // Visibility change isPublic false -> true changes ETag (-pub)
        setPublic(owner, id, true);
        Res getV3 = get(API + "/diagrams/" + id)
                .as(owner)
                .header("If-None-Match", etag2)
                .send();
        assertStatus(getV3, 200);
        String etag3 = getV3.header("ETag");
        assertThat(etag3).isEqualTo("\"d-" + id + "-v3-pub\"").isNotEqualTo(etag2);

        // Snapshot + restore bumps version and changes ETag
        String snapId = createVersion(owner, id, "snap-v3").path("id").asText();
        assertStatus(post(API + "/diagrams/" + id + "/versions/" + snapId + "/restore").as(owner).send(), 200);
        Res getV4 = get(API + "/diagrams/" + id)
                .as(owner)
                .header("If-None-Match", etag3)
                .send();
        assertStatus(getV4, 200);
        String etag4 = getV4.header("ETag");
        assertThat(etag4).isEqualTo("\"d-" + id + "-v4-pub\"").isNotEqualTo(etag3);
        assertThat(getV4.json().path("version").asInt()).isEqualTo(4);
        assertThat(getV4.json().path("data")).isEqualTo(v2Payload);
    }

    @Test
    void publicShareGetReturnsEtag304OnMatchAndChangesWhenRoleOrDiagramChanges() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "edit");
        String shareId = share.path("id").asText();
        String token = share.path("shareToken").asText();

        Res getEdit = get(API + "/shares/" + token).send();
        assertStatus(getEdit, 200);
        String editEtag = getEdit.header("ETag");
        assertThat(editEtag).isEqualTo("\"s-" + id + "-v1-priv-edit\"");

        Res notModified = get(API + "/shares/" + token)
                .header("If-None-Match", editEtag)
                .send();
        assertStatus(notModified, 304);
        assertThat(notModified.body()).isEmpty();
        assertThat(notModified.header("ETag")).isEqualTo(editEtag);

        // Downgrade role edit -> view changes ETag immediately
        assertStatus(patch(API + "/diagrams/" + id + "/shares/" + shareId)
                .as(owner).json(obj("role", "view")).send(), 200);
        Res getView = get(API + "/shares/" + token)
                .header("If-None-Match", editEtag)
                .send();
        assertStatus(getView, 200);
        String viewEtag = getView.header("ETag");
        assertThat(viewEtag).isEqualTo("\"s-" + id + "-v1-priv-view\"").isNotEqualTo(editEtag);
        assertThat(getView.json().path("role").asText()).isEqualTo("view");

        Res notModifiedView = get(API + "/shares/" + token)
                .header("If-None-Match", viewEtag)
                .send();
        assertStatus(notModifiedView, 304);
        assertThat(notModifiedView.body()).isEmpty();

        // Diagram update bumps version -> ETag changes again
        assertStatus(updateDiagram(owner, id, "Share Updated", "UML", 1, dataWith("shared-v2"), false), 200);
        Res getV2 = get(API + "/shares/" + token)
                .header("If-None-Match", viewEtag)
                .send();
        assertStatus(getV2, 200);
        assertThat(getV2.header("ETag")).isEqualTo("\"s-" + id + "-v2-priv-view\"").isNotEqualTo(viewEtag);
    }

    @Test
    void revokedOrUnauthorizedCallersNeverReceive304EvenWithMatchingIfNoneMatch() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        setPublic(owner, id, true);

        Res publicRead = get(API + "/diagrams/" + id).send();
        assertStatus(publicRead, 200);
        String publicEtag = publicRead.header("ETag");
        assertThat(publicEtag).isNotBlank();

        // Make private again -> anonymous caller with old ETag or * must receive 401
        setPublic(owner, id, false);
        Res ownerRead = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(ownerRead, 200);
        String ownerEtag = ownerRead.header("ETag");

        assertError(get(API + "/diagrams/" + id).header("If-None-Match", publicEtag).send(), 401);
        assertError(get(API + "/diagrams/" + id).header("If-None-Match", "*").send(), 401);

        // Stranger with owner's ETag or * must receive 403
        assertError(get(API + "/diagrams/" + id).as(stranger).header("If-None-Match", ownerEtag).send(), 403);
        assertError(get(API + "/diagrams/" + id).as(stranger).header("If-None-Match", "*").send(), 403);

        // Revoked share link with old ETag or * must receive 404 / 401
        JsonNode share = createShare(owner, id, "view");
        String shareId = share.path("id").asText();
        String token = share.path("shareToken").asText();
        String shareEtag = get(API + "/shares/" + token).send().header("ETag");
        assertThat(shareEtag).isNotBlank();

        assertStatus(delete(API + "/diagrams/" + id + "/shares/" + shareId).as(owner).send(), 204);
        assertError(get(API + "/shares/" + token).header("If-None-Match", shareEtag).send(), 404);
        assertError(get(API + "/shares/" + token).header("If-None-Match", "*").send(), 404);
        assertError(get(API + "/diagrams/" + id).share(token).header("If-None-Match", ownerEtag).send(), 401);

        // Deleted diagram with matching ETag must receive 404
        assertStatus(delete(API + "/diagrams/" + id).as(owner).send(), 204);
        assertError(get(API + "/diagrams/" + id).as(owner).header("If-None-Match", ownerEtag).send(), 404);
    }

    @Test
    void openApiDocumentsIfNoneMatchEtagAnd304OnBothReadEndpoints() {
        Res docs = get("/v3/api-docs").send();
        assertStatus(docs, 200);
        JsonNode paths = docs.json().path("paths");

        for (String path : new String[] {API + "/diagrams/{id}", API + "/shares/{token}"}) {
            JsonNode getOp = paths.path(path).path("get");
            assertThat(getOp.path("parameters"))
                    .anyMatch(p -> "header".equals(p.path("in").asText())
                            && "If-None-Match".equals(p.path("name").asText()));
            JsonNode responses = getOp.path("responses");
            assertThat(responses.path("200").path("headers").has("ETag")).isTrue();
            assertThat(responses.path("304").path("headers").has("ETag")).isTrue();
        }
    }
}
