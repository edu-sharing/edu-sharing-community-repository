package org.edu_sharing.spring.security.server.oauth2.cimd;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.spring.security.server.oauth2.ClientSources;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.web.authentication.AuthenticationConverter;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wraps a converter of the authorization endpoint and, for an authorization request, does what must happen before the request is
 * authenticated (F-005):
 * <ul>
 *   <li>AC-32: a request of a client of a client metadata document without {@code scope} gets the scopes of its entry. This has to be done
 *       here: the filter sends the scopes of the converted request to the consent page, not those of the authenticated one;</li>
 *   <li>AC-58: an {@code https} {@code client_id} that is not on the allow-list is logged at INFO, once per client id and minute, so that an
 *       operator finds the client id of an assistant and can add it. Nothing is fetched for it (AC-5).</li>
 * </ul>
 * Everything else, and every request of any other client, passes unchanged.
 */
@Slf4j
public final class ClientIdMetadataAuthorizationRequestConverter implements AuthenticationConverter {

    static final Duration LOG_INTERVAL = Duration.ofMinutes(1);
    private static final int MAX_LOGGED_CLIENT_IDS = 1000;
    private static final int MAX_LOGGED_LENGTH = 300;

    private final AuthenticationConverter delegate;
    private final ClientSources clients;
    private final Clock clock;
    /** when a client id was logged last; bounded, so that clients ids made up by anybody cannot fill the memory */
    private final Map<String, Instant> logged = new ConcurrentHashMap<>();

    public ClientIdMetadataAuthorizationRequestConverter(AuthenticationConverter delegate, ClientSources clients, Clock clock) {
        this.delegate = delegate;
        this.clients = clients;
        this.clock = clock;
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        Authentication converted = delegate.convert(request);
        if (!(converted instanceof OAuth2AuthorizationCodeRequestAuthenticationToken token) || token.getClientId() == null) {
            return converted;
        }
        RegisteredClient client = clients.findByClientId(token.getClientId());
        if (client == null) {
            logUnlisted(token.getClientId());
            return converted;
        }
        if (token.getScopes().isEmpty() && ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client)) {
            return new OAuth2AuthorizationCodeRequestAuthenticationToken(token.getAuthorizationUri(), token.getClientId(),
                    (Authentication) token.getPrincipal(), token.getRedirectUri(), token.getState(), client.getScopes(),
                    token.getAdditionalParameters());
        }
        return converted;
    }

    /** AC-58 */
    private void logUnlisted(String clientId) {
        if (!clientId.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return;
        }
        ClientIdMetadataRegisteredClientRepository source = clients.clientIdMetadataClients();
        if (source != null && source.isListed(clientId)) {
            // listed, but its document cannot be used: the validator or the store said why
            return;
        }
        Instant now = clock.instant();
        if (logged.size() >= MAX_LOGGED_CLIENT_IDS) {
            logged.values().removeIf(at -> at.plus(LOG_INTERVAL).isBefore(now));
            if (logged.size() >= MAX_LOGGED_CLIENT_IDS) {
                return;
            }
        }
        boolean[] shouldLog = {false};
        logged.compute(clientId, (id, last) -> {
            if (last == null || !now.isBefore(last.plus(LOG_INTERVAL))) {
                shouldLog[0] = true;
                return now;
            }
            return last;
        });
        if (shouldLog[0]) {
            log.info(
                    "an authorization request names the client id {}, which is not on the list of allowed client id metadata documents",
                    printable(clientId));
        }
    }

    /** The client id is made up by the caller: no control characters in the log, and not too long. */
    private static String printable(String clientId) {
        String cleaned = clientId.replaceAll("\\p{Cntrl}", "?");
        return cleaned.length() > MAX_LOGGED_LENGTH ? cleaned.substring(0, MAX_LOGGED_LENGTH) + "..." : cleaned;
    }
}
