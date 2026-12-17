package org.edu_sharing.spring.security.server.oauth2.persistence;

import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientMapper;
import org.edu_sharing.spring.security.server.oauth2.cimd.RotatedRefreshTokens;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.jackson.SecurityJacksonModules;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

@Slf4j
public class AlfrescoOAuth2AuthorizationService implements OAuth2AuthorizationService, RotatedRefreshTokens {

    /** The start of the message of Spring's row mapper when the client of a row is not found. */
    private static final String CLIENT_NOT_FOUND = "The RegisteredClient with id '";

    private final JdbcOAuth2AuthorizationService delegate;
    private final RegisteredClientRepository registeredClientRepository;
    private final JdbcTemplate jdbcTemplate;
    private final RetryingTransactionHelper transactionHelper;

    public AlfrescoOAuth2AuthorizationService(JdbcTemplate jdbcTemplate,
                                              RegisteredClientRepository registeredClientRepository,
                                              RetryingTransactionHelper transactionHelper) {
        JsonMapper jsonMapper = createJsonMapper();
        JdbcOAuth2AuthorizationService delegate =
                new JdbcOAuth2AuthorizationService(jdbcTemplate, registeredClientRepository);
        // the lob handler is left at its default, which is the same new DefaultLobHandler() the
        // two argument constructor above passes to the row mapper it replaces
        delegate.setAuthorizationRowMapper(new JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationRowMapper(
                registeredClientRepository, jsonMapper));
        delegate.setAuthorizationParametersMapper(
                new JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationParametersMapper(jsonMapper));
        this.delegate = delegate;
        this.registeredClientRepository = registeredClientRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionHelper = transactionHelper;
    }

    /**
     * The mapper the authorization is persisted with, widened by the types edu-sharing puts into the
     * authorization attributes.
     * <p>
     * When consent is required, the authorization - including the {@code Authentication} of the user - is
     * written to {@code oauth2_authorization} before the consent page is shown and read back when the user
     * confirms. On the {@code /oauth2server} filter chain that authentication is always the
     * {@code UsernamePasswordAuthenticationToken} holding an {@link EduSharingPrincipal} that
     * {@code AcegiBackedSecurityContextHolderStrategy} builds from the alfresco session, no matter how the
     * user logged in.
     * <p>
     * Reading it back needs the principal to pass the polymorphic type validator. Up to spring security 6
     * it did so implicitly: {@code AllowlistTypeIdResolver} accepted any class carrying jackson
     * annotations, and {@link EduSharingPrincipal} carries {@code @JsonTypeInfo} and {@code @JsonCreator}.
     * Spring security 7 replaced that resolver with a {@code BasicPolymorphicTypeValidator} built from the
     * security modules alone, so the type has to be named explicitly now.
     */
    static JsonMapper createJsonMapper() {
        BasicPolymorphicTypeValidator.Builder typeValidator = BasicPolymorphicTypeValidator.builder()
                // the principal itself
                .allowIfSubType(EduSharingPrincipal.class)
                // its authorities and hashIndicator, whose concrete collection type varies
                .allowIfSubType("java.util.")
                // its salt, declared as Serializable but a string in every alfresco setup - a different
                // type shows up as a denied type id naming the class, add it here when it does
                .allowIfSubType(String.class);
        return JsonMapper.builder()
                .addModules(SecurityJacksonModules.getModules(
                        AlfrescoOAuth2AuthorizationService.class.getClassLoader(), typeValidator))
                .build();
    }

    /**
     * Besides the authorization itself, stores the origin of an exchanged authorization (F-002) in the indexed column {@code parent_id}, and
     * removes the authorizations exchanged from this one when it carries an invalidated access or refresh token: Spring's revoke endpoint
     * invalidates the token and saves, it does not call {@link #remove}.
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        transactionHelper.doInTransaction(() -> {
            try {
                OAuth2RefreshToken rotatedOut = rotatedOutRefreshToken(authorization);
                delegate.save(authorization);
                if (rotatedOut != null) {
                    jdbcTemplate.update("UPDATE oauth2_authorization SET rotated_refresh_token_hash = ? WHERE id = ?",
                            hash(rotatedOut.getTokenValue()), authorization.getId());
                }
                String origin = authorization.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN);
                if (origin != null) {
                    jdbcTemplate.update("UPDATE oauth2_authorization SET parent_id = ? WHERE id = ?", origin, authorization.getId());
                }
                if (hasInvalidatedToken(authorization)) {
                    removeExchangedFrom(authorization);
                }
            } catch (Throwable e) {
                log.error(e.getMessage(), e);
            }
            return null;
        });
    }

    /**
     * The refresh token the stored authorization has and the given one replaces (F-005 AC-51), for an authorization of a client of a Client ID
     * Metadata Document only; null if there is none. Its hash is kept to recognise the reuse of the rotated token.
     */
    private OAuth2RefreshToken rotatedOutRefreshToken(OAuth2Authorization authorization) {
        OAuth2Authorization.Token<OAuth2RefreshToken> replacement = authorization.getRefreshToken();
        if (replacement == null) {
            return null;
        }
        RegisteredClient client = registeredClientRepository.findById(authorization.getRegisteredClientId());
        if (!ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client)) {
            return null;
        }
        OAuth2Authorization stored = findById(authorization.getId());
        OAuth2Authorization.Token<OAuth2RefreshToken> previous = stored == null ? null : stored.getRefreshToken();
        if (previous == null || previous.getToken().getTokenValue().equals(replacement.getToken().getTokenValue())) {
            return null;
        }
        return previous.getToken();
    }

    /** F-005 AC-51: the lower case hex of the SHA-256 of the token. */
    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean revokeIfRotated(String refreshToken, String registeredClientId) {
        String hash = hash(refreshToken);
        return transactionHelper.doInTransaction(() -> {
            List<String> ids = jdbcTemplate.queryForList(
                    "SELECT id FROM oauth2_authorization WHERE rotated_refresh_token_hash = ? AND registered_client_id = ?",
                    String.class, hash, registeredClientId);
            for (String id : ids) {
                jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE parent_id = ?", id);
                jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE id = ?", id);
            }
            return !ids.isEmpty();
        });
    }

    /** Removes the authorization and every authorization that was exchanged from it (F-002). */
    @Override
    public void remove(OAuth2Authorization authorization) {
        transactionHelper.doInTransaction(() -> {
            try {
                removeExchangedFrom(authorization);
                delegate.remove(authorization);
            } catch (Throwable e) {
                log.error(e.getMessage(), e);
            }
            return null;
        });
    }

    private static boolean hasInvalidatedToken(OAuth2Authorization authorization) {
        return isInvalidated(authorization.getAccessToken()) || isInvalidated(authorization.getRefreshToken());
    }

    private static boolean isInvalidated(OAuth2Authorization.Token<?> token) {
        return token != null && token.isInvalidated();
    }

    private void removeExchangedFrom(OAuth2Authorization origin) {
        jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE parent_id = ?", origin.getId());
    }

    @Override
    public OAuth2Authorization findById(String id) {
        try {
            return delegate.findById(id);
        } catch (DataRetrievalFailureException e) {
            return notFoundIfClientIsUnresolvable(e);
        }
    }

    @Override
    public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
        try {
            return delegate.findByToken(token, tokenType);
        } catch (DataRetrievalFailureException e) {
            return notFoundIfClientIsUnresolvable(e);
        }
    }

    /**
     * Spring's row mapper fails with a {@link DataRetrievalFailureException} when the client of a stored authorization is not found. For a client
     * of a Client ID Metadata Document that is no error of the server: the client was removed from the list or its document is not usable
     * (F-005 AC-52 to AC-55). The authorization is then as good as not found, so that refresh, token exchange and introspection answer
     * {@code invalid_grant} or {@code active=false} and a revocation answers 200. Any other failure is passed on.
     */
    private OAuth2Authorization notFoundIfClientIsUnresolvable(DataRetrievalFailureException e) {
        if (e.getMessage() != null && e.getMessage().startsWith(CLIENT_NOT_FOUND)) {
            log.info("an authorization is treated as not found: {}", e.getMessage());
            return null;
        }
        throw e;
    }
}
