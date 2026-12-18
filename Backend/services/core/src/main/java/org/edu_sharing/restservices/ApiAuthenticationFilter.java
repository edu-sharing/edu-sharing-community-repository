package org.edu_sharing.restservices;

import com.typesafe.config.Config;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.apache.commons.lang3.StringUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.authentication.subsystems.SubsystemChainingAuthenticationService;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.authentication.AuthenticationFilter;
import org.edu_sharing.repository.server.authentication.ContextManagementFilter;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.security.JwtTokenUtil;
import org.edu_sharing.service.authentication.oauth2.TokenService;
import org.edu_sharing.service.authority.AuthorityService;
import org.edu_sharing.service.authority.AuthorityServiceFactory;
import org.edu_sharing.service.authority.AuthorityServiceHelper;
import org.edu_sharing.service.config.ConfigServiceFactory;
import org.edu_sharing.service.toolpermission.ToolPermissionServiceFactory;
import org.edu_sharing.spring.security.basic.CSRFConfig;
import org.edu_sharing.spring.security.server.oauth2.BearerTokenParser;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessAuthenticator;
import org.edu_sharing.spring.security.server.oauth2.delegated.RestBearerGate;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public class ApiAuthenticationFilter implements jakarta.servlet.Filter {

    /**
     * Response header telling the caller whether the request was answered as a
     * real authenticated user ("true") or as a guest/anonymous user ("false").
     * Needed because a guest may still receive a 200 response (with a reduced
     * subset of data) so the HTTP status alone does not reveal the auth state.
     */
    public static final String HEADER_AUTHENTICATED = "X-Edu-Authenticated";

    /**
     * Endpoints that receive a bearer token which is not an oauth2 access token but is validated
     * by the endpoint itself (e.g. the LTI dynamic registration token issued by this platform).
     * The oauth2 handling is skipped for them, so such a token does not get rejected here.
     */
    private static final List<String> SELF_VALIDATED_BEARER_ENDPOINTS = List.of(
            "/ltiplatform/v13/openid-registration");

    /**
     * Header carrying the rendering token ({@link NodeDao#getJWT}) of the rendering web component.
     * <p>
     * The token is handed to the web component together with the signed node, i.e. when a material
     * is embedded in a foreign context (lms, ...). There is no repository session, so without the
     * token the {@link #RENDER_TOKEN_ENDPOINTS} would only work with an activated guest.
     * <p>
     * A separate header (instead of {@code Authorization: Bearer}) keeps it apart from the oauth2
     * handling: the web component may send it with every request, it is only evaluated on the
     * {@link #RENDER_TOKEN_ENDPOINTS} and ignored everywhere else, so the endpoint list only exists here.
     */
    public static final String HEADER_RENDER_TOKEN = "X-Edu-Render-Token";

    /**
     * The only endpoints that accept the {@link #HEADER_RENDER_TOKEN}. Since the token is part of the
     * embedding page it is restricted to GET requests on read-only endpoints which do not return
     * user specific data.
     */
    private static final List<Pattern> RENDER_TOKEN_ENDPOINTS = List.of(
            // metadataset definition, required by the inline metadata viewer of the web component
            Pattern.compile("^/mds/v1/metadatasets/[^/]+/[^/]+$"),
            // connector list (configuration only), to offer opening material with a connector
            // (the connector itself is opened via the ConnectorServlet, which requires a login)
            Pattern.compile("^/connector/v1/connectors/[^/]+/list$"));

    Logger logger = Logger.getLogger(ApiAuthenticationFilter.class);

    private TokenService tokenService;

    private OAuth2TokenService oAuth2TokenService;

    private DelegatedAccessAuthenticator delegatedAccessAuthenticator;

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp,
                         FilterChain chain) throws IOException, ServletException {

        HttpServletRequest httpReq = (HttpServletRequest) req;
        HttpServletResponse httpResp = (HttpServletResponse) resp;

        if ("OPTIONS".equals(httpReq.getMethod())) {
            chain.doFilter(req, resp);
            return;
        }

        if (DelegatedAccessAuthenticator.isDPoPRequest(httpReq)) {
            // a DPoP bound access token (EDUC-5): authenticated for this request only, restricted to what the token covers
            if (delegatedAccessAuthenticator == null) {
                httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                httpResp.setHeader("WWW-Authenticate", "DPoP error=\"invalid_token\"");
                httpResp.flushBuffer();
            } else if (delegatedAccessAuthenticator.handleDPoPRequest(httpReq, httpResp)) {
                httpResp.addHeader("Access-Control-Expose-Headers", HEADER_AUTHENTICATED);
                httpResp.setHeader(HEADER_AUTHENTICATED, "true");
                chain.doFilter(req, resp);
            }
            return;
        }

        // F-008: a malformed bearer header and a token for the REST audience outside a request-local session are refused before any session is used
        if (!isSelfValidatedBearerEndpoint(httpReq.getPathInfo())
                && RestBearerGate.rejectOutsideRequestLocalSession(httpReq, httpResp, false)) {
            return;
        }

        if (handleRenderTokenRequest(httpReq, httpResp, chain)) {
            return;
        }

        HttpSession session = httpReq.getSession(true);
        //session.setMaxInactiveInterval(30);
        AuthenticationToolAPI authTool = AuthenticationToolAPI.getInstance();
        Map<String, String> validatedAuth = authTool.validateAuthentication(session);

        AuthenticationFilter.handleLocale(true, httpReq.getHeader("locale"), httpReq, httpResp);

        String authHdr = httpReq.getHeader("Authorization");

        // always take the header so we can auth when a guest is activated
        if (authHdr != null) {

            if (authHdr.length() > 5 && authHdr.substring(0, 5).equalsIgnoreCase("BASIC")) {
                logger.debug("auth is BASIC");
                validatedAuth = httpBasicAuth(httpReq, authHdr);
                if (validatedAuth != null) {
                    validatedAuth = applyValidatedAuth(authTool, validatedAuth, session, httpReq, httpResp);
                }
            } else if (BearerTokenParser.startsWithBearer(authHdr)
                    && !isSelfValidatedBearerEndpoint(httpReq.getPathInfo())) {

                logger.info("auth is OAuth");

                // a well formed header, a malformed one was refused above
                String accessToken = BearerTokenParser.fromHeader(authHdr);

                if(oAuth2TokenService != null){
                    try {
                        OAuth2TokenService.AuthenticatedToken authenticated = oAuth2TokenService.extractUsername(accessToken);
                        String userName = authenticated == null ? null : authenticated.username();
                        if(userName == null) {
                            rejectBearerToken(httpResp, "Could not verify access token");
                            return;
                        }
                        // a token bound to a key or restricted to a node is only valid with its DPoP proof
                        if (delegatedAccessAuthenticator != null
                                && delegatedAccessAuthenticator.rejectIfDelegated(authenticated, httpResp, HttpServletResponse.SC_UNAUTHORIZED)) {
                            return;
                        }

                        authTool.authenticateUser(userName,((HttpServletRequest) req).getSession(),CCConstants.AUTH_TYPE_OAUTH);
                        validatedAuth = authTool.validateAuthentication(session);
                        logger.debug("oauth2 username is " + userName);
                    /*Token token = tokenService.getToken(accessToken);

                    if (token != null) {
                        logger.info("oAuthToken:" + token.getAccessToken() + " alfresco ticket:" + token.getTicket());

                        //validate and set current user
                        authTool.storeAuthInfoInSession(
                                token.getUsername(),
                                token.getTicket(),
                                CCConstants.AUTH_TYPE_OAUTH,
                                session);

                        session.setAttribute(CCConstants.AUTH_ACCESS_TOKEN, token.getAccessToken());

                        validatedAuth = authTool.validateAuthentication(session);
                    }*/
                    } catch (Exception ex) {
                        // A caller that presents a bearer token must not silently continue with another
                        // identity. Without this, validatedAuth keeps the session authentication read
                        // above - with a guest configured that is the guest, so a token naming a user
                        // that does not exist in the repository would answer 200 with guest data
                        // instead of failing.
                        logger.error(ex.getMessage(), ex);
                        rejectBearerToken(httpResp, "Could not authenticate access token");
                        return;
                    }
                }else logger.warn("got oauth token but oauth2 service is not available");
            } else if (authHdr.length() > 10 && authHdr.substring(0, 10).equalsIgnoreCase(CCConstants.AUTH_HEADER_EDU_TICKET)) {
                String ticket = authHdr.substring(10).trim();
                if (authTool.validateTicket(ticket)) {
                    // Force a renew of all toolpermissions since they might have now changed!
                    ToolPermissionServiceFactory.getInstance().invalidateSessionCache();
                    //if its APIClient username is ignored and is figured out with authentication service
                    authTool.storeAuthInfoInSession(authTool.getCurrentUser(), ticket, CCConstants.AUTH_TYPE_TICKET, httpReq.getSession());
                    validatedAuth = authTool.validateAuthentication(session);
                }
            }

        }

        // Second step of 2FA: no Authorization header, but session has a pending-2FA username
        // meaning the password was already validated in the first request
        AuthorityService authorityService = AuthorityServiceFactory.getInstance().getLocalService();
        if (authHdr == null && (validatedAuth == null || authorityService.isGuest())) {
            String pending2FaUsername = (String) session.getAttribute(CCConstants.SESSION_2FA_PENDING_USERNAME);
            if (pending2FaUsername != null && httpReq.getHeader("X-2FA-Token") != null) {
                int twoFaCode = httpReq.getIntHeader("X-2FA-Token");
                if (authorityService.validate2Fa(pending2FaUsername, twoFaCode)) {
                    session.removeAttribute(CCConstants.SESSION_2FA_PENDING_USERNAME);
                    validatedAuth = applyValidatedAuth(authTool, pending2FaUsername, session, httpReq, httpResp);
                } else {
                    httpReq.setAttribute(CCConstants.AUTH_ERROR_STATUS, CCConstants.AUTH_ERROR_STATUS_2FA);
                }
            }
        }

        boolean authenticated = validatedAuth != null && !authorityService.isGuest();
        httpResp.addHeader("Access-Control-Expose-Headers", HEADER_AUTHENTICATED);
        httpResp.setHeader(HEADER_AUTHENTICATED, String.valueOf(authenticated));

        Config accessConfig = LightbendConfigLoader.get().getConfig("security.access");
        List<String> AUTHLESS_ENDPOINTS = Arrays.asList(
                "/authentication",
                "/_about",
                "/config",
                "/register",
                "/sharing/v1/sharing",
                "/lti/v13/oidc/login_initiations",
                "/lti/v13/lti13",
                "/lti/v13/registration/dynamic",
                "/lti/v13/jwks",
                "/lti/v13/details",
                "/ltiplatform/v13/openid-configuration",
                "/ltiplatform/v13/openid-registration",
                "/ltiplatform/v13/content",
                "/ltiplatform/v13/generateLoginInitiationFormResourceLink",
                "/ltiplatform/v13/auth");
        List<String> ADMIN_ENDPOINTS = Arrays.asList("/admin", "/bulk", "/lti/v13/registration/static", "/lti/v13/registration/url");
        List<String> DISABLED_ENDPOINTS = new ArrayList<>();

        try {
            if (!ConfigServiceFactory.getCurrentConfig(httpReq).getValue("register.local", true)) {
                if (ConfigServiceFactory.getCurrentConfig(httpReq).getValue("register.recoverPassword", false)) {
                    DISABLED_ENDPOINTS.add("/register/v1/register");
                    DISABLED_ENDPOINTS.add("/register/v1/activate");
                } else {
                    // disable whole api range
                    DISABLED_ENDPOINTS.add("/register");
                }
            }
        } catch (Exception ignored) {
        }

        boolean noAuthenticationNeeded = false;
        String pathInfo = httpReq.getPathInfo();
        for (String endpoint : AUTHLESS_ENDPOINTS) {
            if (pathInfo == null) {
                continue;
            }

            if (pathInfo.startsWith(endpoint)) {
                noAuthenticationNeeded = true;
                break;
            }
        }
        boolean adminRequired = false;
        for (String endpoint : ADMIN_ENDPOINTS) {
            if (pathInfo == null) {
                continue;
            }

            if (pathInfo.startsWith(endpoint)) {
                adminRequired = true;
                break;
            }
        }

        for (String endpoint : DISABLED_ENDPOINTS) {
            if (pathInfo == null) {
                continue;
            }

            if (pathInfo.startsWith(endpoint)) {
                httpResp.setStatus(HttpServletResponse.SC_FORBIDDEN);
                httpResp.flushBuffer();
                httpResp.getWriter().print("This endpoint is disabled via config");
                return;
            }
        }

        for (Map.Entry<String, Object> endpoint : accessConfig.getObject("endpoints").unwrapped().entrySet()) {
            if (pathInfo == null) {
                continue;
            }
            if (pathInfo.startsWith(endpoint.getKey()) && (
                    endpoint.getValue().toString().equalsIgnoreCase("admin") && !AuthorityServiceHelper.isAdmin()
                    || endpoint.getValue().toString().equalsIgnoreCase("disabled")
            )) {
                httpResp.setStatus(HttpServletResponse.SC_FORBIDDEN);
                httpResp.getWriter().print("This endpoint is disabled via config");
                httpResp.flushBuffer();
                return;
            }
        }

        if (adminRequired && !AuthorityServiceFactory.getInstance().getLocalService().isGlobalAdmin()) {
            httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            httpResp.flushBuffer();
            httpResp.getWriter().print("Admin rights are required for this endpoint");
            return;
        }

        // allow authless calls with AUTH_SINGLE_USE_NODEID by appauth
        boolean trustedAuth = ContextManagementFilter.accessTool != null && ContextManagementFilter.accessTool.get() != null;

        // ignore the auth for the login
        if (validatedAuth == null && (!noAuthenticationNeeded && !trustedAuth)) {
            if (pathInfo != null && pathInfo.equals("/openapi.json")) {
                httpResp.setHeader("WWW-Authenticate", "BASIC realm=\"" + "Edu-Sharing Rest API" + "\"");
            }
            httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            httpResp.flushBuffer();
            return;
        }
        if (pathInfo != null && pathInfo.equals("/openapi.json")) {
            String openApiAccess = accessConfig.getString("openapi");
            if (openApiAccess.equalsIgnoreCase("admin") && !AuthorityServiceHelper.isAdmin() || openApiAccess.equalsIgnoreCase("disabled")) {
                httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                httpResp.flushBuffer();
                httpResp.getWriter().print("This endpoint is disabled via config");
                return;
            }
        }
        // Chain other filters
        chain.doFilter(req, resp);
    }

    private Map<String, String> applyValidatedAuth(AuthenticationToolAPI authTool, Map<String, String> validatedAuth, HttpSession session, HttpServletRequest httpReq, HttpServletResponse httpResp) {
        String successfulAuthMethod = SubsystemChainingAuthenticationService.getSuccessFullAuthenticationMethod();
        String authMethod = ("alfrescoNtlm1".equals(successfulAuthMethod) || "alfinst".equals(successfulAuthMethod))
                ? CCConstants.AUTH_TYPE_DEFAULT
                : CCConstants.AUTH_TYPE + successfulAuthMethod;
        authTool.storeAuthInfoInSession(validatedAuth.get(CCConstants.AUTH_USERNAME), validatedAuth.get(CCConstants.AUTH_TICKET), authMethod, session);
        CSRFConfig.csrfInitCookie(httpReq, httpResp);
        return authTool.validateAuthentication(session);
    }

    private Map<String, String> applyValidatedAuth(AuthenticationToolAPI authTool, String username, HttpSession session, HttpServletRequest httpReq, HttpServletResponse httpResp) {
        authTool.authenticateUser(username, session, CCConstants.AUTH_TYPE_DEFAULT);
        CSRFConfig.csrfInitCookie(httpReq, httpResp);
        // 2fa second step: the session still holds the toolpermissions computed for the guest user
        ToolPermissionServiceFactory.getInstance().invalidateSessionCache();
        return authTool.validateAuthentication(session);
    }

    /**
     * Handles a GET request on one of the {@link #RENDER_TOKEN_ENDPOINTS} which carries a valid
     * {@link #HEADER_RENDER_TOKEN}: the request is executed as the {@link CCConstants#PROXY_USER}
     * (like signed lms usage requests, see {@link ContextManagementFilter}), without creating or
     * touching a session. Never as the user of the token: the endpoints are not user specific and the
     * token of an admin / privileged user must not grant its rights. The token only proves a valid
     * embedding of this repository. Requests with an {@code Authorization} header are always handled
     * regularly.
     *
     * @return true if the request was handled, false if the regular handling applies
     */
    private boolean handleRenderTokenRequest(HttpServletRequest httpReq, HttpServletResponse httpResp, FilterChain chain) throws IOException, ServletException {
        String renderToken = httpReq.getHeader(HEADER_RENDER_TOKEN);
        String pathInfo = httpReq.getPathInfo();
        if (StringUtils.isBlank(renderToken) || httpReq.getHeader("Authorization") != null
                || !"GET".equals(httpReq.getMethod()) || pathInfo == null
                || RENDER_TOKEN_ENDPOINTS.stream().noneMatch(p -> p.matcher(pathInfo).matches())) {
            return false;
        }
        Claims claims;
        try {
            claims = JwtTokenUtil.validateToken(renderToken.trim());
        } catch (JwtException | GeneralSecurityException | IllegalArgumentException e) {
            // invalid / expired: ignore the token, the regular handling applies (guest or 401)
            logger.debug("invalid rendering token: " + e.getMessage());
            return false;
        }
        logger.debug("rendering token request for " + pathInfo + " (token of " + claims.getIssuer() + ")");
        httpResp.addHeader("Access-Control-Expose-Headers", HEADER_AUTHENTICATED);
        httpResp.setHeader(HEADER_AUTHENTICATED, "false");
        try {
            AuthenticationUtil.runAs(() -> {
                chain.doFilter(httpReq, httpResp);
                return null;
            }, CCConstants.PROXY_USER);
        } catch (RuntimeException e) {
            // runAs wraps checked exceptions of the work
            if (e.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            if (e.getCause() instanceof ServletException servletException) {
                throw servletException;
            }
            throw e;
        }
        return true;
    }

    public static boolean isSelfValidatedBearerEndpoint(String pathInfo) {
        return pathInfo != null && SELF_VALIDATED_BEARER_ENDPOINTS.stream().anyMatch(pathInfo::startsWith);
    }

    /**
     * Rejects a request that carried a bearer token which could not be turned into a valid session.
     * <p>
     * Uses setStatus instead of sendError so that the response is not replaced by the error page of
     * the webapp, matching how the rest of this filter answers.
     */
    private static void rejectBearerToken(HttpServletResponse httpResp, String message) throws IOException {
        httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        httpResp.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"");
        httpResp.getWriter().print(message);
        httpResp.flushBuffer();
    }

    public static Map<String, String> httpBasicAuth(HttpServletRequest httpReq, String authHdr) {
        // auto-skip 2fa if the request port was from internal (non-exposed) network for script access
        return httpBasicAuth(httpReq, authHdr, String.valueOf(httpReq.getLocalPort()).equals(ApplicationInfoList.getHomeRepository().getPort()));
    }

    public static Map<String, String> httpBasicAuth(HttpServletRequest httpReq, String authHdr, boolean ignore2FA) {
        Map<String, String> validatedAuth = null;
        AuthenticationToolAPI authTool = AuthenticationToolAPI.getInstance();

        // Basic authentication details present

        String basicAuth = new String(java.util.Base64.getDecoder().decode(authHdr.substring(6)), StandardCharsets.ISO_8859_1);

        // Split the username and password

        String username = null;
        String password = null;

        int pos = basicAuth.indexOf(":");
        if (pos != -1) {
            username = basicAuth.substring(0, pos);
            password = basicAuth.substring(pos + 1);
        } else {
            username = basicAuth;
            password = "";
        }

        try {
            // Authenticate the user first to validate the password
            validatedAuth = authTool.createNewSession(username, password);

            // Then check 2FA — password was already confirmed above
            if (validatedAuth != null && !ignore2FA) {
                AuthorityService authorityService = AuthorityServiceFactory.getInstance().getLocalService();
                if (authorityService.is2FaActive(username)) {
                    httpReq.setAttribute(CCConstants.AUTH_ERROR_STATUS, CCConstants.AUTH_ERROR_STATUS_2FA);
                    // Store username so the second request can complete auth with just the 2FA code
                    httpReq.getSession(true).setAttribute(CCConstants.SESSION_2FA_PENDING_USERNAME,
                            validatedAuth.get(CCConstants.AUTH_USERNAME));
                    Logger.getLogger(ApiAuthenticationFilter.class).debug("challenging 2fa for " + username);
                    return null;
                }
            }
        } catch (Exception ex) {
            Logger.getLogger(ApiAuthenticationFilter.class).error(ex.getMessage(), ex);
        }
        return validatedAuth;
    }

    @Override
    public void init(FilterConfig arg0) throws ServletException {

        ApplicationContext eduApplicationContext =
                org.edu_sharing.spring.ApplicationContextFactory.getApplicationContext();

        tokenService = (TokenService) eduApplicationContext.getBean("oauthTokenService");
        try {
            oAuth2TokenService = eduApplicationContext.getBean(OAuth2TokenService.class);
        }catch (NoSuchBeanDefinitionException e){
            logger.info("Oauth2TokenService not found");
        }
        try {
            delegatedAccessAuthenticator = eduApplicationContext.getBean(DelegatedAccessAuthenticator.class);
        }catch (NoSuchBeanDefinitionException e){
            logger.info("DelegatedAccessAuthenticator not found");
        }

    }

}
