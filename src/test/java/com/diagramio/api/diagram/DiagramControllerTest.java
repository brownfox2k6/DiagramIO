package com.diagramio.api.diagram;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diagramio.api.GlobalExceptionHandler;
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
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.diagramio.domain.share.ShareService;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(DiagramController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, FeatureConfig.class})
class DiagramControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID DIAGRAM_ID = UUID.randomUUID();
    // data gửi lên là object JSON; controller chuyển thành chuỗi gọn trước khi xuống domain
    private static final String SENT_DATA = "{\"nodes\":[],\"edges\":[]}";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DiagramService diagramService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider; // SecurityConfig cần; mặc định coi mọi token là không hợp lệ

    @MockitoBean
    private ShareService shareService; // filter X-Share-Token cần; mặc định coi mọi token là không hợp lệ

    @Test
    void createReturns201ForValidRequest() throws Exception {
        when(diagramService.createDiagram(any(Diagram.class))).thenReturn(diagram());

        mockMvc.perform(post("/api/v1/diagrams")
                        .with(user(USER_ID.toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"ERD"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/v1/diagrams/" + DIAGRAM_ID));
    }

    @Test
    void createReturns400ForInvalidDiagramType() throws Exception {
        mockMvc.perform(post("/api/v1/diagrams")
                        .with(user(USER_ID.toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"BPMN"}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updateReturns200ForValidRequest() throws Exception {
        when(diagramService.updateDiagram(eq(DIAGRAM_ID), eq("Orders"), eq(DiagramType.ERD),
                eq(DiagramData.fromStorage(SENT_DATA)), eq(false), eq(Caller.user(USER_ID)), eq(1)))
                .thenReturn(diagram());

        mockMvc.perform(put("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"ERD","version":1,
                                 "data":{"nodes": [], "edges": []},"isPublic":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(DIAGRAM_ID.toString()));
    }

    @Test
    void updateReturns409ForVersionConflict() throws Exception {
        when(diagramService.updateDiagram(eq(DIAGRAM_ID), eq("Orders"), eq(DiagramType.ERD),
                eq(DiagramData.fromStorage(SENT_DATA)), eq(false), eq(Caller.user(USER_ID)), eq(1)))
                .thenThrow(new OptimisticLockConflictException(DIAGRAM_ID, 1, 2));

        mockMvc.perform(put("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"ERD","version":1,
                                 "data":{"nodes": [], "edges": []},"isPublic":false}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message")
                        .value("Diagram version conflict: requested 1, current 2"));
    }

    @Test
    void deleteReturns403ForNonOwner() throws Exception {
        doThrow(new ForbiddenException("Only the diagram owner can delete it"))
                .when(diagramService).deleteDiagram(DIAGRAM_ID, Caller.user(USER_ID));

        mockMvc.perform(delete("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .with(user(USER_ID.toString())))
                .andExpect(status().isForbidden());
    }

    @Test
    void getReturns404WhenDiagramDoesNotExist() throws Exception {
        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.anonymous()))
                .thenThrow(new DiagramNotFoundException("Diagram not found: " + DIAGRAM_ID));

        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID))
                .andExpect(status().isNotFound());
    }

    @Test
    void updateWithEditShareTokenPassesShareCallerWithoutLogin() throws Exception {
        Caller editor = Caller.shareToken(DIAGRAM_ID, ShareRole.EDIT);
        when(shareService.resolveShareToken("edit-token")).thenReturn(Optional.of(editor));
        when(diagramService.updateDiagram(eq(DIAGRAM_ID), eq("Orders"), eq(DiagramType.ERD),
                eq(DiagramData.fromStorage(SENT_DATA)), eq(false), eq(editor), eq(1)))
                .thenReturn(diagram());

        mockMvc.perform(put("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .header("X-Share-Token", "edit-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"ERD","version":1,
                                 "data":{"nodes": [], "edges": []},"isPublic":false}
                                """))
                .andExpect(status().isOk());
    }

    @Test
    void updateWithUnknownShareTokenReturns401() throws Exception {
        mockMvc.perform(put("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .header("X-Share-Token", "revoked-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Orders","diagramType":"ERD","version":1,
                                 "data":{"nodes": [], "edges": []},"isPublic":false}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deleteWithEditShareTokenIsForbidden() throws Exception {
        Caller editor = Caller.shareToken(DIAGRAM_ID, ShareRole.EDIT);
        when(shareService.resolveShareToken("edit-token")).thenReturn(Optional.of(editor));
        doThrow(new ForbiddenException("Only the diagram owner can delete it"))
                .when(diagramService).deleteDiagram(DIAGRAM_ID, editor);

        mockMvc.perform(delete("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .header("X-Share-Token", "edit-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void responseDataIsJsonObject() throws Exception {
        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.anonymous())).thenReturn(diagram());

        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodes").isArray())
                .andExpect(jsonPath("$.data.edges").isArray());
    }

        @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000", "http://localhost:5173"})
    void defaultOriginPreflightSucceedsWithoutAuthentication(String origin) throws Exception {
        mockMvc.perform(options("/api/v1/diagrams")
                        .header(HttpHeaders.ORIGIN, origin)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin));
    }

    @Test
    void disallowedOriginPreflightReturns403() throws Exception {
        mockMvc.perform(options("/api/v1/diagrams")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void getByIdOmitsEtagAndReturns200WhenEtagFlagDisabledEvenWithIfNoneMatch() throws Exception {
        when(diagramService.getDiagramById(DIAGRAM_ID, Caller.anonymous())).thenReturn(diagram());

        mockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID)
                        .header("If-None-Match", "*"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("ETag"))
                .andExpect(jsonPath("$.id").value(DIAGRAM_ID.toString()));
    }
    private Diagram diagram() {
        return new Diagram(DIAGRAM_ID, "Orders", DiagramType.ERD, DiagramData.EMPTY, 1,
                false, USER_ID, USER_ID, null, null);
    }

    @Nested
    @ContextConfiguration(initializers = CorsEnvironment.class)
    class Cors {

        private static final String APP_ORIGIN = "https://app.example.com";
        private static final String ADMIN_ORIGIN = "https://admin.example.com";
        private static final String ALLOWED_HEADERS =
                "Authorization, Content-Type, X-Share-Token, If-None-Match, Accept, Origin";
        private static final String EXPOSED_HEADERS = "Location, ETag, Retry-After, X-Total-Count";

        @Autowired
        private MockMvc corsMockMvc;

        @Autowired
        private DiagramService corsDiagramService;

        @Test
        void preflightSucceedsWithoutAuthentication() throws Exception {
            corsMockMvc.perform(options("/api/v1/diagrams")
                            .header(HttpHeaders.ORIGIN, APP_ORIGIN)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, ALLOWED_HEADERS))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP_ORIGIN))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS,
                            "GET,POST,PUT,PATCH,DELETE,OPTIONS"))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, ALLOWED_HEADERS))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600"));
        }

        @Test
        void getExposesRequiredHeadersForSecondConfiguredOrigin() throws Exception {
            when(corsDiagramService.getDiagramById(DIAGRAM_ID, Caller.anonymous())).thenReturn(diagram());

            corsMockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID).header(HttpHeaders.ORIGIN, ADMIN_ORIGIN))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, EXPOSED_HEADERS));
        }

        @Test
        void authenticatedPostExposesRequiredHeaders() throws Exception {
            when(corsDiagramService.createDiagram(any(Diagram.class))).thenReturn(diagram());

            corsMockMvc.perform(post("/api/v1/diagrams")
                            .with(user(USER_ID.toString()))
                            .header(HttpHeaders.ORIGIN, APP_ORIGIN)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"title":"Orders","diagramType":"ERD"}
                                    """))
                    .andExpect(status().isCreated())
                    .andExpect(header().exists(HttpHeaders.LOCATION))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP_ORIGIN))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, EXPOSED_HEADERS));
        }

        @ParameterizedTest
        @ValueSource(strings = {"https://preview.example.com", "http://localhost:3000", "http://localhost:5173"})
        void unlistedOriginIsForbidden(String origin) throws Exception {
            corsMockMvc.perform(get("/api/v1/diagrams/{id}", DIAGRAM_ID).header(HttpHeaders.ORIGIN, origin))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        }

        @Test
        void postWithoutOriginStillRequiresAuthentication() throws Exception {
            corsMockMvc.perform(post("/api/v1/diagrams"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Authentication required"))
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        }

        @Test
        void deniedRequestWithoutOriginStillReturnsForbidden() throws Exception {
            doThrow(new ForbiddenException("Only the diagram owner can delete it"))
                    .when(corsDiagramService).deleteDiagram(DIAGRAM_ID, Caller.user(USER_ID));

            corsMockMvc.perform(delete("/api/v1/diagrams/{id}", DIAGRAM_ID).with(user(USER_ID.toString())))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        }
    }

    static class CorsEnvironment implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                    "corsTest-systemEnvironment", Map.of("CORS_ALLOWED_ORIGINS", Cors.APP_ORIGIN + ", " + Cors.ADMIN_ORIGIN)));
        }
    }
}
