package org.edu_sharing.repository.server.authentication;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.edu_sharing.alfresco.service.guest.GuestService;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationTool;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.RepoFactory;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessAuthenticator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import java.util.List;
import java.util.Map;

import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.REST_AUDIENCE;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.jwt;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.request;
import static org.edu_sharing.repository.server.authentication.RestBearerTestSupport.verified;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** How the {@link AuthenticationFilter} treats a bearer token for the REST audience (F-008): behind the JwtRequestLocalSessionFilter as in web.xml. */
class AuthenticationFilterTest {

    private static final String INVALID = "Bearer error=\"invalid_token\"";

    private final AuthenticationFilter underTest = new AuthenticationFilter();
    private OAuth2TokenService tokenService;
    private AuthenticationToolAPI authTool;
    private AuthenticationTool repoAuthTool;
    private GuestService guestService;
    private DelegatedAccessAuthenticator delegated;
    private MockedStatic<ApplicationInfoList> homeRepository;
    private MockedStatic<AuthenticationToolAPI> authToolStatic;
    private MockedStatic<RepoFactory> repoFactory;

    @BeforeEach
    void setUp() throws Exception {
        tokenService = mock(OAuth2TokenService.class);
        when(tokenService.getAccessToken(any(HttpServletRequest.class))).thenCallRealMethod();
        authTool = mock(AuthenticationToolAPI.class);
        repoAuthTool = mock(AuthenticationTool.class);
        guestService = mock(GuestService.class);
        delegated = new DelegatedAccessAuthenticator(tokenService, mock(DPoPProofValidator.class), () -> null, () -> authTool);

        homeRepository = RestBearerTestSupport.homeRepository();
        authToolStatic = Mockito.mockStatic(AuthenticationToolAPI.class);
        authToolStatic.when(AuthenticationToolAPI::getInstance).thenReturn(authTool);
        repoFactory = Mockito.mockStatic(RepoFactory.class);
        repoFactory.when(() -> RepoFactory.getAuthenticationToolInstance(any())).thenReturn(repoAuthTool);
        init(delegated);
    }

    @AfterEach
    void tearDown() {
        homeRepository.close();
        authToolStatic.close();
        repoFactory.close();
    }

    private void init(DelegatedAccessAuthenticator authenticator) throws Exception {
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(OAuth2TokenService.class)).thenReturn(tokenService);
        when(context.getBean(DelegatedAccessAuthenticator.class)).thenReturn(authenticator);
        ApplicationContext alfresco = mock(ApplicationContext.class);
        when(alfresco.getBean(GuestService.class)).thenReturn(guestService);
        try (MockedStatic<ApplicationContextFactory> factory = Mockito.mockStatic(ApplicationContextFactory.class);
             MockedStatic<AlfAppContextGate> gate = Mockito.mockStatic(AlfAppContextGate.class)) {
            factory.when(ApplicationContextFactory::getApplicationContext).thenReturn(context);
            gate.when(AlfAppContextGate::getApplicationContext).thenReturn(alfresco);
            underTest.init(null);
        }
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
        verify(request, never()).getSession();
        verify(request, never()).getSession(org.mockito.ArgumentMatchers.anyBoolean());
        verify(repoAuthTool, never()).storeAuthInfoInSession(any(), any(), any(), any());
        verify(guestService, never()).isGuestUser(anyString());
    }

    @Test
    @DisplayName("F-008 AC-1 decides from the aud of the token before the webdav redirect, the guest user, the ticket and the session")
    void decidesBeforeTheWebdavRedirectTheGuestUserTheTicketAndTheSession() throws Exception {
        // Arrange
        for (String method : List.of("PROPFIND", "OPTIONS", "GET")) {
            HttpServletRequest request = request(method, "/components/render/1", "user=guest&ticket=TICKET_1", "Bearer " + jwt(REST_AUDIENCE), false);
            when(request.getParameter("user")).thenReturn("guest");
            when(request.getParameter("ticket")).thenReturn("TICKET_1");
            RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
            FilterChain chain = mock(FilterChain.class);

            // Act
            underTest.doFilter(request, response.mock, chain);

            // Assert
            assertRefused(response);
            assertNoLogin(request, chain);
            verify(request, never()).getParameter("user");
            verify(request, never()).getParameter("ticket");
            verify(repoAuthTool, never()).validateTicket(anyString());
        }
    }

    @Test
    @DisplayName("F-008 AC-1 a token for the rest audience in the accessToken parameter counts as well")
    void aTokenForTheRestAudienceInTheParameterCountsAsWell() throws Exception {
        // Arrange
        HttpServletRequest request = request("PROPFIND", "/search", "accessToken=" + jwt(REST_AUDIENCE), null, false);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        assertRefused(response);
        assertNoLogin(request, chain);
    }

    @Test
    @DisplayName("F-008 AC-1 a request with the DPoP scheme ignores the accessToken parameter")
    void aRequestWithTheDPoPSchemeIgnoresTheAccessTokenParameter() throws Exception {
        // Arrange
        DelegatedAccessAuthenticator dpop = mock(DelegatedAccessAuthenticator.class);
        init(dpop);
        HttpServletRequest request = request("GET", "/eduservlet/download", "accessToken=" + jwt(REST_AUDIENCE), "DPoP " + jwt(REST_AUDIENCE), false);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);
        when(dpop.handleDPoPRequest(request, response.mock)).thenReturn(true);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        verify(chain).doFilter(request, response.mock);
        assertEquals(200, response.status.get());
        verify(tokenService, never()).extractUsername(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eduservlet/render", "/eduservlet/connector", "/components/render/1", "/node/1", "/search", "/index.jsp", "/schoolcontext.jsp",
            "/screenreader/1", "/classic.html"})
    @DisplayName("F-008 AC-4 a token for the rest audience on any other path is answered with 401 and never logged in")
    void aTokenForTheRestAudienceOnAnyOtherPathIsAnsweredWith401(String path) throws Exception {
        // Arrange
        HttpServletRequest request = request("GET", path, null, "Bearer " + jwt(REST_AUDIENCE), false);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        assertRefused(response);
        assertNoLogin(request, chain);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/components/render/1", "/search"})
    @DisplayName("F-008 AC-46 a token for the rest audience is accepted in a request-local request only, otherwise answered as on any other path")
    void aTokenForTheRestAudienceIsAcceptedInARequestLocalRequestOnly(String path) throws Exception {
        // Arrange: the session filter did not mark this request
        HttpServletRequest unmarked = request("GET", path, null, "Bearer " + jwt(REST_AUDIENCE), false);
        RestBearerTestSupport.Response refused = new RestBearerTestSupport.Response();
        FilterChain refusedChain = mock(FilterChain.class);
        // and marked, as the session filter does it for the download
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "alice", true));
        HttpServletRequest marked = request("GET", path, null, "Bearer " + jwt(REST_AUDIENCE), true);
        RestBearerTestSupport.Response accepted = new RestBearerTestSupport.Response();
        FilterChain acceptedChain = mock(FilterChain.class);

        // Act
        underTest.doFilter(unmarked, refused.mock, refusedChain);
        underTest.doFilter(marked, accepted.mock, acceptedChain);

        // Assert
        assertRefused(refused);
        verify(refusedChain, never()).doFilter(any(ServletRequest.class), any());
        verify(acceptedChain).doFilter(marked, accepted.mock);
        assertEquals(200, accepted.status.get());
    }

    @Test
    @DisplayName("F-008 AC-2 logs the user of the token into the request local session and nothing else of the request counts")
    void logsTheUserOfTheTokenIntoTheRequestLocalSession() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "alice", true));
        HttpServletRequest request = request("GET", "/eduservlet/download", null, "Bearer " + jwt(REST_AUDIENCE), true);
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(request.getParameter("user")).thenReturn("guest");
        when(request.getParameter("ticket")).thenReturn("TICKET_1");
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        verify(authTool).authenticateUser("alice", session, CCConstants.AUTH_TYPE_OAUTH);
        verify(chain).doFilter(request, response.mock);
        verify(request, never()).getParameter("user");
        verify(request, never()).getParameter("ticket");
        verify(repoAuthTool, never()).validateTicket(anyString());
        verify(guestService, never()).isGuestUser(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eduservlet/download", "/search"})
    @DisplayName("F-008 AC-42 a token that cannot be verified or whose user cannot be logged in is answered with 401 without a text and without redirect")
    void aTokenThatCannotBeVerifiedIsAnsweredWith401WithoutAText(String path) throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString()))
                .thenReturn(null)
                .thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "unknown", true))
                .thenThrow(new IllegalStateException("secret detail of the failure"));
        doThrow(new IllegalStateException("secret detail of the failure")).when(authTool).authenticateUser(eq("unknown"), any(), anyString());

        for (int attempt = 0; attempt < 3; attempt++) {
            HttpServletRequest request = request("GET", path, null, "Bearer " + jwt(REST_AUDIENCE), true);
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

    @ParameterizedTest
    @ValueSource(strings = {"/eduservlet/download", "/components/render/1", "/search"})
    @DisplayName("F-008 AC-43 a token for the rest audience in the accessToken parameter is answered with 401 on every path")
    void aTokenForTheRestAudienceInTheParameterIsAnsweredWith401(String path) throws Exception {
        // Arrange
        String restToken = jwt(REST_AUDIENCE);
        List<HttpServletRequest> requests = List.of(
                request("GET", path, "accessToken=" + restToken, null, false),
                request("GET", path, "accessToken=" + restToken, "Bearer " + jwt("legacy-client-id"), false),
                // a request with a bearer header and a parameter of which at least one carries the REST audience
                request("GET", path, "accessToken=" + jwt("legacy-client-id"), "Bearer " + restToken, true),
                request("GET", path, "x=1&accessToken=" + restToken, null, true));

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
    @DisplayName("F-008 AC-8 a malformed bearer header is answered with 401 on the paths of the filter and never logs in")
    void aMalformedBearerHeaderIsAnsweredWith401() throws Exception {
        // Arrange
        String jwt = jwt("legacy-client-id");
        for (String header : List.of("Bearer" + jwt, "Bearer\t" + jwt, "Bearer ", "Bearer")) {
            HttpServletRequest request = request("GET", "/search", null, header, false);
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
    @DisplayName("F-008 AC-53 a key bound or restricted token for the rest audience on the download is answered with 401 and the DPoP challenge")
    void aKeyBoundTokenForTheRestAudienceOnTheDownloadIsAnsweredWith401() throws Exception {
        // Arrange
        List<Map<String, Object>> delegated = List.of(Map.of("cnf", Map.of("jkt", "thumbprint")), Map.of("node", "node-1"), Map.of("actions", List.of("read")));
        for (Map<String, Object> claims : delegated) {
            when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(claims), "alice", true));
            HttpServletRequest request = request("GET", "/eduservlet/download", null, "Bearer " + jwt(REST_AUDIENCE), true);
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
    @DisplayName("F-008 AC-6 a token without the rest audience is handled as before, only the accessToken parameter is read from the query string")
    void aTokenWithoutTheRestAudienceIsHandledAsBefore() throws Exception {
        // Arrange
        String legacy = jwt("legacy-client-id");
        when(tokenService.extractUsername(legacy)).thenReturn(new OAuth2TokenService.AuthenticatedToken(verified(Map.of()), "alice", false));
        HttpSession session = mock(HttpSession.class);
        HttpServletRequest request = request("GET", "/components/render/1", "accessToken=" + legacy, null, false);
        when(request.getSession()).thenReturn(session);
        when(repoAuthTool.getTicketFromSession(session)).thenReturn("ticket-1");
        when(repoAuthTool.validateTicket("ticket-1")).thenReturn(true);
        HttpServletRequest formBody = request("GET", "/components/render/1", null, null, false);
        when(formBody.getParameter("accessToken")).thenReturn(legacy);
        when(formBody.getSession()).thenReturn(session);
        RestBearerTestSupport.Response response = new RestBearerTestSupport.Response();
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(request, response.mock, chain);

        // Assert
        verify(authTool).authenticateUser("alice", session, CCConstants.AUTH_TYPE_OAUTH);
        verify(chain).doFilter(request, response.mock);
        assertEquals(200, response.status.get());

        // Assert: a token of that name in a form body is not read (F-008 AC-5)
        assertNull(tokenService.getAccessToken(formBody));
    }
}
