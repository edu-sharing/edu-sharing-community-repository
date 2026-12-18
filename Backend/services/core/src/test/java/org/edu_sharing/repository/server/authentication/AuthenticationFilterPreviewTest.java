package org.edu_sharing.repository.server.authentication;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.security.MutableAuthenticationService;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessAuthenticator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.REST_AUDIENCE;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.jwt;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.request;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.verified;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** How the {@link AuthenticationFilterPreview} treats a bearer token for the REST audience (F-008): behind the JwtRequestLocalSessionFilter as in web.xml. */
class AuthenticationFilterPreviewTest {

    private static final String INVALID = "Bearer error=\"invalid_token\"";

    private final AuthenticationFilterPreview underTest = new AuthenticationFilterPreview();
    private OAuth2TokenService tokenService;
    private AuthenticationToolAPI authTool;
    private MutableAuthenticationService authenticationService;
    private MockedStatic<ApplicationInfoList> homeRepository;
    private MockedStatic<AuthenticationToolAPI> authToolStatic;
    private MockedStatic<AlfAppContextGate> gate;

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = AuthenticationFilterPreview.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @BeforeEach
    void setUp() throws Exception {
        tokenService = mock(OAuth2TokenService.class);
        authTool = mock(AuthenticationToolAPI.class);
        authenticationService = mock(MutableAuthenticationService.class);
        set(underTest, "oAuth2TokenService", tokenService);
        set(underTest, "delegatedAccessAuthenticator", new DelegatedAccessAuthenticator(tokenService, mock(DPoPProofValidator.class), () -> null, () -> authTool));

        homeRepository = RestBearerTestSupport.homeRepository();
        authToolStatic = Mockito.mockStatic(AuthenticationToolAPI.class);
        authToolStatic.when(AuthenticationToolAPI::getInstance).thenReturn(authTool);
        ServiceRegistry registry = mock(ServiceRegistry.class);
        when(registry.getAuthenticationService()).thenReturn(authenticationService);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(ServiceRegistry.SERVICE_REGISTRY)).thenReturn(registry);
        gate = Mockito.mockStatic(AlfAppContextGate.class);
        gate.when(AlfAppContextGate::getApplicationContext).thenReturn(context);
    }

    @AfterEach
    void tearDown() {
        homeRepository.close();
        authToolStatic.close();
        gate.close();
    }

    private static void assertRefused(RestBearerTestSupport.Response response) throws Exception {
        assertEquals(401, response.status.get());
        assertEquals(INVALID, response.headers.get("WWW-Authenticate"));
        verify(response.mock, never()).sendError(org.mockito.ArgumentMatchers.anyInt());
        verify(response.mock, never()).sendError(org.mockito.ArgumentMatchers.anyInt(), anyString());
        verify(response.mock, never()).sendRedirect(anyString());
    }

    private void assertNoLogin(HttpServletRequest request, FilterChain chain) throws Exception {
        verify(chain, never()).doFilter(any(ServletRequest.class), any());
        verify(tokenService, never()).extractUsername(anyString());
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
        verify(authTool, never()).getTicketFromSession(any());
        verify(request, never()).getSession();
        verify(request, never()).getSession(org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("F-008 AC-1 decides from the aud of the token before the signature, the ticket and the session")
    void decidesBeforeTheSignatureTheTicketAndTheSession() throws Exception {
        // Arrange
        HttpServletRequest request = request("GET", "/preview", null, "Bearer " + jwt(REST_AUDIENCE), false);
        when(request.getParameter("ticket")).thenReturn("TICKET_1");
        when(request.getParameter("sig")).thenReturn("signature");
        when(request.getParameter("courseId")).thenReturn("course");
        when(request.getParameter("resourceId")).thenReturn("resource");
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        assertRefused(response);
        assertNoLogin(request, chain);
        verify(request, never()).getParameter("ticket");
        verify(request, never()).getParameter("sig");
    }

    @Test
    @DisplayName("F-008 AC-2 logs the user of the token into the request local session, no other authentication of the request counts")
    void logsTheUserOfTheTokenIntoTheRequestLocalSession() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "alice", true));
        HttpServletRequest request = request("GET", "/preview", null, "Bearer " + jwt(REST_AUDIENCE), true);
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(request.getParameter("ticket")).thenReturn("TICKET_1");
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        verify(authTool).authenticateUser("alice", session, CCConstants.AUTH_TYPE_OAUTH);
        verify(chain).doFilter(request, response.mock);
        verify(request, never()).getParameter("ticket");
        verify(authenticationService).clearCurrentSecurityContext();
        assertEquals(200, response.status.get());
    }

    @Test
    @DisplayName("F-008 AC-46 a token for the rest audience is accepted in a request-local request only, otherwise answered as on any other path")
    void aTokenForTheRestAudienceIsAcceptedInARequestLocalRequestOnly() throws Exception {
        // Arrange: the session filter did not mark this request
        HttpServletRequest unmarked = request("GET", "/preview", null, "Bearer " + jwt(REST_AUDIENCE), false);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(unmarked, response.mock, chain);

        // Assert
        assertRefused(response);
        assertNoLogin(unmarked, chain);
    }

    @Test
    @DisplayName("F-008 AC-4 a token for the rest audience is answered with 401 and never logged in on a path that is not request-local")
    void aTokenForTheRestAudienceOnAPathThatIsNotRequestLocalIsAnsweredWith401() throws Exception {
        // Arrange: a mapping of the filter to a path that the session filter does not cover
        HttpServletRequest request = request("GET", "/preview/other", null, "Bearer " + jwt(REST_AUDIENCE), false);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        assertRefused(response);
        assertNoLogin(request, chain);
    }

    @Test
    @DisplayName("F-008 AC-42 a token that cannot be verified or whose user cannot be logged in is answered with 401 without a text and without redirect")
    void aTokenThatCannotBeVerifiedIsAnsweredWith401WithoutAText() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString()))
                .thenReturn(null)
                .thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "unknown", true))
                .thenThrow(new IllegalStateException("secret detail of the failure"));
        doThrow(new IllegalStateException("secret detail of the failure")).when(authTool).authenticateUser(eq("unknown"), any(), anyString());

        for (int attempt = 0; attempt < 3; attempt++) {
            HttpServletRequest request = request("GET", "/preview", null, "Bearer " + jwt(REST_AUDIENCE), true);
            RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
            FilterChain chain = mock(FilterChain.class);

            // Act
            underTest.doFilter(request, response.mock, chain);

            // Assert
            assertRefused(response);
            verify(chain, never()).doFilter(any(ServletRequest.class), any());
            assertFalse(response.body.toString().contains("secret"));
        }
    }

    @Test
    @DisplayName("F-008 AC-43 a token for the rest audience in the accessToken parameter is answered with 401")
    void aTokenForTheRestAudienceInTheParameterIsAnsweredWith401() throws Exception {
        // Arrange
        String restToken = jwt(REST_AUDIENCE);
        List<HttpServletRequest> requests = List.of(
                request("GET", "/preview", "nodeId=1&accessToken=" + restToken, null, false),
                request("GET", "/preview", "accessToken=" + restToken, "Bearer " + jwt("legacy-client-id"), false),
                // a request with a bearer header and a parameter of which at least one carries the REST audience
                request("GET", "/preview", "accessToken=" + jwt("legacy-client-id"), "Bearer " + restToken, true),
                request("GET", "/preview", "accessToken=" + restToken, "Bearer " + restToken, true));

        for (HttpServletRequest request : requests) {
            RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
            FilterChain chain = mock(FilterChain.class);

            // Act
            underTest.doFilter(request, response.mock, chain);

            // Assert
            assertRefused(response);
            assertNoLogin(request, chain);
        }
    }

    @Test
    @DisplayName("F-008 AC-8 a malformed bearer header is answered with 401 and never logs in")
    void aMalformedBearerHeaderIsAnsweredWith401() throws Exception {
        // Arrange
        String jwt = jwt("legacy-client-id");
        for (String header : List.of("Bearer" + jwt, "Bearer\t" + jwt, "Bearer ", "Bearer")) {
            HttpServletRequest request = request("GET", "/preview", null, header, false);
            RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
            FilterChain chain = mock(FilterChain.class);

            // Act
            underTest.doFilter(request, response.mock, chain);

            // Assert
            assertRefused(response);
            assertNoLogin(request, chain);
        }
    }

    @Test
    @DisplayName("F-008 AC-53 a key bound or restricted token for the rest audience on the preview is answered with 401 and the DPoP challenge")
    void aKeyBoundTokenForTheRestAudienceOnThePreviewIsAnsweredWith401() throws Exception {
        // Arrange
        List<Map<String, Object>> delegated = List.of(Map.of("cnf", Map.of("jkt", "thumbprint")), Map.of("node", "node-1"), Map.of("actions", List.of("read")));
        for (Map<String, Object> claims : delegated) {
            when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(claims), "alice", true));
            HttpServletRequest request = request("GET", "/preview", null, "Bearer " + jwt(REST_AUDIENCE), true);
            RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
            FilterChain chain = mock(FilterChain.class);

            // Act
            underTest.doFilter(request, response.mock, chain);

            // Assert
            assertEquals(401, response.status.get());
            assertEquals("DPoP error=\"invalid_token\", error_description=\"the token must be used with the DPoP scheme\"", response.headers.get("WWW-Authenticate"));
            verify(chain, never()).doFilter(any(ServletRequest.class), any());
            verify(response.mock, never()).sendRedirect(anyString());
        }
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
    }

    @Test
    @DisplayName("F-008 AC-6 a token without the rest audience in the parameter is handled as before")
    void aTokenWithoutTheRestAudienceIsHandledAsBefore() throws Exception {
        // Arrange
        String legacy = jwt("legacy-client-id");
        when(tokenService.getAccessToken(any(HttpServletRequest.class))).thenCallRealMethod();
        when(tokenService.extractUsername(legacy)).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "alice", false));
        HttpSession session = mock(HttpSession.class);
        HttpServletRequest request = request("GET", "/preview", "accessToken=" + legacy, null, false);
        when(request.getSession()).thenReturn(session);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        verify(authTool).authenticateUser("alice", session, CCConstants.AUTH_TYPE_OAUTH);
        verify(chain).doFilter(request, response.mock);
        assertEquals(200, response.status.get());
    }
}
