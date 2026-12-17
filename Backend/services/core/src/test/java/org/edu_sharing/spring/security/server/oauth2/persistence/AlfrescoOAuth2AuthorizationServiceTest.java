package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.repo.transaction.RetryingTransactionHelper.RetryingTransactionCallback;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Guards the polymorphic type validator of the mapper the authorization is persisted with. Without the
 * types named there, a consent flow fails on the way back out of oauth2_authorization with
 * "Could not resolve type id ... denied resolution", and the user never gets an authorization code.
 */
class AlfrescoOAuth2AuthorizationServiceTest {

    /**
     * the key spring authorization server stores the authentication of the user under
     */
    private static final String PRINCIPAL_ATTRIBUTE = java.security.Principal.class.getName();

    private JdbcTemplate jdbc;
    private AlfrescoOAuth2AuthorizationService underTest;
    private RegisteredClient client;

    @BeforeEach
    void setUp() {
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        database.initializeSchema();
        jdbc = database.jdbcTemplate();
        client = RegisteredClient.withId("client-id").clientId("client")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://client.example.org/callback").build();
        RetryingTransactionHelper transactionHelper = Mockito.mock(RetryingTransactionHelper.class);
        // the transaction of alfresco is not the subject here: run the callback
        Mockito.when(transactionHelper.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        underTest = new AlfrescoOAuth2AuthorizationService(jdbc, new InMemoryRegisteredClientRepository(client), transactionHelper);
    }

    @Test
    @DisplayName("F-002 AC-33 save fills the column parent_id with the origin")
    void saveFillsTheColumnParentIdWithTheOrigin() {
        // Arrange
        OAuth2Authorization origin = authorization("origin", null);
        OAuth2Authorization exchanged = authorization("exchanged", "origin");

        // Act
        underTest.save(origin);
        underTest.save(exchanged);

        // Assert
        assertNull(parentId("origin"));
        assertEquals("origin", parentId("exchanged"));
    }

    @Test
    @DisplayName("F-002 AC-34 removing an authorization removes the authorizations exchanged from it")
    void removingAnAuthorizationRemovesTheAuthorizationsExchangedFromIt() {
        // Arrange
        OAuth2Authorization origin = authorization("origin", null);
        underTest.save(origin);
        underTest.save(authorization("exchanged-1", "origin"));
        underTest.save(authorization("exchanged-2", "origin"));

        // Act
        underTest.remove(origin);

        // Assert
        assertEquals(Set.of(), ids());
    }

    @DisplayName("F-002 AC-35 invalidating a token of an authorization removes the authorizations exchanged from it")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"access token", "refresh token"})
    void invalidatingATokenOfAnAuthorizationRemovesTheAuthorizationsExchangedFromIt(String invalidated) {
        // Arrange
        OAuth2Authorization origin = authorization("origin", null);
        underTest.save(origin);
        underTest.save(authorization("exchanged", "origin"));
        underTest.save(authorization("other", null));
        OAuth2Authorization.Token<?> token = invalidated.equals("access token") ? origin.getAccessToken() : origin.getRefreshToken();

        // Act
        underTest.save(OAuth2Authorization.from(origin).invalidate(token.getToken()).build());

        // Assert
        assertEquals(Set.of("origin", "other"), ids());
    }

    @Test
    @DisplayName("F-002 AC-36 removing an exchanged authorization leaves origin and others untouched")
    void removingAnExchangedAuthorizationLeavesOriginAndOthersUntouched() {
        // Arrange
        OAuth2Authorization origin = authorization("origin", null);
        OAuth2Authorization exchanged = authorization("exchanged", "origin");
        underTest.save(origin);
        underTest.save(exchanged);
        underTest.save(authorization("sibling", "origin"));
        underTest.save(authorization("other", null));

        // Act
        underTest.remove(exchanged);

        // Assert
        assertEquals(Set.of("origin", "sibling", "other"), ids());
        // invalidating the exchanged authorization does not touch them either
        OAuth2Authorization sibling = underTest.findById("sibling");
        underTest.save(OAuth2Authorization.from(sibling).invalidate(sibling.getAccessToken().getToken()).build());
        assertEquals(Set.of("origin", "sibling", "other"), ids());
    }

    @Test
    @DisplayName("F-005 AC-7 saves and reads an authorization of a CIMD client")
    void savesAndReadsAnAuthorizationOfACimdClient() {
        // Arrange
        String clientId = "https://client.example.org/oauth/client.json";
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore store =
                Mockito.mock(org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore.class);
        Mockito.when(store.resolve(clientId)).thenReturn(java.util.Optional.of(
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentValidator(java.time.Clock.systemUTC())
                        .check(clientId, java.util.Map.of("client_id", clientId, "redirect_uris", List.of("https://client.example.org/callback"))).document()));
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient allowed =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient(clientId,
                        List.of("https://mcp.example.org/mcp"), List.of("mcp"));
        org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Entry entry = new org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Entry();
        entry.setClientId(allowed.clientId());
        entry.setResources(allowed.resources());
        entry.setScopes(allowed.scopes());
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository repository =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository(
                        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.of(List.of(entry), null, null), store);
        RetryingTransactionHelper transactionHelper = Mockito.mock(RetryingTransactionHelper.class);
        Mockito.when(transactionHelper.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        AlfrescoOAuth2AuthorizationService service = new AlfrescoOAuth2AuthorizationService(jdbc, repository, transactionHelper);
        RegisteredClient cimdClient = repository.findByClientId(clientId);
        Instant now = Instant.now();
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(cimdClient)
                .id("cimd-authorization")
                .principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-cimd", now, now.plusSeconds(300), Set.of("mcp")))
                .refreshToken(new OAuth2RefreshToken("refresh-cimd", now, now.plusSeconds(3000)))
                .build();

        // Act
        service.save(authorization);
        OAuth2Authorization byId = service.findById("cimd-authorization");
        OAuth2Authorization byToken = service.findByToken("refresh-cimd", org.springframework.security.oauth2.server.authorization.OAuth2TokenType.REFRESH_TOKEN);

        // Assert
        assertEquals(43, cimdClient.getId().length());
        assertEquals(cimdClient.getId(), jdbc.queryForObject("SELECT registered_client_id FROM oauth2_authorization WHERE id = ?", String.class, "cimd-authorization"));
        assertEquals(cimdClient.getId(), byId.getRegisteredClientId(), "the row mapper found the client by its id");
        assertEquals("access-cimd", byId.getAccessToken().getToken().getTokenValue());
        assertEquals("cimd-authorization", byToken.getId());
        assertEquals(cimdClient.getId(), byToken.getRegisteredClientId());
    }

    /** An authorization with an access and a refresh token, exchanged from the authorization with the given id if there is one. */
    private OAuth2Authorization authorization(String id, String origin) {
        Instant now = Instant.now();
        OAuth2Authorization.Builder builder = OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + id, now, now.plusSeconds(300), Set.of("read")))
                .refreshToken(new OAuth2RefreshToken("refresh-" + id, now, now.plusSeconds(3000)));
        if (origin != null) {
            builder.attribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN, origin);
        }
        return builder.build();
    }

    private String parentId(String id) {
        return jdbc.queryForObject("SELECT parent_id FROM oauth2_authorization WHERE id = ?", String.class, id);
    }

    private Set<String> ids() {
        return Set.copyOf(jdbc.queryForList("SELECT id FROM oauth2_authorization", String.class));
    }

    @Test
    @DisplayName("the authentication AcegiBackedSecurityContextHolderStrategy builds survives a round trip")
    void serializesEduSharingPrincipal() {
        Collection<GrantedAuthority> authorities = List.of(
                new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("GROUP_EVERYONE"));
        // the alfresco backed principal: hashIndicator and salt come straight off RepositoryAuthenticatedUser
        EduSharingPrincipal principal =
                new EduSharingPrincipal("admin", authorities, List.of("md4"), "0123456789abcdef");

        UsernamePasswordAuthenticationToken token = roundTrip(principal, authorities);

        EduSharingPrincipal restored = assertInstanceOf(EduSharingPrincipal.class, token.getPrincipal());
        assertEquals("admin", restored.getUsername());
        assertEquals(List.of("ROLE_USER", "GROUP_EVERYONE"),
                restored.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList());
        assertEquals(List.of("md4"), restored.getHashIndicator());
        assertEquals("0123456789abcdef", restored.getSalt());
        // the strategy puts the principal into the details as well
        assertInstanceOf(EduSharingPrincipal.class, token.getDetails());
    }

    @DisplayName("the concrete collection type of the alfresco fields does not matter")
    @Test
    void serializesMutableCollections() {
        Collection<GrantedAuthority> authorities = new ArrayList<>(List.of(new SimpleGrantedAuthority("ROLE_USER")));
        EduSharingPrincipal principal =
                new EduSharingPrincipal("admin", authorities, new ArrayList<>(List.of("md4")), "salt");

        UsernamePasswordAuthenticationToken token = roundTrip(principal, authorities);

        assertEquals("admin", ((EduSharingPrincipal) token.getPrincipal()).getUsername());
    }

    @DisplayName("an alfresco user without a stored password hash has neither hashIndicator nor salt")
    @Test
    void serializesWithoutHashIndicatorAndSalt() {
        Collection<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        EduSharingPrincipal principal = new EduSharingPrincipal("admin", authorities, null, (Serializable) null);

        UsernamePasswordAuthenticationToken token = roundTrip(principal, authorities);

        assertEquals("admin", ((EduSharingPrincipal) token.getPrincipal()).getUsername());
    }

    /**
     * writes the attribute map the way JdbcOAuth2AuthorizationService does and reads it back
     */
    private UsernamePasswordAuthenticationToken roundTrip(EduSharingPrincipal principal,
                                                          Collection<GrantedAuthority> authorities) {
        UsernamePasswordAuthenticationToken token =
                UsernamePasswordAuthenticationToken.authenticated(principal, "credentials", authorities);
        token.setDetails(principal);

        // a LinkedHashMap like the one OAuth2Authorization holds - a final map type would carry no type
        // id and would not exercise the validator at all
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(PRINCIPAL_ATTRIBUTE, token);

        JsonMapper jsonMapper = AlfrescoOAuth2AuthorizationService.createJsonMapper();
        String json = jsonMapper.writeValueAsString(attributes);
        Map<String, Object> restored = jsonMapper.readValue(json,
                jsonMapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
        return assertInstanceOf(UsernamePasswordAuthenticationToken.class, restored.get(PRINCIPAL_ATTRIBUTE));
    }
}
