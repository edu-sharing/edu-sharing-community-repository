# F-008 Hardening of the authorization server and of bearer tokens for the REST API
Status: accepted · Origin: a review of F-001 to F-005 against the OAuth security best current practice found gaps that let a bearer token for the REST API end up in a long lived container session, let a refresh token of a public client be reused unnoticed or without the key the client registered, hide storage failures behind a success response, and weaken replay protection in a cluster. None of them is reachable with an empty list of client metadata documents alone, but all of them must be closed before an MCP server or a public client goes live. · Owner: Repository maintainers

## Story
As a repository operator I want a token for the REST API to be usable for the request it is sent with only, so that a stolen or leaked token cannot be turned into a session that outlives its expiry, its revocation and the withdrawal of the tool permission.
As a developer of a resource server I want to load the preview and the download URLs that the REST API returns with the same token, without a session.
As a user I want a refresh token of a client that cannot keep a secret to stop working once it was used twice or got too old, so that a copied token does not give lasting access to my account.
As a repository operator I want a client that registered a key to need that key for every token request, and I want a failure to store an authorization to be reported as a failure.
As a repository operator I want a cluster to refuse to start with replay protection that only one node sees, and I want configuration mistakes around resources, client ids and secrets to be found at startup.

## Acceptance criteria
Bearer tokens for the REST audience outside the REST API (completes F-004)
- AC-1 `AuthenticationFilter` and `AuthenticationFilterPreview` decide from the unverified `aud` of the token (as F-004 AC-3) whether it is a token for the REST audience, after the DPoP check (a request with `Authorization: DPoP` ignores `accessToken`) and before the WebDAV redirect for `OPTIONS`/`PROPFIND` and before any other authentication of the request (guest `user`, `ticket`, `sig`, cookie session). The token is taken from the `Authorization: Bearer` header and from the `accessToken` query parameter; it is enough that one of them carries a token for the REST audience.
- AC-2 A token for the REST audience sent in the `Authorization` header to `/preview` or `/eduservlet/download` (path decided as in AC-10, from `getServletPath`) gets a request-local session (`JwtRequestLocalSessionFilter`, as F-004 AC-1, AC-2): the request is answered as the user of the token and no `JSESSIONID` is set.
- AC-3 `GuestFilter` creates no guest session and no guest ticket for a request of AC-2, AC-4, AC-42, AC-43 or AC-53.
- AC-4 A token for the REST audience sent to any other path served by `AuthenticationFilter` or `AuthenticationFilterPreview` (among them `/eduservlet/*` except `/eduservlet/download`, `/components/render/*`, `/node/*`, `/search`, `/index.jsp`, `/schoolcontext.jsp`, `/screenreader/*`, `/classic.html`) is answered with 401 and `WWW-Authenticate: Bearer error="invalid_token"`; the user of the token is not logged in, no ticket is made for them and no session gets their identity.
- AC-5 The `accessToken` parameter is read from the query string only, for every token, and parsed in one place; the first occurrence counts, a form body parameter of that name is ignored.
- AC-6 A token whose `aud` does not contain the REST audience (a legacy token with the client id as `aud`, a token of a trusted issuer with another audience) is handled on these paths as before, except AC-5, AC-8 and AC-43.

Bearer header syntax
- AC-7 The `Authorization` header is parsed for the bearer scheme in one place, used by `JwtRequestLocalSessionFilter`, `ApiAuthenticationFilter`, `GuestFilter`, `AuthenticationFilter` and `AuthenticationFilterPreview` (through `OAuth2TokenService#getAccessToken`): `Bearer` (case-insensitive), one or more spaces (`1*SP`, RFC 9110) and a non-empty token without whitespace.
- AC-8 A header that starts with `bearer` (case-insensitive) and does not have the form of AC-7 (for example `Bearer<token>`, `Bearer\t<token>`, `Bearer ` alone) is answered with 401 and `WWW-Authenticate: Bearer error="invalid_token"` on `/rest/*` (except AC-9), `/graphql` and every path of `AuthenticationFilter` and `AuthenticationFilterPreview`; it never leads to a login into a session and never to a guest session.
- AC-9 The self-validated bearer endpoints (`/rest/ltiplatform/v13/openid-registration`, F-004 AC-6) are parsed by AC-7; a malformed header is passed to the endpoint unchanged (AC-8 does not apply).

REST API
- AC-10 Whether a request goes to `/rest/*` or `/graphql` is decided from the decoded, normalised path of the servlet container (`getServletPath` plus `getPathInfo`; `getPathInfo` is null for `/graphql`), not from the raw request URI: a request that the container maps to the REST or GraphQL servlet (for example `/rest;x=y/...`, `/%72est/...`) gets a request-local session like `/rest/...`.
- AC-11 `ApiAuthenticationFilter` accepts a token for the REST audience only in a request that `JwtRequestLocalSessionFilter` marked as request-local (a request attribute, recognised also through further request wrappers); in any other request such a token is answered with 401 `invalid_token` instead of being logged in into the container session.

Refresh tokens of public clients
- AC-12 For every client of a client metadata document (as in F-005) and every static client with the client authentication method `none`, the SHA-256 hash of every rotated refresh token is stored in a new table `oauth2_rotated_refresh_token` (`hash` primary key, `authorization_id` referencing `oauth2_authorization(id)` with `ON DELETE CASCADE`). The hash is the one of the `refresh_token` parameter of the refresh request, never one derived from the stored authorization. If storing the new tokens fails, the hash is not stored either (one transaction).
- AC-13 Of two concurrent refresh requests with the same refresh token at most one gets tokens; the other is answered with `invalid_grant` and counts as reuse (AC-47); the revocation runs in a new transaction. A primary key conflict on the insert of AC-12 is the reuse signal; it is raised without the database exception as cause and is not retried.
- AC-14 The column `rotated_refresh_token_hash` of `oauth2_authorization` is no longer read or written; a value in it is copied into `oauth2_rotated_refresh_token` at startup if it is not there yet (idempotent, also with several nodes starting at once).
- AC-15 For the clients of AC-12 a refresh token is refused with `invalid_grant` once the time since the authorization (`edu_sharing.authorized_at`, AC-17) exceeds the maximum age: `refreshTokenMaxAge` of a static client if set, otherwise `security.authentication.oauth2.publicClientRefreshTokenMaxAge` (default 30 days).
- AC-16 A configured `security.authentication.oauth2.clientIdMetadataDocuments.refreshTokenMaxAge` is ignored and logged as a warning at startup that names `publicClientRefreshTokenMaxAge`.

Client authentication method bound to the authorization
- AC-17 When an authorization gets its first refresh token (by the authorization code or the device code grant), it gets the attributes `edu_sharing.client_authentication_method` (the method the client authenticated with) and `edu_sharing.authorized_at` (the time of that grant); a refresh keeps both unchanged.
- AC-18 A refresh token request of a client whose authorization carries `private_key_jwt` is refused with `invalid_grant` when the client authenticates with `none`; with `private_key_jwt` it is accepted as before.
- AC-19 An authorization without `edu_sharing.client_authentication_method` (made before this feature) is refused for `none` if the client also allows `private_key_jwt`, accepted otherwise.

Storage failures
- AC-20 When an authorization or an authorization consent cannot be read, stored or removed (database error; reading is not retried, storing and removing are retried once without waiting by an own transaction helper instance, the shared helper of Alfresco is not changed), the storage services throw a dedicated exception that is no `AuthenticationException`, so that no other authentication provider is tried. The failure is logged once by the logger of the storage service, after the last retry, with its cause. An authorization whose client cannot be resolved stays not found (F-005 AC-52 to AC-55) and is no storage failure.
- AC-21 On such a failure the token endpoint answers 500 with a JSON body `error=server_error` and no token.
- AC-22 On such a failure the device authorization endpoint answers 500 with a JSON body `error=server_error`.
- AC-23 On such a failure the revocation endpoint answers 503.
- AC-24 On such a failure the authorization endpoint (also when the consent is stored) answers 500 with the error page of F-005 (no details in the body), without redirect and without code.
- AC-25 On such a failure the device verification endpoint answers 500 with the error page of F-005 (no details in the body).
- AC-26 A token exchange (F-002) whose authorization cannot be stored issues no token (AC-21).

Replay protection
- AC-27 New key `security.authentication.oauth2.replayStore` with `auto` (default), `redis` and `memory`; it is only read when the authorization server is enabled.
- AC-28 `auto` with `conf/redisson.yaml`: the replay store is Redis.
- AC-29 `auto` without `conf/redisson.yaml` while the primary Spring `CacheManager` is not the local `ConcurrentMapCacheManager` of the core (cluster plugin): the repository does not start; the error names the missing file and the key.
- AC-30 `auto` without `conf/redisson.yaml` and with the local cache manager: the replay store is the memory of the node, with the warning as today.
- AC-31 `redis` without `conf/redisson.yaml`: the repository does not start; the error names the missing file.
- AC-32 `memory`: the replay store is the memory of the node, with the warning as today, also with the cluster plugin.

Startup checks and documents
- AC-33 A static client is dropped with an error at startup and on a refresh of the configuration when one of its `resources` or `exchangeFrom` entries is equal to the client id of another static client.
- AC-34 An entry of `clientIdMetadataDocuments` whose `resources` contain the client id of a static client is dropped with an error at startup and on a refresh of the configuration.
- AC-35 The list of special use addresses (F-005 AC-14) also contains `::/96`, `64:ff9b:1::/48`, `3fff::/20` and `5f00::/16`; a client metadata document or `jwks_uri` host that resolves to one of them is not fetched.
- AC-36 Keys read from the `jwks_uri` of a client metadata document are fetched again once they are older than 1 hour, independent of the cache headers; their fetch time is kept in the cache entry.
- AC-37 A client assertion whose `kid` is not among the keys of the client leads to at most one fetch of the `jwks_uri` per client and 60 seconds on a node, whatever the outcome of that fetch, then to a check against the fresh keys; it is refused with `invalid_client` if the key is still unknown. A client assertion without `kid` never triggers a fetch.

Metadata, secrets and PKCE
- AC-38 The authorization server metadata list `none` in `token_endpoint_auth_methods_supported` when a static public client is configured or the list of client metadata documents is not empty; `client_id_metadata_document_supported` stays bound to the non-empty list (F-005 AC-56).
- AC-39 A static client whose secret uses the `{noop}` encoding is logged as a warning at startup (client id, never the secret) and keeps working.
- AC-40 A static client whose secret has no prefix of an encoding known to the delegating password encoder is dropped with an error at startup.
- AC-41 PKCE is required for every static client with `resources`, whatever `requireProofKey` says; the existing rules (public clients, clients with `redirectUriPatterns`) stay.

Added after review (bearer tokens for the REST audience outside the REST API)
- AC-42 A token for the REST audience on `/preview` or `/eduservlet/download` that cannot be verified (signature, `exp`, issuer), or whose user cannot be logged in, is answered with 401 and `WWW-Authenticate: Bearer error="invalid_token"` without the text of an exception; the servlet is not called and there is no redirect.
- AC-43 A token for the REST audience in the `accessToken` query parameter is answered with 401 and `WWW-Authenticate: Bearer error="invalid_token"` on every path of `AuthenticationFilter` and `AuthenticationFilterPreview` (AC-2 applies to the header only); so is a request with a bearer header and an `accessToken` parameter of which at least one carries a token for the REST audience.

Split from earlier ACs
- AC-44 For a request of AC-2 a cookie session sent along is neither read nor changed.
- AC-45 For a request of AC-2 the ticket is ended when the request is done (as F-004 AC-9).
- AC-46 `AuthenticationFilter` and `AuthenticationFilterPreview` accept a token for the REST audience only in a request that `JwtRequestLocalSessionFilter` marked as request-local (AC-11), on every path; otherwise they answer as AC-4.
- AC-47 Presenting any rotated refresh token of an authorization of AC-12 by the client it was issued to revokes the authorization and the authorizations exchanged from it and is answered with `invalid_grant`.
- AC-48 When a refresh is refused by AC-15, the authorization is removed together with its rotated hashes.
- AC-49 The sliding `refreshTokenExpires` of a static client still applies next to AC-15; whichever ends first wins.
- AC-50 If the fetch of AC-36 fails, the keys of the cache entry stay usable as F-005 AC-26, AC-40 and AC-57 say.
- AC-51 Without a cache entry for the keys (for example after a restart of all nodes) the keys are fetched; a failure makes a client assertion fail with `invalid_client`, a request with `none` is not affected.
- AC-52 Keys inline in a client metadata document (`jwks`) follow the lifetime of the document, not AC-36.
- AC-53 A key-bound or restricted token for the REST audience on `/preview` or `/eduservlet/download` is answered with 401 and the `WWW-Authenticate` header of `DelegatedAccessAuthenticator#rejectIfDelegated`, as on `/rest`.
- AC-54 On a storage failure of AC-20 the introspection endpoint answers 503, never `active=false`.
- AC-55 An authorization without `edu_sharing.authorized_at` counts the age of AC-15 from the issue time of its authorization code, if stored; otherwise its refresh is refused.
- AC-56 A save that replaces the refresh token of an authorization of a client of AC-12 without a hash handed over by the refresh guard fails as a storage failure (AC-20) and stores nothing.

## Decisions
- The decision for a token of the REST audience sits with the callers of `OAuth2TokenService#extractUsername` and is taken first (AC-1), not in a filter mapping, so that a new mapping cannot open a gap and an expired REST token cannot fall back to a guest or cookie session. Filters that run before (locale) may still touch the session; that carries no identity of the token.
- `/preview` and `/eduservlet/download` accept a token for the REST audience in the header with a request-local session (AC-2), never in the `accessToken` parameter (AC-43), because a token in a URL ends up in access logs and `Referer` headers and the URLs the REST API returns carry no token; because the REST API returns URLs to them and a resource server such as an MCP server may have to load them; every other servlet refuses such a token (AC-4).
- One maximum age for the refresh tokens of all public clients (AC-15, AC-16), with an override per static client; nothing with the old key is live yet.
- All rotated refresh tokens are remembered (AC-12), not only the last one: otherwise a thief who refreshes twice before the client does stays unnoticed. A concurrent refresh with the same token counts as reuse (AC-13); a client that sends its refresh token twice in parallel loses its authorization.
- Storage failures are retried at most once with an own limit (AC-20), so that a database outage does not block every token request through all retries of the Alfresco transaction helper.
- An authorization older than the maximum age is removed when its refresh is refused (AC-48); authorizations that are never refreshed again stay with their hashes (see open points).
- A commit with an unknown outcome followed by the retry of AC-20 can make the retry see its own hash and report a reuse (AC-13); accepted, the client then has to authorize again.
- The revocation endpoint answers 503 on a storage failure as RFC 7009 section 2.2.1 says; introspection only reads and answers 503 on a read failure (AC-54).
- `replayStore` is a switch (AC-27) because "cluster plugin present" does not mean several nodes; development stacks without Redis set `memory`.
- An old authorization without a stored method is refused only where it matters (AC-19).
- Keys of a `jwks_uri` are fetched again after 1 hour (AC-36), so that a key a client withdraws stops working within that time; when the fetch fails the stale rules of F-005 keep the client working, because an outage of the client's host must not lock it out after 1 hour. AC-37 keeps a key rotation of the client working without waiting, and its own limit keeps an unknown `kid` from triggering a fetch per request.
- The refresh guard hands the hash of the presented refresh token and the client authentication method to the storage service bound to the thread around the call of the refresh provider and clears it in `finally`; Spring only calls `save(authorization)`. Without that hand-over a save of a rotated token fails (AC-56), so that a new provider without the guard cannot switch the reuse detection off unnoticed.
- The attributes of AC-17 are set in `save` when the stored authorization has no refresh token yet and the new one has; both values are stored as strings. The method comes from the same hand-over.
- The own transaction helper of AC-20 uses `maxRetries` 2 and `minRetryWaitMs`/`maxRetryWaitMs` 0; the shared helper is not changed.
- `SilentLoginModeRedirect` reads `accessToken` through the parser of AC-5 as well.
- `{noop}` stays supported for development and tests (AC-39).
- PKCE stays optional for other confidential static clients; MCP requires it for clients of a resource (AC-41).
- The device authorization and client credentials grants stay available for clients that list them; documented in `edu-sharing.reference.conf`, no change.

## Open points
- A cleanup job for expired authorizations and their rotated hashes.
- Rotation of the signing key of the authorization server: separate item.

## Non-goals
- Scope checks at the REST API for tokens of the REST audience: separate item, required before go-live.
- A fixed issuer and the comparison of scheme and port in DPoP `htu`: separate item, required before go-live.
- The consent page, its content and consent that is never stored for clients of a client metadata document (F-007).
- Revocation by public clients (separate item).
- Making revocation take effect on REST tokens before they expire: a REST token stays valid until `exp` (at most 5 minutes, F-002).
- Other servlets than `/preview` and `/eduservlet/download` for tokens of the REST audience.

## Contracts
- Behaviour change: a token for the REST audience gets a request-local session on `/preview` and `/eduservlet/download` and is refused (401) on all other paths of `AuthenticationFilter` and `AuthenticationFilterPreview`; a malformed bearer header is refused (401) instead of falling back to the cookie session or the guest; the `accessToken` parameter is read from the query string only. A trusted issuer whose tokens carry the REST audience is affected in the same way.
- Behaviour change for static public clients with `forceRefreshToken`: rotated refresh tokens are remembered, and an authorization older than the maximum age (default 30 days) ends with the upgrade; set `refreshTokenMaxAge` on the client to keep a longer time. An authorization of such a client made with the device code grant before the upgrade has no authorization code and ends with the upgrade, whatever its age (AC-55).
- Behaviour change: PKCE is required for static clients with `resources`; a static client with a secret without a known encoding prefix is dropped.
- Configuration: new keys `security.authentication.oauth2.publicClientRefreshTokenMaxAge` (default 30 days), `security.authentication.oauth2.replayStore` (default `auto`) and `refreshTokenMaxAge` per static client; `security.authentication.oauth2.clientIdMetadataDocuments.refreshTokenMaxAge` removed (it had no environment variable or Helm value). The examples in `edu-sharing.reference.conf` use `{bcrypt}` and document the device authorization and client credentials grants.
- Environment variables (entrypoint): `REPOSITORY_SERVICE_OAUTH2_REPLAY_STORE` and `REPOSITORY_SERVICE_OAUTH2_PUBLIC_CLIENT_REFRESH_TOKEN_MAX_AGE`; Helm values `config.oauth2.replayStore` and `config.oauth2.publicClientRefreshTokenMaxAge`.
- A cluster without Redis configuration does not start any more with `replayStore` `auto` or `redis` (AC-29, AC-31); `deploy/docker/compose/src/main/compose/1_repository-dev.yml` sets `memory`, and so do the development compose file of the deploy project and `3_extension-dev.yml` of the project archetype in the SDK, which set `CACHE_HOST` empty.
- Database: new table `oauth2_rotated_refresh_token`, created additively by `OAuth2SchemaInitializer`; the column `rotated_refresh_token_hash` stays but is unused.
- Helm chart README: the row of `config.oauth2.clientIdMetadataDocuments` is padded like the other rows, its example (also in `values.yaml`) uses the scopes `mcp:read`/`mcp:write`; the examples of secrets use `{bcrypt}`; the new values are listed.
- Spec changes in the same change, ids kept, texts and test names follow: F-004 AC-1 (path decision, F-008 AC-10), AC-8 (tokens for the REST audience on other paths, F-008 AC-2 and AC-4), AC-15 (guest for `/preview`, `/eduservlet/download`, refused tokens and malformed headers, F-008 AC-3 and AC-8), and its non-goal on the sessions of `/eduservlet/*` and `/preview`, its contract line that limits the decision to `/rest/*` and `/graphql`, and its decision on edit locks; F-005 AC-3 and AC-56 (`none` also for static public clients, F-008 AC-38), AC-33 (only the flag; consent that is never stored is F-007), AC-50 (key `publicClientRefreshTokenMaxAge`, F-008 AC-15), AC-51 (all rotated tokens, F-008 AC-12), and the decisions and contracts of F-005 that name the column `rotated_refresh_token_hash` and `clientIdMetadataDocuments.refreshTokenMaxAge`.
- The serialized entry of the cache `clientIdMetadataDocuments` gets the fetch time of the keys (AC-36); with the cluster plugin the nodes are updated together, not in a rolling upgrade.
- `/preview` and `/eduservlet/download` may answer with a redirect to another host (remote repositories, external links); a resource server must send its token only to the origin of the repository and must not follow such a redirect with the token.
- Also changed in F-005: AC-38 (the cache entry keeps the fetch time of the keys, F-008 AC-36) and AC-39 (within the lifetime no request is made for the document; keys follow F-008 AC-36 and AC-37).
- No change of the REST API (`openapi.json` unchanged).

## Traceability
Tests are written together with the implementation, under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/` and next to the filters; tokens are unsigned or locally signed JWTs with synthetic claims. AC-10 is tested with mocked servlet paths; the behaviour of Tomcat itself, AC-2 and AC-4 are also checked with `oauth-mcp-chain-test.sh` against a running stack.

| AC | Test |
|---|---|
| AC-1 | `AuthenticationFilterTest`: `F-008 AC-1 decides from the aud of the token before the webdav redirect, the guest user, the ticket and the session`; `AuthenticationFilterTest`: `F-008 AC-1 a token for the rest audience in the accessToken parameter counts as well`; `AuthenticationFilterTest`: `F-008 AC-1 a request with the DPoP scheme ignores the accessToken parameter`; `AuthenticationFilterPreviewTest`: `F-008 AC-1 decides from the aud of the token before the signature, the ticket and the session` |
| AC-2 | `JwtRequestLocalSessionFilterTest`: `F-008 AC-2 a token for the rest audience in the header on preview and download gets a request local session`; `AuthenticationFilterTest`: `F-008 AC-2 logs the user of the token into the request local session and nothing else of the request counts`; `AuthenticationFilterPreviewTest`: `F-008 AC-2 logs the user of the token into the request local session, no other authentication of the request counts` |
| AC-3 | `GuestFilterTest`: `F-008 AC-3 creates no guest session and no guest ticket for a token for the rest audience on any path, in the header or the parameter` |
| AC-4 | `AuthenticationFilterTest`: `F-008 AC-4 a token for the rest audience on any other path is answered with 401 and never logged in`; `AuthenticationFilterPreviewTest`: `F-008 AC-4 a token for the rest audience is answered with 401 and never logged in on a path that is not request-local` |
| AC-5 | `BearerTokenParserTest`: `F-008 AC-5 reads the access token parameter of the query string only, the first occurrence counts`; `OAuth2TokenServiceTest`: `F-008 AC-5 AC-7 reads the accessToken parameter from the query string only and the bearer header by the shared syntax`; `SilentLoginModeRedirectSkipClientsTest`: `F-008 AC-5 an accessToken in the query string means another auth method, one in a form body does not` |
| AC-6 | `JwtRequestLocalSessionFilterTest`: `F-008 AC-6 a token without the rest audience on preview and download passes unchanged`; `AuthenticationFilterTest`: `F-008 AC-6 a token without the rest audience is handled as before, only the accessToken parameter is read from the query string`; `AuthenticationFilterPreviewTest`: `F-008 AC-6 a token without the rest audience in the parameter is handled as before` |
| AC-7 | `BearerTokenParserTest`: `F-008 AC-7 reads the token of a bearer header with one or more spaces, scheme case-insensitive`; `BearerTokenParserTest`: `F-008 AC-7 a header that starts with bearer and is not of the form is malformed and has no token`; `ApiAuthenticationFilterTest`: `F-008 AC-7 accepts one or more spaces after the scheme and refuses other forms, through the shared parser`; `JwtRequestLocalSessionFilterTest`: `F-008 AC-7 a malformed bearer header gets no request local session` |
| AC-8 | `ApiAuthenticationFilterTest`: `F-008 AC-8 a malformed bearer header is answered with 401 and never logs in or makes a session`; `AuthenticationFilterTest`: `F-008 AC-8 a malformed bearer header is answered with 401 on the paths of the filter and never logs in`; `AuthenticationFilterPreviewTest`: `F-008 AC-8 a malformed bearer header is answered with 401 and never logs in`; `GuestFilterTest`: `F-008 AC-8 creates no guest session for a malformed bearer header` |
| AC-9 | `ApiAuthenticationFilterTest`: `F-008 AC-9 the self validated endpoint gets a malformed bearer header unchanged` |
| AC-10 | `JwtRequestLocalSessionFilterTest`: `F-008 AC-10 decides from the servlet path and the path info of the container, not from the raw request uri`; `JwtRequestLocalSessionFilterTest`: `F-008 AC-10 the self validated endpoint is decided from the path info as well` |
| AC-11 | `ApiAuthenticationFilterTest`: `F-008 AC-11 a token for the rest audience in a request that is not request local is answered with 401 and never logged in`; `ApiAuthenticationFilterTest`: `F-008 AC-11 a token for the rest audience in a request that the session filter marked is logged in into the request local session`; `JwtRequestLocalSessionFilterTest`: `F-008 AC-11 marks a request with a request local session through further wrappers, and no other request` |
| AC-12 | `PublicClientRefreshTokenTest`: `F-008 AC-12 stores the hash of every rotated refresh token of a client metadata document in the table`; `PublicClientRefreshTokenTest`: `F-008 AC-12 stores the hash of every rotated refresh token of a static client with the method none as well`; `OAuth2SchemaInitializerTest`: `F-008 AC-12 creates the table of the rotated refresh tokens with the hash as primary key and the hashes of an authorization go with it`; `RefreshTokenStorageTest`: `F-008 AC-12 stores the hash of the presented refresh token of a public client, in the table and not in the old column`; `RefreshTokenStorageTest`: `F-008 AC-12 stores the hash that the refresh guard handed over, never one derived from the stored authorization`; `RefreshTokenStorageTest`: `F-008 AC-12 remembers nothing of a client that keeps a secret`; `RefreshTokenStorageTest`: `F-008 AC-12 stores no hash when the new tokens cannot be stored, one transaction` |
| AC-13 | `PublicClientRefreshTokenTest`: `F-008 AC-13 of two concurrent refresh requests with the same refresh token at most one gets tokens`; `PublicClientRefreshTokenTest`: `F-008 AC-13 the concurrent request that lost counts as reuse: invalid_grant and the authorization is revoked in a new transaction`; `RefreshTokenStorageTest`: `F-008 AC-13 a primary key conflict on the hash is a reuse signal without a database exception as cause`; `RefreshTokenStorageTest`: `F-008 AC-13 the revocation of a reuse runs in a new transaction` |
| AC-14 | `OAuth2SchemaInitializerTest`: `F-008 AC-14 copies a hash of the old column into the table at startup, idempotently` |
| AC-15 | `RegisteredClientMapperTest`: `F-008 AC-15 maps the maximum age of the refresh token of a static client to a client setting, refuses one that is not positive`; `PublicClientRefreshTokenTest`: `F-008 AC-15 refuses a refresh after the maximum age of a public client, which a refresh does not extend`; `PublicClientRefreshTokenTest`: `F-008 AC-15 a static client can set its own maximum age, longer or shorter than the default`; `PublicClientRefreshTokenTest`: `F-008 AC-15 the maximum age of the configuration counts for the client of a document and is asked for on every refresh`; `OAuth2ConfigServiceTest`: `F-008 AC-15 the default maximum age of the reference configuration is 30 days and a client can set its own` |
| AC-16 | `OAuth2ConfigServiceTest`: `F-008 AC-16 a configured clientIdMetadataDocuments.refreshTokenMaxAge is ignored and logged as a warning that names publicClientRefreshTokenMaxAge` |
| AC-17 | `PublicClientRefreshTokenTest`: `F-008 AC-17 stores the authentication method and the time of the grant with the first refresh token, a refresh keeps both`; `PublicClientRefreshTokenTest`: `F-008 AC-17 the device code grant gets the authentication method and the time as well`; `RefreshTokenStorageTest`: `F-008 AC-17 gives the authorization the method and the time when it gets its first refresh token, a refresh keeps both` |
| AC-18 | `PublicClientRefreshTokenTest`: `F-008 AC-18 refuses a refresh without client authentication when the authorization was made with private_key_jwt` |
| AC-19 | `PublicClientRefreshTokenTest`: `F-008 AC-19 an authorization without the method is refused for none if the client also allows private_key_jwt, accepted otherwise` |
| AC-20 | `StorageFailureEndpointTest`: `F-008 AC-20 a storage failure passes every provider as an own exception, is no authentication exception and is logged once`; `StorageFailureEndpointTest`: `F-008 AC-20 an exception that is no storage failure is not answered by the filter`; `AlfrescoOAuth2AuthorizationConsentServiceTest`: `F-008 AC-20 a consent that cannot be read, stored or removed is a storage failure and is no longer swallowed`; `RefreshTokenStorageTest`: `F-008 AC-20 a failure to read, store or remove an authorization is an own exception, logged once with its cause`; `RefreshTokenStorageTest`: `F-008 AC-20 reading is not retried, storing and removing run in the helper of the storage service`; `RefreshTokenStorageTest`: `F-008 AC-20 the helper of the storage service retries once without waiting and leaves the shared helper alone`; `RefreshTokenStorageTest`: `F-008 AC-20 an authorization whose client cannot be resolved stays not found and is no storage failure` |
| AC-21 | `StorageFailureEndpointTest`: `F-008 AC-21 the token endpoint answers 500 with the JSON error server_error and no token` |
| AC-22 | `StorageFailureEndpointTest`: `F-008 AC-22 the device authorization endpoint answers 500 with the JSON error server_error` |
| AC-23 | `StorageFailureEndpointTest`: `F-008 AC-23 the revocation endpoint answers 503` |
| AC-24 | `StorageFailureEndpointTest`: `F-008 AC-24 the authorization endpoint answers 500 with the error page, without redirect and without code, also when the consent is stored` |
| AC-25 | `StorageFailureEndpointTest`: `F-008 AC-25 the device verification endpoint answers 500 with the error page` |
| AC-26 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-008 AC-26 a token exchange whose authorization cannot be stored issues no token and is answered as a server error` |
| AC-27 | `ReplayStoreFactoryTest`: `F-008 AC-27 the key replayStore is auto by default, only auto, redis and memory are accepted, and it is only read with the authorization server enabled` |
| AC-28 | `ReplayStoreFactoryTest`: `F-008 AC-28 auto with conf/redisson.yaml uses Redis` |
| AC-29 | `ReplayStoreFactoryTest`: `F-008 AC-29 auto without conf/redisson.yaml and with a cluster cache manager does not start and names the file and the key` |
| AC-30 | `ReplayStoreFactoryTest`: `F-008 AC-30 auto without conf/redisson.yaml and with the local cache manager uses the memory of the node with a warning` |
| AC-31 | `ReplayStoreFactoryTest`: `F-008 AC-31 redis without conf/redisson.yaml does not start and names the file` |
| AC-32 | `ReplayStoreFactoryTest`: `F-008 AC-32 memory uses the memory of the node with a warning, also in a cluster and with conf/redisson.yaml` |
| AC-33 | `StaticClientHardeningTest`: `F-008 AC-33 a static client whose resources or exchangeFrom is the client id of another static client is dropped with an error, at startup and on a refresh`; `StaticClientHardeningTest`: `F-008 AC-33 a client that names its own id as resource is not another static client` |
| AC-34 | `StaticClientHardeningTest`: `F-008 AC-34 an entry of clientIdMetadataDocuments whose resources contain the client id of a static client is dropped with an error, at startup and on a refresh` |
| AC-35 | `SafeDocumentFetcherTest`: `F-008 AC-35 the list of special use addresses also has ::/96, 64:ff9b:1::/48, 3fff::/20 and 5f00::/16`; `SafeDocumentFetcherTest`: `F-008 AC-35 an address next to the new special use ranges is not special use`; `SafeDocumentFetcherTest`: `F-008 AC-35 a host that resolves to one of the new special use ranges is not fetched` |
| AC-36 | `ClientIdMetadataKeysTest`: `F-008 AC-36 keys from the jwks_uri are fetched again after one hour, whatever the cache headers say, and the entry keeps the fetch time` |
| AC-37 | `ClientIdMetadataKeysTest`: `F-008 AC-37 an unknown kid leads to one fetch per client and 60 seconds, whatever its outcome, then to a check against the fresh keys`; `ClientIdMetadataKeysTest`: `F-008 AC-37 an assertion without kid never triggers a fetch and a known kid does not either`; `ClientIdMetadataKeysTest`: `F-008 AC-37 the keys for an unknown kid are those of the cache entry when the client has no jwks_uri or no entry` |
| AC-38 | `StaticClientHardeningTest`: `F-008 AC-38 the metadata list none when a static public client is configured, the CIMD flag stays bound to the list` |
| AC-39 | `StaticClientHardeningTest`: `F-008 AC-39 a static client with a {noop} secret is logged as a warning with its client id, never the secret, and keeps working` |
| AC-40 | `StaticClientHardeningTest`: `F-008 AC-40 a static client whose secret has no prefix of an encoding known to the delegating password encoder is dropped with an error` |
| AC-41 | `StaticClientHardeningTest`: `F-008 AC-41 pkce is required for every static client with resources, and the existing rules stay` |
| AC-42 | `AuthenticationFilterTest`: `F-008 AC-42 a token that cannot be verified or whose user cannot be logged in is answered with 401 without a text and without redirect`; `AuthenticationFilterPreviewTest`: `F-008 AC-42 a token that cannot be verified or whose user cannot be logged in is answered with 401 without a text and without redirect` |
| AC-43 | `AuthenticationFilterTest`: `F-008 AC-43 a token for the rest audience in the accessToken parameter is answered with 401 on every path`; `AuthenticationFilterPreviewTest`: `F-008 AC-43 a token for the rest audience in the accessToken parameter is answered with 401` |
| AC-44 | `JwtRequestLocalSessionFilterTest`: `F-008 AC-44 a cookie session sent along to preview and download is neither read nor changed` |
| AC-45 | `JwtRequestLocalSessionFilterTest`: `F-008 AC-45 ends the ticket of a request on preview or download when the request is done` |
| AC-46 | `AuthenticationFilterTest`: `F-008 AC-46 a token for the rest audience is accepted in a request-local request only, otherwise answered as on any other path`; `AuthenticationFilterPreviewTest`: `F-008 AC-46 a token for the rest audience is accepted in a request-local request only, otherwise answered as on any other path` |
| AC-47 | `PublicClientRefreshTokenTest`: `F-008 AC-47 presenting any rotated refresh token revokes the authorization and the ones exchanged from it, by its own client only` |
| AC-48 | `PublicClientRefreshTokenTest`: `F-008 AC-48 a refresh refused because of the maximum age removes the authorization together with its rotated hashes` |
| AC-49 | `PublicClientRefreshTokenTest`: `F-008 AC-49 the refresh token expiry of a static client still applies next to the maximum age, whichever ends first` |
| AC-50 | `ClientIdMetadataKeysTest`: `F-008 AC-50 if the fetch of the keys fails after one hour the keys of the cache entry stay usable` |
| AC-51 | `ClientIdMetadataKeysTest`: `F-008 AC-51 without a cache entry the keys are fetched, a failure makes a client assertion fail with invalid_client and none is not affected` |
| AC-52 | `ClientIdMetadataKeysTest`: `F-008 AC-52 keys inline in the document follow the lifetime of the document, not the hour` |
| AC-53 | `AuthenticationFilterTest`: `F-008 AC-53 a key bound or restricted token for the rest audience on the download is answered with 401 and the DPoP challenge`; `AuthenticationFilterPreviewTest`: `F-008 AC-53 a key bound or restricted token for the rest audience on the preview is answered with 401 and the DPoP challenge` |
| AC-54 | `StorageFailureEndpointTest`: `F-008 AC-54 the introspection endpoint answers 503 and never active=false` |
| AC-55 | `PublicClientRefreshTokenTest`: `F-008 AC-55 an authorization without the time of the grant counts its age from its authorization code, and is refused without a code` |
| AC-56 | `RefreshTokenStorageTest`: `F-008 AC-56 a save that replaces the refresh token without a handed over hash fails and stores nothing` |
