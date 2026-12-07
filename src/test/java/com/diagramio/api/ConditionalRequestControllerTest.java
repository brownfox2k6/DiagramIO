package com.diagramio.api;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diagramio.api.diagram.DiagramController;
import com.diagramio.api.share.PublicShareController;
import com.diagramio.config.FeatureConfig;
import com.diagramio.config.SecurityConfig;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramService;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.diagramio.domain.share.ShareService;
import com.diagramio.domain.share.SharedDiagramView;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {DiagramController.class, PublicShareController.class})
@Import({SecurityConfig.class, GlobalExceptionHandler.class, FeatureConfig.class})
@TestPropertySource(properties = "diagramio.features.etag=true")
class ConditionalRequestControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID DIAGRAM_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DiagramService diagramService;

    @MockitoBean
    private ShareService shareService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @Test
    void getDiagramReturns200WithEtagAnd304OnMatchingIfNoneMatch() throws Exception {
        Diagram diagram = new Diagram(DIAGRAM_ID, "Orders", DiagramType.ERD, DiagramData.EMPTY, 3,
                false, USER_ID, USER_ID, Instant.now(), Instant.now());
        String etag = "\"d-" + DIAGRAM_ID + "-v3-priv\"";
        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.user(USER_ID))).thenReturn(diagram);

        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString())))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", etag))
                .andExpect(jsonPath("$.id").value(DIAGRAM_ID.toString()))
                .andExpect(jsonPath("$.version").value(3));

        for (String headerValue : new String[] {etag, "W/" + etag, "\"other\", " + etag, "*"}) {
            mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                            .with(user(USER_ID.toString()))
                            .header("If-None-Match", headerValue))
                    .andExpect(status().isNotModified())
                    .andExpect(header().string("ETag", etag))
                    .andExpect(content().string(""));
        }

        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString()))
                        .header("If-None-Match", "\"d-" + DIAGRAM_ID + "-v2-priv\""))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", etag))
                .andExpect(jsonPath("$.version").value(3));
    }

    @Test
    void getDiagramChecksAccessBeforeReturning304() throws Exception {
        String validLookingEtag = "\"d-" + DIAGRAM_ID + "-v1-priv\"";

        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.anonymous()))
                .thenThrow(new UnauthorizedException("Authentication required"));
        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .header("If-None-Match", validLookingEtag))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("ETag"));

        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.user(USER_ID)))
                .thenThrow(new ForbiddenException("Forbidden"));
        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString()))
                        .header("If-None-Match", "*"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("ETag"));

        doThrow(new DiagramNotFoundException("Not found"))
                .when(diagramService).getDiagramById(DIAGRAM_ID, Caller.user(USER_ID));
        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString()))
                        .header("If-None-Match", validLookingEtag))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("ETag"));
    }

    @Test
    void getSharedDiagramReturns200WithEtagAnd304OnMatchingIfNoneMatchAndChangesOnRoleChange() throws Exception {
        SharedDiagramView editView = new SharedDiagramView(DIAGRAM_ID, "Orders", DiagramType.ERD,
                DiagramData.EMPTY, ShareRole.EDIT, 1, false, Instant.now(), Instant.now());
        SharedDiagramView viewOnly = new SharedDiagramView(DIAGRAM_ID, "Orders", DiagramType.ERD,
                DiagramData.EMPTY, ShareRole.VIEW, 1, false, Instant.now(), Instant.now());
        String editEtag = "\"s-" + DIAGRAM_ID + "-v1-priv-edit\"";
        String viewEtag = "\"s-" + DIAGRAM_ID + "-v1-priv-view\"";

        when(shareService.getDiagramByShareToken("tok-1")).thenReturn(editView);
        mockMvc.perform(get("/api/v1/shares/{token}", "tok-1"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", editEtag))
                .andExpect(jsonPath("$.role").value("edit"));

        when(shareService.getDiagramByShareToken("tok-1")).thenReturn(viewOnly);
        mockMvc.perform(get("/api/v1/shares/{token}", "tok-1")
                        .header("If-None-Match", editEtag))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", viewEtag))
                .andExpect(jsonPath("$.role").value("view"));

        mockMvc.perform(get("/api/v1/shares/{token}", "tok-1")
                        .header("If-None-Match", viewEtag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", viewEtag))
                .andExpect(content().string(""));
    }

    @Test
    void getSharedDiagramReturns404WhenTokenRevokedEvenWithMatchingIfNoneMatch() throws Exception {
        when(shareService.getDiagramByShareToken("revoked-tok"))
                .thenThrow(new NotFoundException("Share token does not exist or has been revoked"));

        mockMvc.perform(get("/api/v1/shares/{token}", "revoked-tok")
                        .header("If-None-Match", "*"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("ETag"));
    }
}
