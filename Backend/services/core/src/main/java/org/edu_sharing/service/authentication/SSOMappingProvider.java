package org.edu_sharing.service.authentication;

import com.drew.lang.annotations.NotNull;
import com.typesafe.config.ConfigFactory;
import lombok.RequiredArgsConstructor;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.service.authentication.authByApp.config.AuthByAppConfigProvider;
import org.edu_sharing.service.authentication.sso.config.ExternalConfigProvider;
import org.edu_sharing.service.authentication.sso.mapping.Mapping;
import org.edu_sharing.service.authentication.sso.mapping.MappingBeanFactory;
import org.edu_sharing.service.lti13.sso.config.LTIConfigProvider;
import org.edu_sharing.spring.security.oauth2.config.OAuth2ClientProperties;
import org.edu_sharing.spring.security.oauth2.config.OAuth2ConfigProvider;
import org.edu_sharing.spring.security.saml2.config.Saml2ConfigProvider;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@RequiredArgsConstructor
public class SSOMappingProvider {

    private final OAuth2ConfigProvider oAuth2ConfigProvider;
    private final Saml2ConfigProvider saml2ConfigProvider;
    private final LTIConfigProvider ltiConfigProvider;
    private final ExternalConfigProvider externalConfigProvider;
    private final AuthByAppConfigProvider authByAppConfigProvider;
    private final LightbendConfigLoader configLoader;


    @NotNull
    public Mapping getMapping(Map<String, String> ssoAttributes) {
        String ssoType = ssoAttributes.get(SSOAuthorityMapper.PARAM_SSO_TYPE);
        if (ssoType == null) {
            // no sso attributes, e.g. a local login: no attribute mapping, but the security.sso.settings defaults
            return getDefaultMapping();
        }
        Mapping mapping = switch (ssoType) {
            case SSOAuthorityMapper.SSO_TYPE_OAUTH -> getOAuthMapping(ssoAttributes);
            case SSOAuthorityMapper.SSO_TYPE_SAML2 -> getSAMLMapping();
            case SSOAuthorityMapper.SSO_TYPE_LTI -> getLtiMapping();
            case SSOAuthorityMapper.SSO_TYPE_EXTERNAL -> getExternalMapping();
            case SSOAuthorityMapper.SSO_TYPE_AuthByApp -> getAuthByAppMapping();
            default ->
                    throw new IllegalStateException("Unexpected value: " + ssoType);
        };

        if (mapping == null) {
            // e.g. oauth registration without mapping: no attribute mapping, but the security.sso.settings defaults
            return getDefaultMapping();
        }

        return mapping;
    }

    private Mapping getDefaultMapping() {
        return MappingBeanFactory.getMapping(ConfigFactory.empty(), configLoader.getConfig().getConfig(SSOAuthorityMapper.CONFIG_PATH));
    }

    private Mapping getLtiMapping() {
        return ltiConfigProvider.getConfig().getMapping();
    }

    private Mapping getSAMLMapping() {
        return saml2ConfigProvider.getConfig().getMapping();
    }

    private Mapping getExternalMapping() {
        return externalConfigProvider.getConfig().getMapping();
    }
    private Mapping getAuthByAppMapping() {
        return authByAppConfigProvider.getConfig().getMapping();
    }

    private Mapping getOAuthMapping(Map<String, String> ssoAttributes) {
        String regContext = ssoAttributes.get(SSOAuthorityMapper.PARAM_SSO_OAUTH_CONTEXT);
        String regKey = ssoAttributes.get(SSOAuthorityMapper.PARAM_SSO_OAUTH_REG_KEY);
        OAuth2ClientProperties config = oAuth2ConfigProvider.getConfig(regContext);
        return config.getMapping().get(regKey);
    }
}
