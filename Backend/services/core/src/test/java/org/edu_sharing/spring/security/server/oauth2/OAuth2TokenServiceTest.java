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
import java.util.List;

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

        clients = mock(RegisteredClientRepository.class);
        when(clients.findByClientId("known-client")).thenReturn(mock(RegisteredClient.class));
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

    private String token(String issuer, String audience) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("alice")
                .expirationTime(new Date(System.currentTimeMillis() + 60_000));
        if (audience != null) {
            claims.audience(audience);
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
}
