package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.jwk.ECKey;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.repository.TrackingApplicationInfo;
import org.edu_sharing.repository.server.authentication.ContextManagementFilter;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the filters of the resource side do with a call that carries a delegated access token: the order of the checks, the answers, and that
 * the user is authenticated into the session of the request only.
 */
class DelegatedAccessAuthenticatorTest {

    private static final String TOKEN = "the-access-token";
    private static final String CONTEXT = "/edu-sharing";
    private static final String NODE = "node-1";

    private final ECKey key = newKey();
    private final DPoPNonceService nonceService = new DPoPNonceService(new byte[]{7}, () -> NOW);
    private OAuth2TokenService tokenService;
    private AuthenticationToolAPI authTool;
    private DelegatedAccessAuthenticator underTest;
    private HttpServletResponse response;
    private int status;
    private final java.util.Map<String, String> headers = new java.util.HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        tokenService = mock(OAuth2TokenService.class);
        authTool = mock(AuthenticationToolAPI.class);
        when(authTool.validateAuthentication(any(HttpSession.class))).thenReturn(Map.of(CCConstants.AUTH_USERNAME, "alice"));
        DPoPProofValidator validator = new DPoPProofValidator(new InMemoryReplayStore(() -> NOW * 1000), DPoPTestSupport::home, nonceService, () -> NOW);
        underTest = new DelegatedAccessAuthenticator(tokenService, validator, DPoPTestSupport::home, () -> authTool);
        when(tokenService.extractUsername(TOKEN)).thenReturn(token(List.of("read", "write"), NODE));
        response = mock(HttpServletResponse.class);
        org.mockito.Mockito.doAnswer(i -> {
            status = i.getArgument(0);
            return null;
        }).when(response).setStatus(org.mockito.ArgumentMatchers.anyInt());
        org.mockito.Mockito.doAnswer(i -> {
            headers.put(i.getArgument(0), i.getArgument(1));
            return null;
        }).when(response).setHeader(any(), any());
    }

    private OAuth2TokenService.AuthenticatedToken token(List<String> actions, String node) throws Exception {
        Jwt.Builder jwt = Jwt.withTokenValue(TOKEN).header("alg", "RS256").subject("alice").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("cnf", Map.of("jkt", key.computeThumbprint().toString()));
        if (node != null) {
            jwt.claim("node", node);
        }
        if (actions != null) {
            jwt.claim("actions", actions);
        }
        return new OAuth2TokenService.AuthenticatedToken(jwt.build(), "alice", true);
    }

    /** A request as the chain presents it to the filter: wrapped by the request local session. */
    private RequestLocalSessionRequest request(String method, String path, String query, String authorization, String... proofs) {
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getMethod()).thenReturn(method);
        when(real.getRequestURI()).thenReturn(CONTEXT + path);
        when(real.getContextPath()).thenReturn(CONTEXT);
        when(real.getQueryString()).thenReturn(query);
        when(real.getHeader("Authorization")).thenReturn(authorization);
        when(real.getHeaders("DPoP")).thenReturn(Collections.enumeration(List.of(proofs)));
        return new RequestLocalSessionRequest(real);
    }

    private String proof(String method, String path, String nonce) {
        return valid(key).withHtm(method).withHtu("https://" + HOST + CONTEXT + path).withAth(DPoPProofValidator.sha256(TOKEN)).withNonce(nonce).jws();
    }

    private RequestLocalSessionRequest dpop(String method, String path, String query) {
        return request(method, path, query, "DPoP " + TOKEN, proof(method, path, nonceService.currentNonce()));
    }

    // ----- the accessing tool (EDUC-23) -----

    private DelegatedAccessAuthenticator authenticatorKnowing(String appId, String type) {
        ApplicationInfo app = mock(ApplicationInfo.class);
        when(app.getAppId()).thenReturn(appId);
        when(app.getType()).thenReturn(type);
        DPoPProofValidator validator = new DPoPProofValidator(new InMemoryReplayStore(() -> NOW * 1000), DPoPTestSupport::home, nonceService, () -> NOW);
        return new DelegatedAccessAuthenticator(tokenService, validator, DPoPTestSupport::home, () -> authTool, id -> appId.equals(id) ? app : null);
    }

    private void tokenOfClient(String clientId) throws Exception {
        Jwt jwt = Jwt.withTokenValue(TOKEN).header("alg", "RS256").subject("alice").audience(List.of(clientId)).claim("node", NODE)
                .claim("actions", List.of("read")).claim("cnf", Map.of("jkt", key.computeThumbprint().toString())).build();
        when(tokenService.extractUsername(TOKEN)).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt, "alice", true));
    }

    @AfterEach
    void clearAccessTool() {
        ContextManagementFilter.accessTool.remove();
    }

    @Test
    void marksTheConnectorOfTheTokenAsAccessingTool() throws Exception {
        // Arrange
        ContextManagementFilter.accessTool.remove();
        tokenOfClient("connector-1");
        DelegatedAccessAuthenticator connectors = authenticatorKnowing("connector-1", ApplicationInfo.TYPE_CONNECTOR);

        // Act
        boolean passed = connectors.handleDPoPRequest(dpop("GET", "/eduservlet/download", "nodeId=" + NODE), response);

        // Assert
        assertTrue(passed);
        TrackingApplicationInfo tool = ContextManagementFilter.accessTool.get();
        assertNotNull(tool);
        assertEquals("connector-1", tool.getApplicationInfo().getAppId());
        assertEquals(ApplicationInfo.TYPE_CONNECTOR, tool.getApplicationInfo().getType());
        assertEquals("alice", tool.getUserId());
    }

    @Test
    void doesNotMarkAClientThatIsNotAConnector() throws Exception {
        // Arrange
        ContextManagementFilter.accessTool.remove();
        tokenOfClient("lms-1");
        DelegatedAccessAuthenticator lms = authenticatorKnowing("lms-1", ApplicationInfo.TYPE_LMS);

        // Act
        boolean passed = lms.handleDPoPRequest(dpop("GET", "/eduservlet/download", "nodeId=" + NODE), response);

        // Assert
        assertTrue(passed);
        assertNull(ContextManagementFilter.accessTool.get());
    }

    @Test
    void doesNotMarkAnUnknownClient() throws Exception {
        // Arrange
        ContextManagementFilter.accessTool.remove();
        tokenOfClient("unknown");
        DelegatedAccessAuthenticator connectors = authenticatorKnowing("connector-1", ApplicationInfo.TYPE_CONNECTOR);

        // Act
        boolean passed = connectors.handleDPoPRequest(dpop("GET", "/eduservlet/download", "nodeId=" + NODE), response);

        // Assert
        assertTrue(passed);
        assertNull(ContextManagementFilter.accessTool.get());
    }

    @Test
    void doesNotMarkARefusedRequest() throws Exception {
        // Arrange
        ContextManagementFilter.accessTool.remove();
        tokenOfClient("connector-1");
        DelegatedAccessAuthenticator connectors = authenticatorKnowing("connector-1", ApplicationInfo.TYPE_CONNECTOR);

        // Act
        boolean passed = connectors.handleDPoPRequest(dpop("DELETE", "/rest/node/v1/nodes/-home-/" + NODE, null), response);

        // Assert
        assertFalse(passed);
        assertNull(ContextManagementFilter.accessTool.get());
    }

    // ----- the DPoP scheme -----

    @Test
    void recognizesTheDPoPSchemeOnly() {
        // Arrange
        RequestLocalSessionRequest dpop = request("GET", "/rest/x", null, "DPoP abc");
        RequestLocalSessionRequest lowerCase = request("GET", "/rest/x", null, "dpop abc");
        RequestLocalSessionRequest bearer = request("GET", "/rest/x", null, "Bearer abc");
        RequestLocalSessionRequest none = request("GET", "/rest/x", null, null);
        RequestLocalSessionRequest empty = request("GET", "/rest/x", null, "DPoP ");

        // Act
        boolean isDpop = DelegatedAccessAuthenticator.isDPoPRequest(dpop);
        boolean isLowerCase = DelegatedAccessAuthenticator.isDPoPRequest(lowerCase);

        // Assert
        assertTrue(isDpop);
        assertTrue(isLowerCase);
        assertFalse(DelegatedAccessAuthenticator.isDPoPRequest(bearer));
        assertFalse(DelegatedAccessAuthenticator.isDPoPRequest(none));
        assertFalse(DelegatedAccessAuthenticator.isDPoPRequest(empty));
    }

    // ----- Bearer / accesstoken -----

    @Test
    void refusesAKeyBoundTokenPresentedAsBearerOrParameter() throws Exception {
        // Arrange
        OAuth2TokenService.AuthenticatedToken bound = token(null, null);

        // Act
        boolean rejected = underTest.rejectIfDelegated(bound, response, HttpServletResponse.SC_UNAUTHORIZED);

        // Assert
        assertTrue(rejected);
        assertEquals(401, status);
        assertTrue(headers.get("WWW-Authenticate").startsWith("DPoP error=\"invalid_token\""));
    }

    @Test
    void refusesARestrictedTokenWithoutAKeyBindingToo() throws Exception {
        // Arrange
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("alice").claim("node", NODE).claim("actions", List.of("read")).build();

        // Act
        boolean rejected = underTest.rejectIfDelegated(new OAuth2TokenService.AuthenticatedToken(jwt, "alice", true), response, 403);

        // Assert
        assertTrue(rejected);
        assertEquals(403, status);
    }

    @Test
    void doesNotTouchAnOrdinaryTokenOrOneOfAForeignIssuer() throws Exception {
        // Arrange
        Jwt ordinary = Jwt.withTokenValue("t").header("alg", "RS256").subject("alice").build();
        Jwt foreign = Jwt.withTokenValue("t").header("alg", "RS256").subject("alice").claim("node", "x").claim("cnf", Map.of("jkt", "k")).build();

        // Act
        boolean ordinaryRejected = underTest.rejectIfDelegated(new OAuth2TokenService.AuthenticatedToken(ordinary, "alice", true), response, 401);
        boolean foreignRejected = underTest.rejectIfDelegated(new OAuth2TokenService.AuthenticatedToken(foreign, "alice", false), response, 401);
        boolean noToken = underTest.rejectIfDelegated(null, response, 401);

        // Assert
        assertFalse(ordinaryRejected);
        assertFalse(foreignRejected);
        assertFalse(noToken);
        assertEquals(0, status);
    }

    // ----- allowed calls -----

    @Test
    void letsAnAllowedCallPassAndAuthenticatesIntoTheSessionOfTheRequest() throws Exception {
        // Arrange
        RequestLocalSessionRequest request = dpop("GET", "/rest/node/v1/nodes/-home-/" + NODE + "/metadata", "propertyFilter=-all-");

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertTrue(passed);
        HttpSession session = request.getSession(false);
        verify(authTool).authenticateUser("alice", session, CCConstants.AUTH_TYPE_OAUTH);
        assertEquals(NODE, session.getAttribute(DelegatedAccessAuthenticator.SESSION_ATTRIBUTE_NODE));
        assertEquals(List.of("read", "write"), session.getAttribute(DelegatedAccessAuthenticator.SESSION_ATTRIBUTE_ACTIONS));
        assertEquals(nonceService.currentNonce(), headers.get("DPoP-Nonce"));
        assertEquals(0, status);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET|/eduservlet/download|nodeId=node-1",
            "POST|/rest/node/v1/nodes/-home-/node-1/textContent|mimetype=text/plain&versionComment=x",
            "POST|/rest/node/v1/nodes/-home-/node-1/content|mimetype=text/plain"})
    void letsTheOtherAllowedCallsPass(String method, String path, String query) throws Exception {
        // Arrange
        RequestLocalSessionRequest request = dpop(method, path, query);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertTrue(passed);
        assertEquals(0, status);
    }

    // ----- refused calls -----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET|/rest/node/v1/nodes/-home-/other-node/metadata|",
            "GET|/eduservlet/download|nodeId=other-node",
            "GET|/rest/node/v1/nodes/remote/node-1/metadata|",
            "POST|/rest/node/v1/nodes/-home-/node-1/lock|",
            "POST|/rest/node/v1/nodes/-home-/node-1/unlock|",
            "GET|/rest/node/v1/nodes/-home-/node-1/textContent|",
            "GET|/rest/iam/v1/people/-home-/-me-|",
            "POST|/graphql|",
            "GET|/preview|nodeId=node-1"})
    void refusesWhatTheTokenDoesNotCoverWithoutAuthenticating(String method, String path, String query) throws Exception {
        // Arrange
        RequestLocalSessionRequest request = dpop(method, path, query);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(403, status);
        verify(authTool, never()).authenticateUser(any(), any(), any());
        assertNull(request.getSession(false));
    }

    @Test
    void refusesAWriteWithAReadOnlyToken() throws Exception {
        // Arrange
        when(tokenService.extractUsername(TOKEN)).thenReturn(token(List.of("read"), NODE));
        RequestLocalSessionRequest request = dpop("POST", "/rest/node/v1/nodes/-home-/" + NODE + "/textContent", "mimetype=text/plain");

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(403, status);
        verify(authTool, never()).authenticateUser(any(), any(), any());
    }

    // ----- the token and the proof -----

    @Test
    void asksForTheNonceWhenTheProofHasNone() throws Exception {
        // Arrange
        String path = "/rest/node/v1/nodes/-home-/" + NODE + "/metadata";
        RequestLocalSessionRequest request = request("GET", path, null, "DPoP " + TOKEN, proof("GET", path, null));

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(401, status);
        assertTrue(headers.get("WWW-Authenticate").startsWith("DPoP error=\"use_dpop_nonce\""));
        assertEquals(nonceService.currentNonce(), headers.get("DPoP-Nonce"));
    }

    @Test
    void refusesAnOldNonce() throws Exception {
        // Arrange
        String path = "/rest/node/v1/nodes/-home-/" + NODE + "/metadata";
        String old = new DPoPNonceService(new byte[]{7}, () -> NOW - 2 * DPoPNonceService.WINDOW_SECONDS).currentNonce();
        RequestLocalSessionRequest request = request("GET", path, null, "DPoP " + TOKEN, proof("GET", path, old));

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertTrue(headers.get("WWW-Authenticate").contains("use_dpop_nonce"));
    }

    @Test
    void refusesATokenThatCouldNotBeVerified() throws Exception {
        // Arrange
        when(tokenService.extractUsername(TOKEN)).thenReturn(null);
        RequestLocalSessionRequest request = dpop("GET", "/rest/node/v1/nodes/-home-/" + NODE + "/metadata", null);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(401, status);
        assertTrue(headers.get("WWW-Authenticate").contains("invalid_token"));
        assertNotNull(headers.get("DPoP-Nonce"));
    }

    @Test
    void refusesATokenThatIsNotBoundToAKey() throws Exception {
        // Arrange
        Jwt jwt = Jwt.withTokenValue(TOKEN).header("alg", "RS256").subject("alice").claim("node", NODE).build();
        when(tokenService.extractUsername(TOKEN)).thenReturn(new OAuth2TokenService.AuthenticatedToken(jwt, "alice", true));
        RequestLocalSessionRequest request = dpop("GET", "/rest/node/v1/nodes/-home-/" + NODE + "/metadata", null);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(401, status);
    }

    @Test
    void refusesAProofOfAnotherKeyAndMoreThanOneProof() throws Exception {
        // Arrange
        String path = "/rest/node/v1/nodes/-home-/" + NODE + "/metadata";
        String foreign = valid(newKey()).withHtm("GET").withHtu("https://" + HOST + CONTEXT + path).withAth(DPoPProofValidator.sha256(TOKEN))
                .withNonce(nonceService.currentNonce()).jws();
        RequestLocalSessionRequest otherKey = request("GET", path, null, "DPoP " + TOKEN, foreign);
        String proof = proof("GET", path, nonceService.currentNonce());
        RequestLocalSessionRequest two = request("GET", path, null, "DPoP " + TOKEN, proof, proof);

        // Act
        boolean otherKeyPassed = underTest.handleDPoPRequest(otherKey, response);
        boolean twoPassed = underTest.handleDPoPRequest(two, response);

        // Assert
        assertFalse(otherKeyPassed);
        assertFalse(twoPassed);
        verify(authTool, never()).authenticateUser(any(), any(), any());
    }

    @Test
    void refusesAReplayedProof() throws Exception {
        // Arrange
        String path = "/rest/node/v1/nodes/-home-/" + NODE + "/metadata";
        String proof = proof("GET", path, nonceService.currentNonce());
        underTest.handleDPoPRequest(request("GET", path, null, "DPoP " + TOKEN, proof), response);

        // Act
        boolean passed = underTest.handleDPoPRequest(request("GET", path, null, "DPoP " + TOKEN, proof), response);

        // Assert
        assertFalse(passed);
        assertEquals(401, status);
    }

    @Test
    void refusesARequestThatHasNoSessionOfItsOwn() throws Exception {
        // Arrange
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getHeader("Authorization")).thenReturn("DPoP " + TOKEN);

        // Act
        boolean passed = underTest.handleDPoPRequest(real, response);

        // Assert
        assertFalse(passed);
        assertNotEquals(200, status);
        verify(real, never()).getSession(true);
        verify(authTool, never()).authenticateUser(any(), any(), any());
        ArgumentCaptor<String> name = ArgumentCaptor.forClass(String.class);
        verify(response).setHeader(name.capture(), eq(nonceService.currentNonce()));
        assertEquals("DPoP-Nonce", name.getValue());
    }

    @Test
    void doesNotLetAFailedAuthenticationPass() throws Exception {
        // Arrange
        when(authTool.validateAuthentication(any(HttpSession.class))).thenReturn(null);
        RequestLocalSessionRequest request = dpop("GET", "/rest/node/v1/nodes/-home-/" + NODE + "/metadata", null);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertFalse(passed);
        assertEquals(401, status);
    }

    @Test
    void passesATokenBoundToAKeyWithoutARestrictionUnrestricted() throws Exception {
        // Arrange
        when(tokenService.extractUsername(TOKEN)).thenReturn(token(null, null));
        RequestLocalSessionRequest request = dpop("GET", "/rest/iam/v1/people/-home-/-me-", null);

        // Act
        boolean passed = underTest.handleDPoPRequest(request, response);

        // Assert
        assertTrue(passed);
    }
}
