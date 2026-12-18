package org.edu_sharing.restservices;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.security.AccessStatus;
import org.alfresco.service.cmr.security.PermissionService;
import org.alfresco.repo.model.Repository;
import org.alfresco.repo.policy.BehaviourFilter;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.alfresco.service.guest.GuestService;
import org.edu_sharing.alfresco.service.toolpermission.ToolPermissionBaseService;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.service.authentication.oauth2.TokenService;
import org.edu_sharing.service.authority.AuthorityServiceFactory;
import org.edu_sharing.service.config.ConfigServiceFactory;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessAuthenticator;
import org.edu_sharing.spring.security.server.oauth2.delegated.JwtRequestLocalSessionFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;
import org.springframework.security.oauth2.jwt.Jwt;

import jakarta.servlet.ServletContext;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The bearer branch of the {@link ApiAuthenticationFilter} for a call with a bearer token for the REST audience (F-004): the filter runs behind
 * the {@link JwtRequestLocalSessionFilter}, exactly as mapped in web.xml.
 */
class ApiAuthenticationFilterTest {

    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";
    private static final String TOOL_PERMISSION = "TOOLPERMISSION_MCP";

    private final List<String> endedTickets = new ArrayList<>();
    private final JwtRequestLocalSessionFilter sessionFilter = new JwtRequestLocalSessionFilter(endedTickets::add, () -> REST_AUDIENCE);
    private final ApiAuthenticationFilter underTest = new ApiAuthenticationFilter();

    private OAuth2TokenService tokenService;
    private AuthenticationToolAPI authTool;
    private HttpSession containerSession;
    private HttpServletResponse response;
    private final Map<String, String> headers = new java.util.HashMap<>();
    private final AtomicInteger status = new AtomicInteger(200);

    private MockedStatic<AuthenticationToolAPI> authToolStatic;
    private MockedStatic<AuthorityServiceFactory> authorityFactory;
    private MockedStatic<LightbendConfigLoader> configLoader;
    private MockedStatic<ConfigServiceFactory> configService;
    private MockedStatic<ApplicationInfoList> homeRepository;

    @BeforeEach
    void setUp() throws Exception {
        tokenService = mock(OAuth2TokenService.class);
        authTool = mock(AuthenticationToolAPI.class);
        containerSession = mock(HttpSession.class);
        response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        doAnswer(invocation -> {
            headers.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(response).setHeader(anyString(), anyString());
        doAnswer(invocation -> {
            status.set(invocation.getArgument(0));
            return null;
        }).when(response).setStatus(anyInt());

        // what the authentication does: store the user and a ticket in the session it gets
        doAnswer(invocation -> {
            HttpSession session = invocation.getArgument(1);
            session.setAttribute(CCConstants.AUTH_USERNAME, invocation.getArgument(0));
            session.setAttribute(CCConstants.AUTH_TICKET, "ticket-of-" + invocation.getArgument(0));
            session.setAttribute(CCConstants.AUTH_TYPE, invocation.getArgument(2));
            return null;
        }).when(authTool).authenticateUser(anyString(), any(HttpSession.class), anyString());
        when(authTool.validateAuthentication(any(HttpSession.class))).thenReturn(Map.of(CCConstants.AUTH_USERNAME, "alice"));

        // the filters decide from the REST audience of the home repository
        ApplicationInfo home = mock(ApplicationInfo.class);
        when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");
        homeRepository = Mockito.mockStatic(ApplicationInfoList.class);
        homeRepository.when(ApplicationInfoList::getHomeRepository).thenReturn(home);

        authToolStatic = Mockito.mockStatic(AuthenticationToolAPI.class);
        authToolStatic.when(AuthenticationToolAPI::getInstance).thenReturn(authTool);

        org.edu_sharing.service.authority.AuthorityService authorityService = mock(org.edu_sharing.service.authority.AuthorityService.class);
        when(authorityService.isGuest()).thenReturn(false);
        AuthorityServiceFactory factory = mock(AuthorityServiceFactory.class);
        when(factory.getLocalService()).thenReturn(authorityService);
        authorityFactory = Mockito.mockStatic(AuthorityServiceFactory.class);
        authorityFactory.when(AuthorityServiceFactory::getInstance).thenReturn(factory);

        configLoader = Mockito.mockStatic(LightbendConfigLoader.class);
        Config security = ConfigFactory.parseString("security.access { endpoints {}, openapi = \"admin\" }");
        Config config = mock(Config.class);
        when(config.getConfig("security.access")).thenReturn(security.getConfig("security.access"));
        configLoader.when(LightbendConfigLoader::get).thenReturn(config);

        configService = Mockito.mockStatic(ConfigServiceFactory.class);
        configService.when(() -> ConfigServiceFactory.getCurrentConfig(any(HttpServletRequest.class))).thenThrow(new IllegalStateException("no config"));

        initFilter(new DelegatedAccessAuthenticator(tokenService, mock(DPoPProofValidator.class), () -> null, () -> authTool));
    }

    @AfterEach
    void tearDown() {
        Context.setInstance(null);
        authToolStatic.close();
        authorityFactory.close();
        configLoader.close();
        configService.close();
        homeRepository.close();
    }

    private void initFilter(DelegatedAccessAuthenticator authenticator) throws Exception {
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("oauthTokenService")).thenReturn(mock(TokenService.class));
        when(context.getBean(OAuth2TokenService.class)).thenReturn(tokenService);
        when(context.getBean(DelegatedAccessAuthenticator.class)).thenReturn(authenticator);
        try (MockedStatic<ApplicationContextFactory> factory = Mockito.mockStatic(ApplicationContextFactory.class)) {
            factory.when(ApplicationContextFactory::getApplicationContext).thenReturn(context);
            underTest.init(null);
        }
    }

    private static String token() {
        return "Bearer " + new PlainJWT(new JWTClaimsSet.Builder().subject("alice").audience(REST_AUDIENCE).build()).serialize();
    }

    private HttpServletRequest request() {
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getHeader("Authorization")).thenReturn(token());
        when(real.getMethod()).thenReturn("GET");
        when(real.getContextPath()).thenReturn("/edu-sharing");
        when(real.getRequestURI()).thenReturn("/edu-sharing/rest/node/v1/nodes");
        when(real.getServletPath()).thenReturn("/rest");
        when(real.getPathInfo()).thenReturn("/node/v1/nodes");
        when(real.getSession()).thenReturn(containerSession);
        when(real.getSession(anyBoolean())).thenReturn(containerSession);
        // attributes of the request, so that the marker of the request local session filter is kept
        Map<String, Object> attributes = new java.util.HashMap<>();
        doAnswer(invocation -> {
            attributes.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(real).setAttribute(anyString(), any());
        when(real.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.getArgument(0)));
        return real;
    }

    private HttpServletRequest requestWith(String authorization, String path) {
        HttpServletRequest real = request();
        when(real.getHeader("Authorization")).thenReturn(authorization);
        when(real.getPathInfo()).thenReturn(path);
        when(real.getRequestURI()).thenReturn("/edu-sharing/rest" + path);
        return real;
    }

    private static String jwtToken(String... audience) {
        return new PlainJWT(new JWTClaimsSet.Builder().subject("alice").audience(java.util.List.of(audience)).build()).serialize();
    }

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("synthetic").header("alg", "none").subject("alice")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        claims.forEach(builder::claim);
        return builder.build();
    }

    /** the chain of web.xml for the cases of this test: the request local session filter, then the api authentication filter, then the endpoint */
    private void call(HttpServletRequest real, FilterChain endpoint) throws Exception {
        sessionFilter.doFilter(real, response, (rq, rs) -> underTest.doFilter(rq, rs, endpoint));
    }

    @Test
    @DisplayName("the user of the token is answered, the cookie session stays as it is")
    void theUserOfTheTokenIsAnsweredAndTheCookieSessionStaysAsItIs() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));
        HttpServletRequest real = request();
        List<String> seenUsers = new ArrayList<>();
        FilterChain endpoint = (rq, rs) -> seenUsers.add((String) ((HttpServletRequest) rq).getSession().getAttribute(CCConstants.AUTH_USERNAME));

        // Act
        call(real, endpoint);

        // Assert
        assertEquals(List.of("alice"), seenUsers);
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verifyNoMoreInteractions(containerSession);
        assertEquals(List.of("ticket-of-alice"), endedTickets);
    }

    @Test
    @DisplayName("F-004 AC-18 tool permissions are cached in the request local session only")
    void toolPermissionsAreCachedInTheRequestLocalSessionOnly() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));
        AtomicInteger evaluations = new AtomicInteger();
        boolean[] allowed = {true};
        ServiceRegistry serviceRegistry = mock(ServiceRegistry.class);
        PermissionService permissionService = mock(PermissionService.class);
        org.alfresco.service.cmr.security.AuthorityService alfrescoAuthorities = mock(org.alfresco.service.cmr.security.AuthorityService.class);
        when(serviceRegistry.getPermissionService()).thenReturn(permissionService);
        when(serviceRegistry.getNodeService()).thenReturn(mock(NodeService.class));
        when(serviceRegistry.getAuthorityService()).thenReturn(alfrescoAuthorities);
        when(alfrescoAuthorities.getAuthorities()).thenReturn(Set.of());
        when(permissionService.hasPermission(any(NodeRef.class), anyString())).thenAnswer(invocation -> {
            if (PermissionService.READ.equals(invocation.getArgument(1))) {
                evaluations.incrementAndGet();
                return allowed[0] ? AccessStatus.ALLOWED : AccessStatus.DENIED;
            }
            return AccessStatus.UNDETERMINED;
        });
        ApplicationContext alfrescoContext = mock(ApplicationContext.class);
        when(alfrescoContext.getBean("policyBehaviourFilter")).thenReturn(mock(BehaviourFilter.class));
        when(alfrescoContext.getBean(ServiceRegistry.SERVICE_REGISTRY)).thenReturn(serviceRegistry);
        when(alfrescoContext.getBean("repositoryHelper")).thenReturn(mock(Repository.class));
        when(alfrescoContext.getBean(GuestService.class)).thenReturn(mock(GuestService.class));
        List<Boolean> results = new ArrayList<>();

        try (MockedStatic<AlfAppContextGate> gate = Mockito.mockStatic(AlfAppContextGate.class);
             MockedStatic<AuthenticationUtil> auth = Mockito.mockStatic(AuthenticationUtil.class)) {
            gate.when(AlfAppContextGate::getApplicationContext).thenReturn(alfrescoContext);
            auth.when(AuthenticationUtil::isRunAsUserTheSystemUser).thenReturn(false);
            auth.when(AuthenticationUtil::getFullyAuthenticatedUser).thenReturn("alice");
            auth.when(() -> AuthenticationUtil.runAsSystem(any(AuthenticationUtil.RunAsWork.class))).thenReturn("tool-permission-node");
            ToolPermissionBaseService toolPermissions = new ToolPermissionBaseService();
            FilterChain endpoint = (rq, rs) -> {
                // what the context management filter does with the request it gets
                Context.newInstance((HttpServletRequest) rq, (HttpServletResponse) rs, mock(ServletContext.class));
                results.add(toolPermissions.hasToolPermission(TOOL_PERMISSION));
                results.add(toolPermissions.hasToolPermission(TOOL_PERMISSION));
            };

            // Act
            call(request(), endpoint);
            int afterFirstCall = evaluations.get();
            allowed[0] = false;
            call(request(), endpoint);

            // Assert
            assertEquals(1, afterFirstCall, "two checks of one call are evaluated once");
            assertEquals(2, evaluations.get(), "the second call evaluates again");
            assertEquals(List.of(true, true, false, false), results);
            verifyNoMoreInteractions(containerSession);
        }
    }

    @Test
    @DisplayName("F-004 AC-19 answers authenticated, or 401 with invalid_token as before")
    void answersAuthenticatedOr401WithInvalidTokenAsBefore() throws Exception {
        // Arrange
        FilterChain endpoint = mock(FilterChain.class);
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));

        // Act
        call(request(), endpoint);

        // Assert: a valid token
        verify(endpoint).doFilter(any(ServletRequest.class), any());
        assertEquals("true", headers.get(ApiAuthenticationFilter.HEADER_AUTHENTICATED));

        // Arrange: a token that is not verified
        headers.clear();
        endedTickets.clear();
        FilterChain notReached = mock(FilterChain.class);
        when(tokenService.extractUsername(anyString())).thenReturn(null);

        // Act
        call(request(), notReached);

        // Assert
        verify(notReached, never()).doFilter(any(ServletRequest.class), any());
        assertEquals(401, status.get());
        assertEquals("Bearer error=\"invalid_token\"", headers.get("WWW-Authenticate"));

        // Arrange: a token whose user cannot be authenticated
        headers.clear();
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "unknown", true));
        doThrow(new IllegalStateException("no such user")).when(authTool).authenticateUser(eq("unknown"), any(HttpSession.class), anyString());
        FilterChain notReachedEither = mock(FilterChain.class);

        // Act
        call(request(), notReachedEither);

        // Assert
        verify(notReachedEither, never()).doFilter(any(ServletRequest.class), any());
        assertEquals(401, status.get());
        assertEquals("Bearer error=\"invalid_token\"", headers.get("WWW-Authenticate"));
        assertFalse(headers.containsKey(ApiAuthenticationFilter.HEADER_AUTHENTICATED) && "true".equals(headers.get(ApiAuthenticationFilter.HEADER_AUTHENTICATED)));
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    @DisplayName("F-004 AC-20 still refuses a key bound or restricted token as bearer")
    void stillRefusesAKeyBoundOrRestrictedTokenAsBearer() throws Exception {
        // Arrange
        List<Map<String, Object>> delegated = List.of(
                Map.of("cnf", Map.of("jkt", "thumbprint")),
                Map.of("node", "node-1"),
                Map.of("actions", List.of("read")));
        for (Map<String, Object> claims : delegated) {
            when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(claims), "alice", true));
            FilterChain endpoint = mock(FilterChain.class);
            status.set(200);

            // Act
            call(request(), endpoint);

            // Assert
            verify(endpoint, never()).doFilter(any(ServletRequest.class), any());
            assertEquals(401, status.get());
        }
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
        assertTrue(endedTickets.isEmpty(), "no ticket was made");
        verifyNoMoreInteractions(containerSession);
    }

    @Test
    @DisplayName("F-008 AC-11 a token for the rest audience in a request that is not request local is answered with 401 and never logged in")
    void aTokenForTheRestAudienceInARequestThatIsNotRequestLocalIsAnsweredWith401() throws Exception {
        // Arrange: the filter runs without the session filter before it, so the request is not marked
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));
        HttpServletRequest real = request();
        FilterChain endpoint = mock(FilterChain.class);

        // Act
        underTest.doFilter(real, response, endpoint);

        // Assert
        verify(endpoint, never()).doFilter(any(ServletRequest.class), any());
        assertEquals(401, status.get());
        assertEquals("Bearer error=\"invalid_token\"", headers.get("WWW-Authenticate"));
        verify(tokenService, never()).extractUsername(anyString());
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verifyNoMoreInteractions(containerSession);
    }

    @Test
    @DisplayName("F-008 AC-11 a token for the rest audience in a request that the session filter marked is logged in into the request local session")
    void aTokenForTheRestAudienceInARequestThatTheSessionFilterMarkedIsLoggedIn() throws Exception {
        // Arrange
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));
        FilterChain endpoint = mock(FilterChain.class);

        // Act
        call(request(), endpoint);

        // Assert
        verify(endpoint).doFilter(any(ServletRequest.class), any());
        verify(authTool).authenticateUser(eq("alice"), any(HttpSession.class), anyString());
    }

    @Test
    @DisplayName("F-008 AC-7 accepts one or more spaces after the scheme and refuses other forms, through the shared parser")
    void acceptsOneOrMoreSpacesAfterTheScheme() throws Exception {
        // Arrange
        String jwt = jwtToken(REST_AUDIENCE);
        when(tokenService.extractUsername(anyString())).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt(Map.of()), "alice", true));
        FilterChain endpoint = mock(FilterChain.class);

        // Act
        call(requestWith("bEaReR    " + jwt, "/node/v1/nodes"), endpoint);

        // Assert
        verify(endpoint).doFilter(any(ServletRequest.class), any());
        verify(tokenService).extractUsername(jwt);
    }

    @Test
    @DisplayName("F-008 AC-8 a malformed bearer header is answered with 401 and never logs in or makes a session")
    void aMalformedBearerHeaderIsAnsweredWith401() throws Exception {
        // Arrange
        String jwt = jwtToken("legacy-client-id");
        for (String header : List.of("Bearer" + jwt, "Bearer\t" + jwt, "Bearer ", "Bearer", "bearer " + jwt + " tail")) {
            headers.clear();
            status.set(200);
            HttpServletRequest real = requestWith(header, "/node/v1/nodes");
            FilterChain endpoint = mock(FilterChain.class);

            // Act
            call(real, endpoint);

            // Assert
            verify(endpoint, never()).doFilter(any(ServletRequest.class), any());
            assertEquals(401, status.get(), header);
            assertEquals("Bearer error=\"invalid_token\"", headers.get("WWW-Authenticate"));
            verify(real, never()).getSession();
            verify(real, never()).getSession(anyBoolean());
        }
        verify(tokenService, never()).extractUsername(anyString());
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
        verifyNoMoreInteractions(containerSession);
    }

    @Test
    @DisplayName("F-008 AC-9 the self validated endpoint gets a malformed bearer header unchanged")
    void theSelfValidatedEndpointGetsAMalformedBearerHeaderUnchanged() throws Exception {
        // Arrange
        String jwt = jwtToken(REST_AUDIENCE);
        for (String header : List.of("Bearer" + jwt, "Bearer " + jwt, "Bearer ")) {
            HttpServletRequest real = requestWith(header, "/ltiplatform/v13/openid-registration");
            FilterChain endpoint = mock(FilterChain.class);
            status.set(200);

            // Act
            call(real, endpoint);

            // Assert
            verify(endpoint).doFilter(any(ServletRequest.class), any());
            assertEquals(200, status.get(), header);
        }
        verify(tokenService, never()).extractUsername(anyString());
        verify(authTool, never()).authenticateUser(anyString(), any(HttpSession.class), anyString());
    }

    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }
}
