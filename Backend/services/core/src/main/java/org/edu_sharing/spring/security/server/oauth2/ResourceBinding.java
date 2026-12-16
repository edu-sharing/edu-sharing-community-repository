package org.edu_sharing.spring.security.server.oauth2;

import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

import java.util.Collections;
import java.util.List;

/**
 * The shared vocabulary of the resource binding of access tokens (RFC 8707, F-001): the {@code resources} a client may request tokens for, the
 * resource granted with an authorization, and the audience of the REST API.
 */
public final class ResourceBinding {

    /** Request parameter of RFC 8707, at the authorization endpoint and at the token endpoint. */
    public static final String PARAMETER = "resource";

    /** Error code of RFC 8707; Spring Authorization Server 7.0.0 has no constant for it. */
    public static final String INVALID_TARGET = "invalid_target";

    /** Error uri of {@link #INVALID_TARGET}. */
    public static final String INVALID_TARGET_URI = "https://datatracker.ietf.org/doc/html/rfc8707#section-2";

    /**
     * Key of the resources a client may request tokens for in its {@link ClientSettings}. They live on the client, like the redirect uri patterns,
     * so that they are replaced together with the client when the client repository is rebuilt on a config refresh.
     */
    public static final String SETTING_RESOURCES = "settings.client.edu-sharing.resources";

    /**
     * Key of the resources whose access tokens a client may exchange for a token of the REST API (F-002), in its {@link ClientSettings}.
     */
    public static final String SETTING_EXCHANGE_FROM = "settings.client.edu-sharing.exchange-from";

    /** Path of the REST API below the public base url of the home repository (which already ends with the web application name). */
    static final String REST_PATH = "/rest";

    private ResourceBinding() {
    }

    /**
     * The audience of the REST API: {@code <base-url>/edu-sharing/rest}, where {@code <base-url>/edu-sharing} is the public client base url of the
     * home repository ({@link ApplicationInfo#getClientBaseUrl()}: client protocol, domain and client port; not the internal host and port, and not
     * the host of a request). This is the only place that derives it.
     *
     * @return null if the home repository is not known
     */
    public static String restAudience(ApplicationInfo home) {
        String baseUrl = home == null ? null : home.getClientBaseUrl();
        return StringUtils.isBlank(baseUrl) ? null : baseUrl + REST_PATH;
    }

    /** The resources configured for the client, empty if it has none. */
    public static List<String> resources(RegisteredClient client) {
        ClientSettings settings = client == null ? null : client.getClientSettings();
        List<String> resources = settings == null ? null : settings.getSetting(SETTING_RESOURCES);
        return resources == null ? Collections.emptyList() : resources;
    }

    /** The resources whose access tokens the client may exchange for a token of the REST API, empty if it has none. */
    public static List<String> exchangeFrom(RegisteredClient client) {
        ClientSettings settings = client == null ? null : client.getClientSettings();
        List<String> exchangeFrom = settings == null ? null : settings.getSetting(SETTING_EXCHANGE_FROM);
        return exchangeFrom == null ? Collections.emptyList() : exchangeFrom;
    }

    /**
     * The resource granted with the authorization: the {@code resource} of its authorization request.
     *
     * @return null if the authorization carries none
     */
    public static String grantedResource(OAuth2Authorization authorization) {
        if (authorization == null) {
            return null;
        }
        OAuth2AuthorizationRequest request = authorization.getAttribute(OAuth2AuthorizationRequest.class.getName());
        if (request != null && request.getAdditionalParameters().get(PARAMETER) instanceof String resource && !resource.isBlank()) {
            return resource;
        }
        return null;
    }
}
