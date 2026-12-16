package org.edu_sharing.service.scope;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.cmr.repository.NodeRef;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.alfresco.service.config.model.Context;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.tools.mailtemplates.MailTemplate;
import org.edu_sharing.repository.server.tools.security.HomeRepositorySigner;
import org.edu_sharing.repository.tools.URLHelper;
import org.edu_sharing.service.InsufficientPermissionException;
import org.edu_sharing.service.authority.AuthorityService;
import org.edu_sharing.service.config.ConfigServiceFactory;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Invitation of users into a scope by mail ("Mitglieder &amp; Einladen", see scopes concept §11).
 * <p>
 * The link carries a JWT ({@code typ} {@value #TYP}) signed with the key of this repository: {@code iss} = app id of this repository,
 * {@code sub} = invited mail address, {@code scope} = authority name of the scope group, {@code iat}, {@code exp} (after
 * {@code repository.scopes.invite.validity}) and {@code jti}. Whoever opens the link logs in or registers and is then added to the scope group
 * ({@link #join(String)}); the signup settings and the password of the organization are not used or changed.
 */
@Slf4j
@Service
@ScopesFeature
@RequiredArgsConstructor
public class ScopeInviteService {

    public static final String TYP = "edu-scope-invite+jwt";
    static final String CLAIM_SCOPE = "scope";
    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);
    static final Duration DEFAULT_VALIDITY = Duration.ofDays(7);
    static final int MAX_RECEIVERS = 100;
    static final String MAIL_TEMPLATE = "scopeInvite";
    /** route of the frontend that redeems an invitation */
    static final String JOIN_PATH = "join";
    private static final Set<JWSAlgorithm> ALLOWED_ALGORITHMS = Set.of(JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512);
    private static final Pattern MAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final org.alfresco.service.cmr.security.AuthorityService alfAuthorityService;
    private final AuthorityService authorityService;
    private final ScopeDefinitionService definitionService;
    private final HomeRepositorySigner signer;
    private final ScopesSettings scopesSettings;
    private final RetryingTransactionHelper retryingTransactionHelper;

    @Schema(name = "ScopeInvitation")
    public record Invitation(String email, String link) {
    }

    @Schema(name = "ScopeInviteResult")
    public record InviteResult(List<Invitation> invitations, Date validUntil) {
    }

    @Schema(name = "ScopeJoinStatus")
    public enum JoinStatus {
        /** added to the scope group */
        JOINED,
        /** was a member already, nothing changed */
        ALREADY_MEMBER
    }

    @Schema(name = "ScopeJoinResult")
    public record JoinResult(String scopeId, String displayName, JoinStatus status) {
    }

    /** the invitation link is not valid (signature, expired, unknown scope): the message is shown to the user */
    public static class InvalidInvitationException extends IllegalArgumentException {
        public InvalidInvitationException(String message) {
            super(message);
        }
    }

    /**
     * Sends an invitation link to each mail address. Org admins of the scope group only.
     *
     * @return the links (also for copying them by hand) and until when they are valid
     */
    public InviteResult invite(String scopeId, List<String> emails) {
        ScopeDefinition definition = definitionService.getDefinition(scopeId)
                .orElseThrow(() -> new ScopeNotFoundException("unknown scope " + scopeId));
        if (!authorityService.hasAdminAccessToGroup(scopeId)) {
            throw new InsufficientPermissionException("only org admins of the scope group can invite users");
        }
        List<String> receivers = normalizeMails(emails);
        Instant issued = Instant.now();
        Instant expires = issued.plus(validity());
        String base = joinBaseUrl(scopeId);
        String inviter = currentUserName();
        String validUntil = DateFormat.getDateInstance(DateFormat.LONG, Locale.GERMANY).format(Date.from(expires));
        List<Invitation> invitations = new ArrayList<>();
        for (String email : receivers) {
            String link = base + "?token=" + URLEncoder.encode(createToken(scopeId, email, issued, expires), StandardCharsets.UTF_8);
            Map<String, String> replace = new HashMap<>();
            replace.put("scope", definition.getDisplayName());
            replace.put("link", link);
            replace.put("inviter", inviter);
            replace.put("validUntil", validUntil);
            try {
                MailTemplate.sendMail(email, MAIL_TEMPLATE, replace);
            } catch (Exception e) {
                log.warn("could not send the invitation into {}: {}", scopeId, e.getMessage());
                throw new IllegalStateException("could not send the invitation mail", e);
            }
            invitations.add(new Invitation(email, link));
        }
        log.info("{} invited {} users into {}", AuthenticationUtil.getFullyAuthenticatedUser(), invitations.size(), scopeId);
        return new InviteResult(invitations, Date.from(expires));
    }

    /**
     * Redeems an invitation: adds the current user to the scope group of the token. Requires a logged in user (no guest).
     */
    public JoinResult join(String token) {
        String user = AuthenticationUtil.getFullyAuthenticatedUser();
        if (StringUtils.isBlank(user) || authorityService.isGuest()) {
            throw new InsufficientPermissionException("log in to accept an invitation");
        }
        String scopeId = verify(token);
        ScopeDefinition definition = definitionService.getDefinition(scopeId)
                .orElseThrow(() -> new InvalidInvitationException("the scope of the invitation does not exist anymore"));
        boolean member = AuthenticationUtil.runAsSystem(() -> alfAuthorityService.getAuthoritiesForUser(user).contains(scopeId));
        if (member) {
            return new JoinResult(scopeId, definition.getDisplayName(), JoinStatus.ALREADY_MEMBER);
        }
        AuthenticationUtil.runAsSystem(() -> retryingTransactionHelper.doInTransaction(() -> {
            alfAuthorityService.addAuthority(scopeId, user);
            return null;
        }));
        log.info("{} joined {} by invitation", user, scopeId);
        return new JoinResult(scopeId, definition.getDisplayName(), JoinStatus.JOINED);
    }

    String createToken(String scopeId, String email, Instant issued, Instant expires) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", signer.appId());
        claims.put("sub", email);
        claims.put(CLAIM_SCOPE, scopeId);
        claims.put("iat", issued.getEpochSecond());
        claims.put("exp", expires.getEpochSecond());
        claims.put("jti", UUID.randomUUID().toString());
        return signer.signJws(TYP, claims);
    }

    /**
     * @return the scope group of a valid invitation
     * @throws InvalidInvitationException if the token is no valid invitation of this repository
     */
    String verify(String token) {
        SignedJWT jwt;
        JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(StringUtils.trimToEmpty(token));
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new InvalidInvitationException("the invitation is no JWT");
        }
        if (!new JOSEObjectType(TYP).equals(jwt.getHeader().getType())) {
            throw new InvalidInvitationException("typ is not " + TYP);
        }
        if (!ALLOWED_ALGORITHMS.contains(jwt.getHeader().getAlgorithm())) {
            throw new InvalidInvitationException("the algorithm " + jwt.getHeader().getAlgorithm() + " is not accepted");
        }
        try {
            if (!StringUtils.equals(signer.jwkThumbprint(), jwt.getHeader().getKeyID())
                    || !jwt.verify(new RSASSAVerifier(signer.publicKey()))) {
                throw new InvalidInvitationException("the signature of the invitation is not valid");
            }
        } catch (JOSEException | HomeRepositorySigner.SigningFailedException e) {
            throw new InvalidInvitationException("the signature of the invitation cannot be verified");
        }
        if (!StringUtils.equals(signer.appId(), claims.getIssuer())) {
            throw new InvalidInvitationException("the invitation is not from this repository");
        }
        if (claims.getExpirationTime() == null
                || claims.getExpirationTime().toInstant().plus(CLOCK_SKEW).isBefore(Instant.now())) {
            throw new InvalidInvitationException("the invitation is expired");
        }
        Object scopeId = claims.getClaim(CLAIM_SCOPE);
        if (!(scopeId instanceof String scope) || StringUtils.isBlank(scope)) {
            throw new InvalidInvitationException("the invitation names no scope");
        }
        return scope;
    }

    Duration validity() {
        Duration validity = Optional.ofNullable(scopesSettings.getInvite()).map(ScopesSettings.Invite::getValidity).orElse(null);
        return validity == null || validity.isNegative() || validity.isZero() ? DEFAULT_VALIDITY : validity;
    }

    static List<String> normalizeMails(List<String> emails) {
        List<String> receivers = Optional.ofNullable(emails).orElse(List.of()).stream()
                .map(StringUtils::trimToNull)
                .filter(Objects::nonNull)
                .map(e -> e.toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        if (receivers.isEmpty()) {
            throw new IllegalArgumentException("no mail address given");
        }
        if (receivers.size() > MAX_RECEIVERS) {
            throw new IllegalArgumentException("at most " + MAX_RECEIVERS + " mail addresses at once");
        }
        List<String> invalid = receivers.stream().filter(e -> !MAIL.matcher(e).matches()).toList();
        if (!invalid.isEmpty()) {
            throw new IllegalArgumentException("invalid mail addresses: " + String.join(", ", invalid));
        }
        return receivers;
    }

    /**
     * the join page of the frontend; host is the first domain of a context that points to the scope, so that the user lands in the portal of
     * the scope
     */
    String joinBaseUrl(String scopeId) {
        String base = URLHelper.getNgComponentsUrl() + JOIN_PATH;
        String domain = contextDomain(scopeId);
        if (domain == null) {
            return base;
        }
        try {
            URI uri = new URI(base);
            return new URI(uri.getScheme(), null, domain, uri.getPort(), uri.getPath(), null, null).toString();
        } catch (URISyntaxException e) {
            log.warn("could not map the invitation link of {} to the domain {}: {}", scopeId, domain, e.getMessage());
            return base;
        }
    }

    String contextDomain(String scopeId) {
        try {
            for (Context context : ConfigServiceFactory.getConfigService().getAvailableContext(true)) {
                if (context == null || context.domain == null || context.domain.length == 0) {
                    continue;
                }
                if (scopeId.equals(ScopeContextResolverImpl.contextScopeGroup(context.id))) {
                    return Arrays.stream(context.domain).map(StringUtils::trimToNull).filter(Objects::nonNull)
                            .map(d -> d.toLowerCase(Locale.ROOT)).findFirst().orElse(null);
                }
            }
        } catch (Exception e) {
            log.warn("could not read the contexts for the invitation link of {}: {}", scopeId, e.getMessage());
        }
        return null;
    }

    private String currentUserName() {
        String user = AuthenticationUtil.getFullyAuthenticatedUser();
        return AuthenticationUtil.runAsSystem(() -> {
            NodeRef person = authorityService.getAuthorityNodeRef(user);
            if (person == null) {
                return user;
            }
            String name = StringUtils.trimToEmpty(
                    StringUtils.defaultString(NodeServiceHelper.getProperty(person, CCConstants.CM_PROP_PERSON_FIRSTNAME)) + " "
                            + StringUtils.defaultString(NodeServiceHelper.getProperty(person, CCConstants.CM_PROP_PERSON_LASTNAME)));
            return name.isEmpty() ? user : name;
        });
    }
}
