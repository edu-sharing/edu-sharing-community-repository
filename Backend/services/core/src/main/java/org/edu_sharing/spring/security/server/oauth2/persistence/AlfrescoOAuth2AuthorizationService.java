package org.edu_sharing.spring.security.server.oauth2.persistence;

import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.transaction.TransactionService;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.RefreshTokenGuard;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.RotatedRefreshTokens;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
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

import java.time.Clock;
import java.util.List;
import java.util.function.Supplier;

@Slf4j
public class AlfrescoOAuth2AuthorizationService implements OAuth2AuthorizationService, RotatedRefreshTokens {

    /** The start of the message of Spring's row mapper when the client of a row is not found. */
    private static final String CLIENT_NOT_FOUND = "The RegisteredClient with id '";

    /** F-008 AC-17: the method the client authenticated with when the authorization got its first refresh token. */
    public static final String ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD = "edu_sharing.client_authentication_method";
    /** F-008 AC-17: the time of that grant, an ISO-8601 instant. */
    public static final String ATTRIBUTE_AUTHORIZED_AT = "edu_sharing.authorized_at";

    private final JdbcOAuth2AuthorizationService delegate;
    private final RegisteredClientRepository registeredClientRepository;
    private final JdbcTemplate jdbcTemplate;
    private final RetryingTransactionHelper transactionHelper;
    private final Clock clock;

    /**
     * The transaction helper of storing and removing (F-008 AC-20): one retry without waiting, so that a database outage does not hold every
     * token request through the twenty retries of the shared helper of Alfresco, which stays as it is.
     * ({@code setRetryWaitIncrementMs} refuses 0, so the increment stays at its default; the wait is bounded by the maximum.)
     */
    public static RetryingTransactionHelper storageTransactionHelper(TransactionService transactionService) {
        RetryingTransactionHelper helper = new RetryingTransactionHelper();
        helper.setTransactionService(transactionService);
        helper.setMaxRetries(2);
        helper.setMinRetryWaitMs(0);
        helper.setMaxRetryWaitMs(0);
        return helper;
    }

    public AlfrescoOAuth2AuthorizationService(JdbcTemplate jdbcTemplate,
                                              RegisteredClientRepository registeredClientRepository,
                                              RetryingTransactionHelper transactionHelper) {
        this(jdbcTemplate, registeredClientRepository, transactionHelper, Clock.systemUTC());
    }

    /**
     * @param transactionHelper the helper that stores and removes, see {@link #storageTransactionHelper}
     * @param clock             the clock of {@link #ATTRIBUTE_AUTHORIZED_AT}
     */
    public AlfrescoOAuth2AuthorizationService(JdbcTemplate jdbcTemplate,
                                              RegisteredClientRepository registeredClientRepository,
                                              RetryingTransactionHelper transactionHelper, Clock clock) {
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
        this.clock = clock;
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
     * Besides the authorization itself, in one transaction:
     * <ul>
     *   <li>stores the origin of an exchanged authorization (F-002) in the indexed column {@code parent_id};</li>
     *   <li>removes the authorizations exchanged from this one when it carries an invalidated access or refresh token: Spring's revoke endpoint
     *       invalidates the token and saves, it does not call {@link #remove};</li>
     *   <li>gives the authorization the attributes of F-008 AC-17 when it gets its first refresh token;</li>
     *   <li>for a client that cannot keep a secret (F-008 AC-12), stores the hash of the refresh token the request presented before the
     *       authorization is updated with the new token. A primary key conflict means the token was used before (F-008 AC-13) and raises
     *       {@link RotatedRefreshTokenReuseException}; a rotation without a hand-over of the hash fails (F-008 AC-56).</li>
     * </ul>
     *
     * @throws OAuth2StorageException if the authorization cannot be stored (F-008 AC-20)
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        guarded("store an authorization", () -> transactionHelper.doInTransaction(() -> {
            saveInTransaction(authorization);
            return null;
        }));
    }

    private void saveInTransaction(OAuth2Authorization authorization) {
        OAuth2Authorization stored = readById(authorization.getId());
        OAuth2Authorization.Token<OAuth2RefreshToken> previous = stored == null ? null : stored.getRefreshToken();
        OAuth2Authorization.Token<OAuth2RefreshToken> replacement = authorization.getRefreshToken();
        RefreshHandover.Handover handover = RefreshHandover.current();
        OAuth2Authorization toSave = authorization;
        if (replacement != null && previous == null && handover != null && handover.clientAuthenticationMethod() != null) {
            // F-008 AC-17: the first refresh token of the authorization; a refresh builds on the stored one and keeps both
            toSave = OAuth2Authorization.from(authorization)
                    .attribute(ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD, handover.clientAuthenticationMethod())
                    .attribute(ATTRIBUTE_AUTHORIZED_AT, clock.instant().toString())
                    .build();
        }
        if (replacement != null && previous != null && !previous.getToken().getTokenValue().equals(replacement.getToken().getTokenValue())
                && remembersRotatedTokens(authorization)) {
            rememberRotated(authorization, handover);
        }
        delegate.save(toSave);
        String origin = authorization.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN);
        if (origin != null) {
            jdbcTemplate.update("UPDATE oauth2_authorization SET parent_id = ? WHERE id = ?", origin, authorization.getId());
        }
        if (hasInvalidatedToken(authorization)) {
            removeExchangedFrom(authorization);
        }
    }

    /** F-008 AC-12: whether the client of the authorization is one whose rotated refresh tokens are remembered. */
    private boolean remembersRotatedTokens(OAuth2Authorization authorization) {
        RegisteredClient client = registeredClientRepository.findById(authorization.getRegisteredClientId());
        return client != null && RefreshTokenGuard.isPublicClient(client);
    }

    private void rememberRotated(OAuth2Authorization authorization, RefreshHandover.Handover handover) {
        if (handover == null || handover.refreshTokenHash() == null) {
            // F-008 AC-56: a new provider without the guard must not switch the reuse detection off unnoticed
            throw new OAuth2StorageException("the refresh token of an authorization is replaced without the hash of the token the request presented");
        }
        try {
            jdbcTemplate.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES (?, ?)",
                    handover.refreshTokenHash(), authorization.getId());
        } catch (DuplicateKeyException e) {
            // deliberately without the database exception as cause: the transaction helper must not retry it (F-008 AC-13)
            throw new RotatedRefreshTokenReuseException();
        }
    }

    /**
     * F-008 AC-47: if the refresh token was rotated out of an authorization of the client, removes that authorization and the authorizations
     * exchanged from it, in a transaction of its own (the one of a refused save is rolled back by then, F-008 AC-13).
     */
    @Override
    public boolean revokeIfRotated(String refreshToken, String registeredClientId) {
        String hash = RefreshHandover.hash(refreshToken);
        return guarded("revoke an authorization", () -> transactionHelper.doInTransaction(() -> {
            List<String> ids = jdbcTemplate.queryForList(
                    "SELECT a.id FROM oauth2_authorization a JOIN oauth2_rotated_refresh_token r ON r.authorization_id = a.id "
                            + "WHERE r.hash = ? AND a.registered_client_id = ?",
                    String.class, hash, registeredClientId);
            for (String id : ids) {
                jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE parent_id = ?", id);
                // the rotated hashes of the authorization go with it (ON DELETE CASCADE)
                jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE id = ?", id);
            }
            return !ids.isEmpty();
        }, false, true));
    }

    /**
     * Removes the authorization and every authorization that was exchanged from it (F-002); its rotated hashes go with it.
     *
     * @throws OAuth2StorageException if it cannot be removed (F-008 AC-20)
     */
    @Override
    public void remove(OAuth2Authorization authorization) {
        guarded("remove an authorization", () -> transactionHelper.doInTransaction(() -> {
            removeExchangedFrom(authorization);
            delegate.remove(authorization);
            return null;
        }));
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

    /** @throws OAuth2StorageException if it cannot be read, without a retry (F-008 AC-20) */
    @Override
    public OAuth2Authorization findById(String id) {
        return guarded("read an authorization", () -> readById(id));
    }

    /** @throws OAuth2StorageException if it cannot be read, without a retry (F-008 AC-20) */
    @Override
    public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
        return guarded("read an authorization", () -> {
            try {
                return delegate.findByToken(token, tokenType);
            } catch (DataRetrievalFailureException e) {
                return notFoundIfClientIsUnresolvable(e);
            }
        });
    }

    private OAuth2Authorization readById(String id) {
        try {
            return delegate.findById(id);
        } catch (DataRetrievalFailureException e) {
            return notFoundIfClientIsUnresolvable(e);
        }
    }

    /**
     * Runs a read, store or remove and turns every failure into an {@link OAuth2StorageException}, logged once with its cause (F-008 AC-20); the
     * signal of a reused refresh token passes unchanged.
     */
    private <T> T guarded(String what, Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            Throwable reuse = causeOf(e, RotatedRefreshTokenReuseException.class);
            if (reuse != null) {
                throw (RotatedRefreshTokenReuseException) reuse;
            }
            Throwable failure = causeOf(e, OAuth2StorageException.class);
            OAuth2StorageException exception = failure != null ? (OAuth2StorageException) failure
                    : new OAuth2StorageException("could not " + what, e);
            log.error("could not {}", what, exception.getCause() != null ? exception.getCause() : exception);
            throw exception;
        }
    }

    static Throwable causeOf(Throwable throwable, Class<? extends Throwable> type) {
        for (Throwable current = throwable; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (type.isInstance(current)) {
                return current;
            }
        }
        return null;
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
