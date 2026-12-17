package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.text.ParseException;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The decoder for the {@code private_key_jwt} assertion of a client of a Client ID Metadata Document (F-005 AC-44): it verifies against the keys
 * the safe fetcher got with the document ({@code jwks}, or {@code jwks_uri} fetched with the document), which the mapper put into the client,
 * and never fetches anything itself. Spring's decoder factory would fetch a {@code jwkSetUrl} without the protections of the fetcher, and it
 * accepts one algorithm only; here every asymmetric signature algorithm of RSA, EC and EdDSA keys is accepted, a shared secret ({@code HS*}) never
 * (F-005 AC-45).
 * <p>
 * The validation of the claims is the one of the caller (Spring's {@code iss}, {@code sub}, {@code aud}, {@code exp} rules and the single use
 * of the {@code jti}). The decoder is built per call: the keys can change with every fetch of the document.
 */
public final class ClientIdMetadataClientAssertionDecoderFactory implements JwtDecoderFactory<RegisteredClient> {

    private static final Set<JWSAlgorithm> ALLOWED = new java.util.HashSet<>();

    static {
        ALLOWED.addAll(JWSAlgorithm.Family.RSA);
        ALLOWED.addAll(JWSAlgorithm.Family.EC);
        ALLOWED.addAll(JWSAlgorithm.Family.ED);
    }

    private final Function<RegisteredClient, OAuth2TokenValidator<Jwt>> validatorFactory;

    public ClientIdMetadataClientAssertionDecoderFactory(Function<RegisteredClient, OAuth2TokenValidator<Jwt>> validatorFactory) {
        this.validatorFactory = validatorFactory;
    }

    @Override
    public JwtDecoder createDecoder(RegisteredClient client) {
        String json = client.getClientSettings().getSetting(ClientIdMetadataRegisteredClientMapper.SETTING_JWKS);
        if (json == null) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "Failed to find a Signature Verifier for Client: '" + client.getId() + "'. The client document has no keys.", null));
        }
        JWKSet keys;
        try {
            keys = JWKSet.parse(json);
        } catch (ParseException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "Failed to find a Signature Verifier for Client: '" + client.getId() + "'. The keys of the client are unreadable.", null));
        }
        ImmutableJWKSet<SecurityContext> source = new ImmutableJWKSet<>(keys);
        JWSKeySelector<SecurityContext> selector = (header, context) -> ALLOWED.contains(header.getAlgorithm())
                ? new JWSVerificationKeySelector<>(header.getAlgorithm(), source).selectJWSKeys(header, context)
                : List.of();
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(selector);
        // the claims are validated by the Spring validators below, like Spring's own decoders do
        processor.setJWTClaimsSetVerifier((claims, context) -> {
        });
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(validatorFactory.apply(client));
        return decoder;
    }
}
