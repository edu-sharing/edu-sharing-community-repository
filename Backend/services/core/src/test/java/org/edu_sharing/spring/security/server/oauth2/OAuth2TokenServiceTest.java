package org.edu_sharing.spring.security.server.oauth2;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessAuthenticator;
import org.edu_sharing.spring.security.server.oauth2.delegated.RequestLocalSessionRequest;
import org.junit.jupiter.api.DisplayName;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The own tokens are verified against a key made for the test instead of the jwks of the repository; the issuer and audience checks are the real ones.
 */
class OAuth2TokenServiceTest {

    private static final String TRUSTED_ISSUER = "https://keycloak.example.org/realms/edu";

    private RSAPrivateKey privateKey;
    private RSAPublicKey publicKey;
    private ApplicationInfo home;
    private RegisteredClientRepository clients;
    private TrustedIssuerRegistry registry;
    private OAuth2TokenService underTest;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        privateKey = (RSAPrivateKey) pair.getPrivate();
        publicKey = (RSAPublicKey) pair.getPublic();

        home = mock(ApplicationInfo.class);
        when(home.isTrustedHost("repo.example.org")).thenReturn(true);
        when(home.isTrustedHost("alias.example.org")).thenReturn(true);
        when(home.getBaseUrl()).thenReturn("http://repository-service:8080");
        when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");

        clients = mock(RegisteredClientRepository.class);
        when(clients.findByClientId("known-client")).thenReturn(mock(RegisteredClient.class));
        when(clients.findByClientId("legacy-client")).thenReturn(client("legacy-client", List.of()));
        when(clients.findByClientId("resource-client")).thenReturn(client("resource-client", List.of(RESOURCE)));
        when(clients.findByClientId("connector-1")).thenReturn(client("connector-1", List.of()));
        @SuppressWarnings("unchecked")
        ObjectProvider<RegisteredClientRepository> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(clients);

        OAuth2Config config = new OAuth2Config();
        config.setEnabled(true);
        OAuth2ConfigService configService = mock(OAuth2ConfigService.class);
        when(configService.getDefaultConfig()).thenReturn(config);

        registry = mock(TrustedIssuerRegistry.class);
        underTest = new OAuth2TokenService(configService, registry, provider) {
            @Override
            NimbusJwtDecoder newOwnDecoder() {
                return NimbusJwtDecoder.withPublicKey(publicKey).build();
            }

            @Override
            ApplicationInfo homeRepository() {
                return home;
            }
        };
    }

    private static final String OWN_ISSUER = "https://repo.example.org/edu-sharing";
    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";
    private static final String RESOURCE = "https://mcp.example.org/mcp";

    private static RegisteredClient client(String clientId, List<String> resources) {
        ClientSettings.Builder settings = ClientSettings.builder();
        if (!resources.isEmpty()) {
            settings.setting(ResourceBinding.SETTING_RESOURCES, resources);
        }
        return RegisteredClient.withId(clientId)
                .clientId(clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://client.example.org/callback")
                .clientSettings(settings.build())
                .build();
    }

    private String token(String issuer, String audience) throws Exception {
        return token(issuer, audience == null ? List.of() : List.of(audience), null);
    }

    private String token(String issuer, List<String> audience, Map<String, Object> cnf) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("alice")
                .expirationTime(new Date(System.currentTimeMillis() + 60_000));
        if (!audience.isEmpty()) {
            claims.audience(audience);
        }
        if (cnf != null) {
            claims.claim("cnf", cnf);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        jwt.sign(new RSASSASigner(privateKey));
        return jwt.serialize();
    }

    @Test
    void acceptsAnOwnTokenOfATrustedHostAndAKnownClient() throws Exception {
        // Arrange
        String token = token("https://repo.example.org/edu-sharing", "known-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNotNull(result);
        assertEquals("alice", result.username());
        assertEquals("https://repo.example.org/edu-sharing", result.jwt().getIssuer().toString());
    }

    @Test
    void acceptsTheHostOfAHostAlias() throws Exception {
        // Arrange
        String token = token("http://alias.example.org:8080/edu-sharing", "known-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNotNull(result);
    }

    @Test
    void rejectsAForeignHost() throws Exception {
        // Arrange
        String token = token("https://evil.example.org/edu-sharing", "known-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    void rejectsAWrongIssuerPath() throws Exception {
        // Arrange
        String token = token("https://repo.example.org/other", "known-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    void rejectsAnIssuerThatIsNoUrl() throws Exception {
        // Arrange
        String token = token("not a url", "known-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    void rejectsAnUnknownAudience() throws Exception {
        // Arrange
        String token = token("https://repo.example.org/edu-sharing", "unknown-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    void rejectsATokenWithoutAudience() throws Exception {
        // Arrange
        String token = token("https://repo.example.org/edu-sharing", null);

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    void aTrustedIssuerStillWorksAndReturnsTheRecord() throws Exception {
        // Arrange
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").issuer(TRUSTED_ISSUER).subject("sub-1").build();
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode(Mockito.anyString())).thenReturn(jwt);
        TrustedIssuerRegistry.TrustedIssuerContext context = mock(TrustedIssuerRegistry.TrustedIssuerContext.class);
        when(context.resolveUsername(jwt)).thenReturn("bob");
        TrustedIssuerRegistry.TrustedIssuerGroup group = mock(TrustedIssuerRegistry.TrustedIssuerGroup.class);
        when(group.getDecoder()).thenReturn(decoder);
        when(group.match(jwt)).thenReturn(context);
        when(registry.get(TRUSTED_ISSUER)).thenReturn(group);

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token(TRUSTED_ISSUER, "x"));

        // Assert
        assertNotNull(result);
        assertEquals("bob", result.username());
        assertSame(jwt, result.jwt());
    }

    @Test
    @DisplayName("F-001 AC-18 accepts a token with the rest audience")
    void acceptsATokenWithTheRestAudience() throws Exception {
        // Arrange
        String token = token(OWN_ISSUER, List.of(REST_AUDIENCE), null);

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNotNull(result);
        assertEquals("alice", result.username());
    }

    @Test
    @DisplayName("F-001 AC-19 accepts a token with the client id of a client without resources")
    void acceptsATokenWithTheClientIdOfAClientWithoutResources() throws Exception {
        // Arrange
        String token = token(OWN_ISSUER, "legacy-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNotNull(result);
        assertEquals("alice", result.username());
    }

    @Test
    @DisplayName("F-001 AC-20 rejects a token with the resource of a client with resources")
    void rejectsATokenWithTheResourceOfAClientWithResources() throws Exception {
        // Arrange
        String token = token(OWN_ISSUER, RESOURCE);

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    @DisplayName("F-001 AC-21 rejects a token with the client id of a client with resources")
    void rejectsATokenWithTheClientIdOfAClientWithResources() throws Exception {
        // Arrange
        String token = token(OWN_ISSUER, "resource-client");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNull(result);
    }

    @Test
    @DisplayName("F-005 AC-48 the rest audience check never consults the cimd source")
    void theRestAudienceCheckNeverConsultsTheCimdSource() throws Exception {
        // Arrange
        String cimdClientId = "https://client.example.org/oauth/client.json";
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore store =
                mock(org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore.class);
        OAuth2Config.Entry entry = new OAuth2Config.Entry();
        entry.setClientId(cimdClientId);
        entry.setResources(List.of(RESOURCE));
        entry.setScopes(List.of("mcp"));
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository cimd =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository(
                        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.of(List.of(entry), OWN_ISSUER, REST_AUDIENCE), store);
        @SuppressWarnings("unchecked")
        ObjectProvider<RegisteredClientRepository> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(new CompositeRegisteredClientRepository(clients, List.of(cimd)));
        OAuth2Config config = new OAuth2Config();
        config.setEnabled(true);
        OAuth2ConfigService configService = mock(OAuth2ConfigService.class);
        when(configService.getDefaultConfig()).thenReturn(config);
        OAuth2TokenService withCimd = new OAuth2TokenService(configService, registry, provider) {
            @Override
            NimbusJwtDecoder newOwnDecoder() {
                return NimbusJwtDecoder.withPublicKey(publicKey).build();
            }

            @Override
            ApplicationInfo homeRepository() {
                return home;
            }
        };

        // Act
        OAuth2TokenService.AuthenticatedToken cimdAudience = withCimd.extractUsername(token(OWN_ISSUER, cimdClientId));
        OAuth2TokenService.AuthenticatedToken legacyAudience = withCimd.extractUsername(token(OWN_ISSUER, "legacy-client"));
        OAuth2TokenService.AuthenticatedToken restAudience = withCimd.extractUsername(token(OWN_ISSUER, REST_AUDIENCE));

        // Assert
        assertNull(cimdAudience, "refused as any token with an unknown audience");
        assertNotNull(legacyAudience, "the static clients are still consulted");
        assertNotNull(restAudience);
        Mockito.verifyNoInteractions(store);
    }

    @Test
    @DisplayName("F-001 AC-22 applies the audience check to the token of a DPoP request")
    void appliesTheAudienceCheckToTheTokenOfADPoPRequest() throws Exception {
        // Arrange
        Map<String, Object> cnf = Map.of("jkt", "thumbprint");
        DPoPProofValidator proofValidator = mock(DPoPProofValidator.class);
        AuthenticationToolAPI authTool = mock(AuthenticationToolAPI.class);
        DelegatedAccessAuthenticator authenticator = new DelegatedAccessAuthenticator(underTest, proofValidator, () -> home, () -> authTool);

        // Act
        dpopRequest(authenticator, token(OWN_ISSUER, List.of(RESOURCE), cnf));
        dpopRequest(authenticator, token(OWN_ISSUER, List.of("resource-client"), cnf));
        int refusedBeforeTheProof = org.mockito.Mockito.mockingDetails(proofValidator).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("validate")).toList().size();
        dpopRequest(authenticator, token(OWN_ISSUER, List.of("legacy-client"), cnf));
        dpopRequest(authenticator, token(OWN_ISSUER, List.of(REST_AUDIENCE), cnf));
        int afterTheAcceptedOnes = org.mockito.Mockito.mockingDetails(proofValidator).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("validate")).toList().size();

        // Assert
        // a refused token never reaches the check of the proof, an accepted one does (the rest of the call is mocked)
        assertEquals(0, refusedBeforeTheProof);
        assertEquals(2, afterTheAcceptedOnes);
    }

    private void dpopRequest(DelegatedAccessAuthenticator authenticator, String token) throws Exception {
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getMethod()).thenReturn("GET");
        when(real.getRequestURI()).thenReturn("/edu-sharing/rest/node/v1/nodes");
        when(real.getContextPath()).thenReturn("/edu-sharing");
        when(real.getHeader("Authorization")).thenReturn("DPoP " + token);
        when(real.getHeaders("DPoP")).thenReturn(Collections.enumeration(List.of("proof")));
        HttpServletResponse response = mock(HttpServletResponse.class);
        authenticator.handleDPoPRequest(new RequestLocalSessionRequest(real), response);
    }

    @Test
    @DisplayName("F-001 AC-23 accepts the token of a connector client")
    void acceptsTheTokenOfAConnectorClient() throws Exception {
        // Arrange
        String token = token(OWN_ISSUER, "connector-1");

        // Act
        OAuth2TokenService.AuthenticatedToken result = underTest.extractUsername(token);

        // Assert
        assertNotNull(result);
        assertEquals("alice", result.username());
    }

    @Test
    @DisplayName("F-008 AC-5 AC-7 reads the accessToken parameter from the query string only and the bearer header by the shared syntax")
    void getAccessTokenReadsTheQueryStringAndTheSharedBearerSyntax() {
        // Arrange
        HttpServletRequest queryAndHeader = mock(HttpServletRequest.class);
        when(queryAndHeader.getQueryString()).thenReturn("accessToken=from-query&accessToken=other");
        when(queryAndHeader.getHeader("Authorization")).thenReturn("Bearer from-header");
        HttpServletRequest formBody = mock(HttpServletRequest.class);
        when(formBody.getParameter("accessToken")).thenReturn("from-body");
        when(formBody.getHeader("Authorization")).thenReturn("bearer   from-header");
        HttpServletRequest malformed = mock(HttpServletRequest.class);
        when(malformed.getHeader("Authorization")).thenReturn("Bearerfrom-header");

        // Act / Assert
        assertEquals("from-query", underTest.getAccessToken(queryAndHeader));
        assertEquals("from-header", underTest.getAccessToken(formBody));
        assertNull(underTest.getAccessToken(malformed));
    }
}
