# F-001 Resource audience binding of OAuth2 access tokens
Status: accepted · Origin: an OAuth2 client of this repository (for example an MCP server acting for an AI assistant) must get access tokens that are bound to the resource server they are meant for (RFC 8707), and the REST API must not accept a token that was issued for another resource server. Today the audience of an own token is the client id and the REST API accepts any token whose audience contains a registered client, so a token handed to a third-party resource server could be replayed at the REST API. · Owner: Repository maintainers

## Story
As a repository operator I want to register for a client the resource servers it may request tokens for, so that a token issued for such a resource server is useless at the REST API of the repository.
As a developer of a resource server I want to request a token with the `resource` parameter and get an access token whose `aud` is my resource server, so that I can verify that the token was meant for me.
As an existing client I want my flows to keep working unchanged as long as the operator does not configure `resources` for me.

## Acceptance criteria
Client configuration
- AC-1 A static client with `resources` (list of absolute `https` or `http` URLs without fragment) is registered; the list is available to the authorization server as client setting.
- AC-2 A client whose `resources` contains an entry that is not an absolute `http(s)` URL, or that has a fragment, is rejected when its configuration is mapped (`IllegalArgumentException`), like any other misconfigured client; the other clients are not affected.
- AC-3 A client without `resources` (or with an empty list) has no resource setting.
- AC-26 A client with `resources` that is connector-like (`private_key_jwt` and the token exchange grant, see `RegisteredClientMapper.isConnector`) is rejected when its configuration is mapped (`IllegalArgumentException`); the other clients are not affected.
- AC-27 A client whose `resources` contains the REST audience `<base-url>/edu-sharing/rest` (`<base-url>` is the public base URL of the home repository: client protocol, domain and client port, so `<base-url>/edu-sharing` is `ApplicationInfo.getClientBaseUrl()`, not the internal host and port of `ApplicationInfo.getBaseUrl()`; exact string comparison) is rejected when its configuration is mapped (`IllegalArgumentException`), so that no client gets a token for the REST API without the token exchange of the separate token exchange spec.

Authorization request (RFC 8707)
The errors of AC-5 to AC-7 and AC-24 are delivered following Spring's rule for request errors: a redirect to the validated redirect uri with `error=invalid_target` when the redirect uri is valid, otherwise an error response without redirect. The `resource` value is compared with the entries of `resources` as an exact string, without normalisation.
- AC-4 `GET /oauth2server/authorize` of a client with `resources` and `resource` equal (exact string) to one entry of the list is accepted like today (login, consent, code); the resource is kept with the authorization.
- AC-5 `GET /oauth2server/authorize` of a client with `resources` and without `resource` is answered with the error `invalid_target`.
- AC-6 `GET /oauth2server/authorize` of a client with `resources` and a `resource` that is not an entry of the list (exact string comparison) is answered with the error `invalid_target`.
- AC-7 `GET /oauth2server/authorize` of a client without `resources` and with a `resource` is answered with the error `invalid_target`.
- AC-8 `GET /oauth2server/authorize` of a client without `resources` and without `resource` is validated exactly as before this feature (redirect uri, patterns, scopes, `openid` rejection).
- AC-24 `GET /oauth2server/authorize` with more than one `resource` parameter is answered with the error `invalid_target`.

Token endpoint
- AC-9 `POST /oauth2server/token` with `grant_type=authorization_code` and no `resource` issues an access token for the resource granted in the authorization request.
- AC-10 `POST /oauth2server/token` with `grant_type=authorization_code` and a `resource` equal to the granted one is accepted.
- AC-11 `POST /oauth2server/token` with `grant_type=authorization_code` and a `resource` that is not equal to the granted one, or with a `resource` for an authorization that has none, is answered with 400 and `error=invalid_target`.
- AC-12 `POST /oauth2server/token` with `grant_type=refresh_token` and no `resource` or a `resource` equal to the granted one issues an access token for the granted resource.
- AC-13 `POST /oauth2server/token` with `grant_type=refresh_token` and a `resource` that is not equal to the granted one, or with a `resource` for an authorization that has none, is answered with 400 and `error=invalid_target`.
- AC-25 `POST /oauth2server/token` with `grant_type=authorization_code` or `grant_type=refresh_token` and more than one `resource` parameter is answered with 400 and `error=invalid_target`.

Access token audience
- AC-14 The access token issued for an authorization with a granted resource has `aud` = that resource only (a single value, not the client id).
- AC-15 An access token issued by a refresh carries the same `aud` as in AC-14.
- AC-16 The access token issued for an authorization without a granted resource keeps the `aud` Spring sets today (the client id).
- AC-17 The one token customizer sets `aud` as in AC-14 and in the same token still sets `node` and `actions` for a delegated authorization (behaviour of the connector flow unchanged).

REST API
- AC-18 A request to the REST API with an own bearer token whose `aud` contains `<base-url>/edu-sharing/rest` (`<base-url>` is the public base URL of the home repository, as in AC-27) is authenticated as the user of the token.
- AC-19 A request to the REST API with an own bearer token whose `aud` is the client id of a static client without `resources` is authenticated as the user of the token (legacy).
- AC-20 A request to the REST API with an own bearer token whose `aud` is a resource of a client with `resources` is answered with 401.
- AC-21 A request to the REST API with an own bearer token whose `aud` is the client id of a static client with `resources` is answered with 401.
- AC-22 The audience check of AC-18 to AC-21 applies in the same way to the DPoP-bound access tokens of the connector flow.

Connector
- AC-23 The access token of a connector client (`private_key_jwt`, token exchange) is still issued with `aud` = its client id (AC-16) and is still accepted by the REST API (AC-19).

## Open points
- Spring Authorization Server 7.0.0 has no constant for `invalid_target` in `OAuth2ErrorCodes`; the literal is used. Whether the stock code request provider keeps the unknown `resource` parameter in the stored authorization request (needed for AC-9, AC-12 and for the consent step) has to be verified in the implementation.
- A `resource` parameter in the token exchange of the connector (RFC 8693 `resource`): the connector client has no `resources`, so by AC-7 logic it would be refused; whether the exchange grant evaluates `resource` at all is not decided here and belongs to the token exchange spec.
- The REST audience is derived from the home repository base URL (not from the request host); behind a proxy with several host aliases the value in the token and the one the REST API expects must be the same. Whether `aud` may also contain more than one value (REST audience plus a resource) is not needed and not allowed here.
- A token whose `aud` matches a client registered by another source than the static configuration (for example client metadata documents in a later spec) is not accepted at the REST API; AC-19 names static clients only.

## Non-goals
- Token exchange for resource servers (separate spec F-002).
- Several resources per authorization (several `resource` parameters, RFC 8707): not supported here (AC-24, AC-25); can be added later as a compatible extension.
- Discovery of the authorization server at the host root (F-003).
- Client ID Metadata Documents (F-005).
- Session handling of bearer calls at the REST API (F-004).
- Scope checks at the resource server; changes to the user consent page.

## Contracts
- Configuration: `security.authentication.oauth2.clients[].resources` in `config/defaults/src/main/resources/edu-sharing.reference.conf` (new optional field of a client, list of absolute URLs, default empty; to be documented in the client examples of that file). Set from the environment as part of the JSON object of `REPOSITORY_SERVICE_OAUTH2_CLIENT_<NAME>` (see `.env.sample` of the deployment and the SDK archetype) and from the Helm value `config.oauth2.clients.<key>.resources`; no new variable or value, only an additional JSON key.
- Authorization endpoint `GET {base-url}/edu-sharing/oauth2server/authorize`: new request parameter `resource` (RFC 8707, at most one), new error `invalid_target`.
- Token endpoint `POST {base-url}/edu-sharing/oauth2server/token`: new optional request parameter `resource` for `authorization_code` and `refresh_token` (omitted or exactly the granted one, at most one), new error `invalid_target` (HTTP 400).
- Access token: `aud` = the granted resource when the client has `resources`; unchanged (client id) otherwise.
- REST API (`{base-url}/edu-sharing/rest/**`): own bearer and DPoP tokens are accepted only for `aud` = `{base-url}/edu-sharing/rest` or the client id of a static client without `resources`; others are answered with 401. Tokens of trusted external issuers are not affected.
- Server metadata (`/oauth2server/.well-known/oauth-authorization-server` of Spring): unchanged.

## Traceability
Existing tests that stay unchanged and keep guarding the legacy behaviour: `OAuth2TokenServiceTest` (`acceptsAnOwnTokenOfATrustedHostAndAKnownClient`, `rejectsAnUnknownAudience`, `rejectsATokenWithoutAudience`), `RedirectUriPatternValidatorTest`, `DelegatedAccessAuthenticatorTest`. Shell tests do not count for the CI check; `Backend/services/core/src/test/resources/oauth-pkce-test.sh` is extended with an optional `RESOURCE` parameter as manual end-to-end check of AC-4 to AC-15 and is not listed below. Tests of the token endpoint checks (AC-9 to AC-13, AC-25) are in the new class `ResourceTokenRequestValidatorTest`. Test classes are under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/`.

| AC | Test |
|---|---|
| AC-1 | `RegisteredClientMapperTest`: `F-001 AC-1 stores the resources of a client as client setting` |
| AC-2 | `RegisteredClientMapperTest`: `F-001 AC-2 rejects a resource that is not an absolute http(s) url without fragment` |
| AC-3 | `RegisteredClientMapperTest`: `F-001 AC-3 sets no resource setting for a client without resources` |
| AC-4 | `RedirectUriPatternValidatorTest`: `F-001 AC-4 accepts a resource that is listed for the client`<br>`RedirectUriPatternValidatorTest`: `F-001 AC-4 keeps the resource with the stored authorization request` |
| AC-5 | `RedirectUriPatternValidatorTest`: `F-001 AC-5 rejects a missing resource with invalid_target for a client with resources` |
| AC-6 | `RedirectUriPatternValidatorTest`: `F-001 AC-6 rejects an unlisted resource with invalid_target` |
| AC-7 | `RedirectUriPatternValidatorTest`: `F-001 AC-7 rejects a resource with invalid_target for a client without resources` |
| AC-8 | `RedirectUriPatternValidatorTest`: `F-001 AC-8 validates a client without resources and without resource as before` |
| AC-9 | `ResourceTokenRequestValidatorTest`: `F-001 AC-9 code exchange without resource keeps the granted resource` |
| AC-10 | `ResourceTokenRequestValidatorTest`: `F-001 AC-10 code exchange with the granted resource is accepted`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-10 the provider chain issues for the granted resource, without resource, and answers an unknown code itself` |
| AC-11 | `ResourceTokenRequestValidatorTest`: `F-001 AC-11 code exchange with another resource is invalid_target`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-11 leaves an unknown code to the provider that issues the token`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-11 the provider chain refuses another resource and does not issue a token`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-11 wraps exactly the providers of the code exchange and the refresh` |
| AC-12 | `ResourceTokenRequestValidatorTest`: `F-001 AC-12 refresh without or with the granted resource keeps the granted resource` |
| AC-13 | `ResourceTokenRequestValidatorTest`: `F-001 AC-13 refresh with another resource is invalid_target`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-13 the provider chain refuses another resource and does not issue a token` |
| AC-14 | `ResourceAudienceTokenCustomizerTest`: `F-001 AC-14 sets aud to the granted resource only` |
| AC-15 | `ResourceAudienceTokenCustomizerTest`: `F-001 AC-15 sets the same aud on a refreshed access token` |
| AC-16 | `ResourceAudienceTokenCustomizerTest`: `F-001 AC-16 leaves aud untouched without a granted resource` |
| AC-17 | `ResourceAudienceTokenCustomizerTest`: `F-001 AC-17 sets aud and keeps node and actions of a delegated authorization` |
| AC-18 | `OAuth2TokenServiceTest`: `F-001 AC-18 accepts a token with the rest audience`<br>`ResourceBindingTest`: `F-001 AC-18 the rest audience is built from the client base url, not from host and port`<br>`ResourceBindingTest`: `F-001 AC-18 the rest audience contains a non-default client port`<br>`ResourceBindingTest`: `F-001 AC-18 there is no rest audience without a home repository` |
| AC-19 | `OAuth2TokenServiceTest`: `F-001 AC-19 accepts a token with the client id of a client without resources` |
| AC-20 | `OAuth2TokenServiceTest`: `F-001 AC-20 rejects a token with the resource of a client with resources` |
| AC-21 | `OAuth2TokenServiceTest`: `F-001 AC-21 rejects a token with the client id of a client with resources` |
| AC-22 | `OAuth2TokenServiceTest`: `F-001 AC-22 applies the audience check to the token of a DPoP request` (via `DelegatedAccessAuthenticator`) |
| AC-23 | `ResourceAudienceTokenCustomizerTest`: `F-001 AC-23 keeps the client id as aud for a connector token`<br>`OAuth2TokenServiceTest`: `F-001 AC-23 accepts the token of a connector client` |
| AC-24 | `RedirectUriPatternValidatorTest`: `F-001 AC-24 rejects several resource parameters with invalid_target` |
| AC-25 | `ResourceTokenRequestValidatorTest`: `F-001 AC-25 several resource parameters at the token endpoint are invalid_target`<br>`ResourceTokenRequestValidatorTest`: `F-001 AC-25 the provider chain refuses several resource parameters and does not issue a token` |
| AC-26 | `RegisteredClientMapperTest`: `F-001 AC-26 rejects resources on a connector-like client` |
| AC-27 | `RegisteredClientMapperTest`: `F-001 AC-27 rejects the rest audience as resource` |
