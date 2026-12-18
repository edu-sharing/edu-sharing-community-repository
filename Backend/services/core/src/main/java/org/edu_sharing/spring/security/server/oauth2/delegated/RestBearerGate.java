package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.spring.security.server.oauth2.BearerTokenParser;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;

import java.io.IOException;

/**
 * The decision of the filters behind {@link JwtRequestLocalSessionFilter} for a bearer token for the REST audience (F-008): such a token is
 * accepted only in a request that the filter marked as request-local; in any other request (another path, the {@code accessToken} parameter) it
 * is answered with 401 and never logged in. A malformed bearer header is answered with 401 as well.
 */
@Slf4j
public final class RestBearerGate {

    private RestBearerGate() {
    }

    /**
     * Whether the request carries a token for the REST audience (unverified {@code aud}) in the bearer header or in the {@code accessToken}
     * parameter, or a malformed bearer header: no guest session may be made for it (F-008 AC-3).
     */
    public static boolean carriesRestAudienceTokenOrMalformedHeader(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (BearerTokenParser.isMalformedHeader(header)) {
            return true;
        }
        return isRestAudience(BearerTokenParser.fromHeader(header)) || isRestAudience(BearerTokenParser.fromQuery(request));
    }

    /**
     * Refuses what must not get past the filters that log a user in: a malformed bearer header (F-008 AC-8), a token for the REST audience in the
     * {@code accessToken} parameter or together with it (AC-43), and a token for the REST audience in the header of a request that is not
     * request-local (AC-4, AC-11, AC-46).
     *
     * @param considerQueryParameter whether the {@code accessToken} parameter is read on this path ({@code AuthenticationFilter} and
     *                               {@code AuthenticationFilterPreview}; the REST API does not read it)
     * @return true if the response (401) is written and the caller must stop
     */
    public static boolean rejectOutsideRequestLocalSession(HttpServletRequest request, HttpServletResponse response, boolean considerQueryParameter)
            throws IOException {
        String header = request.getHeader("Authorization");
        if (BearerTokenParser.isMalformedHeader(header)) {
            return invalidToken(response);
        }
        boolean restHeader = isRestAudience(BearerTokenParser.fromHeader(header));
        if (restHeader && !JwtRequestLocalSessionFilter.isMarked(request)) {
            return invalidToken(response);
        }
        if (considerQueryParameter) {
            String parameter = BearerTokenParser.fromQuery(request);
            if (parameter != null && !parameter.isBlank() && (restHeader || isRestAudience(parameter))) {
                return invalidToken(response);
            }
        }
        return false;
    }

    /**
     * Logs the user of the bearer token of a request-local request into its request-local session (for {@code /preview} and {@code
     * /eduservlet/download}). A token that cannot be verified, whose user cannot be logged in, or that is bound to a key or restricted (F-008
     * AC-53) is answered with 401 without the text of an exception.
     *
     * @return true if the user is logged in; false if the response (401) is written
     */
    public static boolean authenticate(HttpServletRequest request, HttpServletResponse response, OAuth2TokenService tokenService,
                                       DelegatedAccessAuthenticator delegatedAccessAuthenticator) throws IOException {
        String token = BearerTokenParser.fromHeader(request.getHeader("Authorization"));
        if (token == null || tokenService == null) {
            return !invalidToken(response);
        }
        try {
            OAuth2TokenService.AuthenticatedToken authenticated = tokenService.extractUsername(token);
            if (authenticated == null || authenticated.username() == null || authenticated.username().isBlank()) {
                return !invalidToken(response);
            }
            if (delegatedAccessAuthenticator != null
                    && delegatedAccessAuthenticator.rejectIfDelegated(authenticated, response, HttpServletResponse.SC_UNAUTHORIZED)) {
                return false;
            }
            AuthenticationToolAPI.getInstance().authenticateUser(authenticated.username(), request.getSession(), CCConstants.AUTH_TYPE_OAUTH);
            return true;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            log.warn("could not log in the user of a bearer token for the REST audience: {}", e.getMessage());
            return !invalidToken(response);
        }
    }

    /** Answers 401 with {@code WWW-Authenticate: Bearer error="invalid_token"} and no body. Always returns true. */
    public static boolean invalidToken(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"");
        response.flushBuffer();
        return true;
    }

    private static boolean isRestAudience(String token) {
        return token != null && !token.isBlank() && JwtRequestLocalSessionFilter.isRestAudienceToken(token);
    }
}
