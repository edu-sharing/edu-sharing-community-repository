# F-005 Client ID Metadata Documents for public clients of the authorization server
Status: accepted · Origin: AI assistants such as Claude, Claude Code and ChatGPT connect to an MCP server (resource server) that is protected by this authorization server. These clients are not registered here: there is no operator who could hand them a client id and a secret. The MCP authorization specification (2025-11-25) therefore prefers Client ID Metadata Documents (CIMD, `draft-ietf-oauth-client-id-metadata-document`): the `client_id` is an https URL, and the authorization server fetches the client metadata (name, redirect URIs, authentication method, keys) from that URL. Spring Authorization Server 7.0.0 does not support it, does not announce it in its metadata and does not put `iss` (RFC 9207) into the authorization response, which ChatGPT requires. This feature lets the operator allow a short list of exact client ids, resolves them safely at runtime, and keeps the resulting authorizations manageable (refresh, token exchange, revocation) even when the document cannot be fetched. · Owner: Repository maintainers

## Story
As a repository operator I want to name the https client ids of the assistants that may connect (and the resource servers and scopes each of them may get), so that no unknown client can use the authorization server and nothing is fetched for a client I did not name.
As a user of an AI assistant I want to connect it to the repository without any manual client registration, so that the assistant works out of the box once the operator allowed it.
As a repository operator I want a fetch of a client document to be unable to reach internal systems or hang a request, so that the feature does not open the repository to server-side request forgery.
As a repository operator I want already granted access to keep working while the document of a client is temporarily unreachable, and to end immediately when I remove the client from the list.
As a developer of an assistant I want the authorization server to announce what it supports (CIMD, `none`, `iss` in the response), so that the assistant chooses the right flow.

## Acceptance criteria
Allow-list configuration
- AC-1 Each entry of `security.authentication.oauth2.clientIdMetadataDocuments.entries` (fields `clientId`, `resources`, `scopes`) is registered as one allowed client: the `clientId` is the exact URL (no prefix or pattern matching), `resources` and `scopes` are lists that belong to this entry only.
- AC-2 An entry is rejected when it is mapped (logged as an error, the other entries stay registered) if its `clientId` is not an absolute `https` URL with a path and without fragment, userinfo or dot segments, if it equals the issuer of the authorization server, if it appears twice, if `resources` is empty or breaks the rules of F-001 AC-2 or F-001 AC-27, or if `scopes` is empty.
- AC-3 With an empty or missing list the feature is off: no client document is ever fetched, the authorization server metadata has no CIMD flag and lists `none` as token endpoint authentication method only if a static client authenticates with `none` (AC-56, F-008 AC-38), and an authorization request with an https `client_id` is answered like one with any other unknown client.
- AC-4 An entry can be given by the environment variable `REPOSITORY_SERVICE_OAUTH2_CIMD_<NAME>` holding one JSON object (`clientId`, `resources`, `scopes`); every such variable adds one entry, in addition to the entries of the configuration file.
- AC-5 Only a `client_id` that is exactly an entry of the list is resolved; for any other `client_id` no outbound request is made, and an authorization request for it is answered with the error page of AC-31.
- AC-58 An authorization request with an `https` `client_id` that is not on the list is logged at INFO with that `client_id`, at most once per `client_id` and minute, so that an operator can find the client id of an assistant and add it.

Client identity
- AC-6 The `RegisteredClient` of an allowed client has `clientId` = the URL and `id` = base64url (without padding) of the SHA-256 of the URL, 43 characters; the value is the same on every node and after every restart.
- AC-7 The id of AC-6 fits the column `registered_client_id` of `oauth2_authorization`; an authorization of such a client is saved and read back, and the row mapper finds the client by that id.
- AC-8 Static clients are resolved first and are not changed by this feature: their ids, settings and flows stay as before; a static client and an allowed client never share an id.

Fetching a document (the safe fetcher; it is also used for `jwks_uri`, AC-26)
- AC-9 The fetcher requests only `https` URLs; a document or key URL with another scheme is never requested.
- AC-10 A redirect answer (3xx) is an error and is not followed.
- AC-11 Connect and read time out after 5 seconds each; a slower server is an error, not a hanging request.
- AC-12 A body of more than 5 KB is an error; the fetcher stops reading at the limit.
- AC-13 The request carries `Accept: application/json`, an own `User-Agent`, no cookie and no `Authorization` header, and a cookie set by the answer is not kept.
- AC-14 The host is resolved before connecting; if any resolved address is special-use (RFC 6890: loopback, private, link-local, carrier-grade NAT, multicast, unspecified, IPv6 unique local and link-local, IPv4-mapped IPv6), the fetch is refused and no connection is opened. An IPv4-mapped IPv6 address is judged as the IPv4 address it carries (the JVM does not tell them apart), so a mapped special-use address is refused and a mapped public address is treated like that public address.
- AC-15 The connection is opened to the checked address (no second resolution), while TLS server name and certificate verification use the original host.
- AC-16 If an egress proxy is configured, the fetcher uses it; address pinning is then not possible, so only the exact allow-list (AC-5) protects, and this is logged once at startup.
- AC-17 Parallel fetches of the same URL are coalesced into one outbound request.
- AC-18 After a failed fetch, and after a fetched document was rejected (AC-20), no new request for that URL is made for 60 seconds; requests in that window are answered as failed (or from the stored document, AC-40) without contacting the server.
- AC-19 An answer other than HTTP 200 with a JSON object body is an error.

Client document validation
- AC-20 A document is valid only if all of these hold, otherwise it is rejected; the rejection is logged at INFO with the reason, once per `client_id` and minute:
  - `client_id` equals the URL it was fetched from (exact string),
  - it contains neither `client_secret` nor `client_secret_expires_at`,
  - `jwks` and `jwks_uri` are not both present,
  - `redirect_uris` is a non-empty list,
  - `grant_types` (absent counts as `["authorization_code"]`) intersected with {`authorization_code`, `refresh_token`} is not empty; the registered client gets the intersection only,
  - the client authentication method is resolved (AC-24).
- AC-21 Every `redirect_uris` entry must be an `https` URL on the same host as the `client_id`, or a loopback URL (`http://127.0.0.1/...`, `http://[::1]/...` or `http://localhost/...`); a document with any other redirect URI is rejected.
- AC-22 A loopback redirect URI of the document matches a request `redirect_uri` with the same scheme, host and path and any port (a port pattern); another host (for example `localhost` for `127.0.0.1`), another path or a non-loopback host does not match. All other redirect URIs match exactly.
- AC-23 `client_name` is stored in full; where it is output it is shortened to 100 characters and has control characters removed (the consent page that shows it is F-007).
- AC-24 The client authentication method is resolved from `token_endpoint_auth_method` and `token_endpoint_auth_methods_supported`, intersected with {`none`, `private_key_jwt`}: a document that names neither gets `none`; a `token_endpoint_auth_method` that is a shared-secret method (`client_secret_basic`, `client_secret_post`, `client_secret_jwt`) rejects the document; shared-secret entries in `token_endpoint_auth_methods_supported` are ignored; if nothing remains the document is rejected.
- AC-25 A document that allows `private_key_jwt` must have `jwks` or `jwks_uri`, else it is rejected.
- AC-26 A `jwks_uri` must be an `https` URL on the same host as the `client_id`; it is fetched with the fetcher of AC-9 to AC-19 and a failure to fetch it is handled like a failed fetch of the document. An embedded `jwks` is used as it is.

Authorization request
- AC-27 `GET /oauth2server/authorize` for an allowed client whose document cannot be resolved (rejected, unreachable without a stored document, AC-20) is answered with an HTML error page (HTTP 400) and is not redirected to any redirect URI.
- AC-28 An authorization request whose `redirect_uri` does not match the document (AC-22) is answered with the error page and not redirected.
- AC-29 `GET /oauth2server/authorize` of an allowed client without `code_challenge`, or with `code_challenge_method` other than `S256`, is answered with a redirect carrying `error=invalid_request`.
- AC-30 The `resource` rules of F-001 AC-4, AC-6 and AC-24 apply with the `resources` of the entry; a request without `resource` is answered with `error=invalid_target` (F-001 AC-5); a CIMD client has no legacy audience (F-001 AC-8 does not apply).
- AC-31 A `client_id` that is not on the list (AC-5) and one that cannot be resolved (AC-27) get the same error page; it does not say which of the two applies.
- AC-32 A request without `scope` is processed with the `scopes` of the entry; a request with a scope that is not in `scopes` of the entry is answered with `error=invalid_scope`.
- AC-33 Authorization consent is required for an allowed client: its `requireAuthorizationConsent` is true.

Authorization response (RFC 9207, all clients) and metadata
- AC-34 A successful authorization response (redirect with `code`) carries `iss` = the issuer of the authorization server, for every client.
- AC-35 An error redirect created by Spring (for example `invalid_scope`, `invalid_request`, `access_denied` after a denied consent) carries `iss` too.
- AC-36 An error redirect created by the repository (`invalid_target` of F-001 and of AC-30) carries `iss` too.
- AC-37 The authorization server metadata has `authorization_response_iss_parameter_supported` = true, also when the feature is off.
- AC-56 With a non-empty list the authorization server metadata has `client_id_metadata_document_supported` = true and `none` in `token_endpoint_auth_methods_supported` (the other methods stay); with an empty list it has no `client_id_metadata_document_supported`, and `none` only while a static client authenticates with `none` (F-008 AC-38).

Resolution, cache and persistence
- AC-38 A valid document is stored as last good document in a new table (columns `id` = the hash of AC-6, `client_id`, `document`, `fetched_at`, `expires_at`) and kept in a cache in front of it that is shared by the cluster: the cache `clientIdMetadataDocuments` of the primary Spring `CacheManager` (Hazelcast with the cluster plugin, a local map without it); its entries are serializable, carry their own expiry and keep the time the keys of a `jwks_uri` were fetched (F-008 AC-36); the table is created by `OAuth2SchemaInitializer`, additive and idempotent (`CREATE TABLE IF NOT EXISTS`), existing tables and rows stay untouched.
- AC-39 The cache lifetime is the `max-age` of `Cache-Control`, clamped to 5 minutes at the least and 24 hours at the most; without a usable `max-age` (absent, `no-store`, unparseable) it is 5 minutes. Within it no request is made for the document (the keys of a `jwks_uri` follow F-008 AC-36 and AC-37); errors and rejected documents are never cached.
- AC-40 When a fetch fails (network error, timeout, redirect, status other than 200, oversize, refused address) the last good document of the table is used, also after its expiry (within the limit of AC-57), after a restart, after a configuration refresh and on another cluster node; the failed fetch keeps the stored row as it is.
- AC-41 When a fetch succeeds but the document is rejected (including a `client_id` that no longer equals the URL), the stored document is deleted, its entry is evicted from the shared cache (so every node stops using it at once), and the client is unresolvable until a valid document is fetched.
- AC-42 When a client is removed from the list, it is unresolvable at once after the configuration refresh, whatever the table or the shared cache holds; its stored row is not used.
- AC-57 A stored document is used after a failed fetch for at most `security.authentication.oauth2.clientIdMetadataDocuments.staleMaxAge` (default 7 days) beyond its `expires_at`; after that the client is unresolvable (AC-52 to AC-55) until a valid document is fetched.

Client authentication at the token endpoint
- AC-43 A request without client authentication (`none`) is accepted for a document that allows `none`; the code exchange then requires PKCE `S256` (the `code_verifier` is checked as for any public client).
- AC-44 A request with a `client_assertion` (`private_key_jwt`) is accepted for a document that allows it, verified against the `jwks` or `jwks_uri` of the document; the same request for a document that does not allow `private_key_jwt` is answered with `invalid_client`, and so is a request without authentication for a document that allows only `private_key_jwt`.
- AC-45 `client_secret_basic`, `client_secret_post` and `client_secret_jwt` are never accepted for an allowed client (`invalid_client`).

Token endpoint, `resource` and tokens
- AC-46 `POST /oauth2server/token` with `grant_type=authorization_code` or `grant_type=refresh_token` of an allowed client and without `resource` is answered with 400 and `error=invalid_target`; a `resource` that is not the granted one is answered as in F-001 AC-11 and AC-13. (For these clients F-001 AC-9 and AC-12 do not apply, the MCP specification requires `resource` on the token request.)
- AC-47 The access token of an allowed client has `aud` = the granted resource only (F-001 AC-14), and its `scope` is the granted scope.
- AC-48 The REST audience check of F-001 AC-18 to AC-21 consults the static clients only and never the CIMD source: a REST request makes no outbound request, and a token whose `aud` is a CIMD `client_id` is refused as any token with an unknown audience.

Refresh tokens
- AC-49 An allowed client that allows `refresh_token` gets a refresh token with the authorization code response, and every refresh issues a new refresh token and invalidates the old one (rotation).
- AC-50 A refresh token is valid for at most `security.authentication.oauth2.publicClientRefreshTokenMaxAge` (default 30 days, F-008 AC-15) counted from the authorization, not extended by refreshing; after that the refresh is answered with `error=invalid_grant`.
- AC-51 Presenting a refresh token that was already rotated revokes the whole authorization, and the authorizations exchanged from it (F-002 AC-34, AC-35); the request is answered with `error=invalid_grant`. The detection covers every rotated refresh token (F-008 AC-12, AC-47): the SHA-256 hash of each is kept in the table `oauth2_rotated_refresh_token` (created additively by `OAuth2SchemaInitializer`, like `parent_id`); the column `rotated_refresh_token_hash` of `oauth2_authorization` of the first version of this feature is no longer used (F-008 AC-14).

Authorizations of a client that cannot be resolved
- AC-52 A refresh of an authorization whose client cannot be resolved (removed from the list, document rejected, AC-42) is answered with `error=invalid_grant`, never with a server error; this also holds when the refresh is sent by that client itself without client authentication (an https `client_id` that is on the list but cannot be resolved gets `invalid_grant`, not `invalid_client`), so that the assistant starts a new authorization.
- AC-53 A token exchange (F-002) whose subject token belongs to such an authorization is answered with `error=invalid_grant` (F-002 AC-16, AC-17), never with a server error.
- AC-54 Introspection of a token of such an authorization answers `active=false`, never with a server error.
- AC-55 A revocation request of an authenticated client for a token of such an authorization is answered with HTTP 200 (RFC 7009) and changes nothing, never with a server error.

## Decisions
- Allow-list, not open trust. The list holds exact URLs. A prefix or pattern would let a host that the operator did not name register clients, and the fetcher is the attack surface of this feature. The assistants known today are listed as commented examples in `edu-sharing.reference.conf`: Claude (the document URL has to be read from the log, AC-20), Claude Code (`https://claude.ai/oauth/claude-code-client-metadata`, redirect URIs `http://localhost/callback` and `http://127.0.0.1/callback`, port varies) and ChatGPT (`https://chatgpt.com/oauth/client.json`).
- `resources` and `scopes` come from the entry, not from the document. The document says who the client is (name, redirect URIs, keys); the operator says what it may get. A `scope` or `resource` member of a document is ignored.
- `resource` is mandatory for these clients and its absence is `invalid_target`, like F-001 AC-5 and not `invalid_request`, so that one rule applies to authorize and token and to all clients with `resources`.
- No fetch on REST calls (AC-48). Tokens of these clients never have a client id as `aud`; the legacy audience check stays on the static clients, so an unauthenticated flood of REST calls cannot cause outbound requests.
- Client authentication `none` and `private_key_jwt` only. Shared secrets cannot be kept secret in a public document (draft -03). The method is taken from the document as the draft prescribes; because ChatGPT announces `private_key_jwt` as `token_endpoint_auth_method` and `[none, private_key_jwt]` as supported methods, the allowed set is both fields together (AC-24), and the request decides which method is used (AC-43, AC-44). PKCE `S256` is required in every case (AC-29).
- `iss` is announced and sent for all clients (AC-34 to AC-37). ChatGPT uses the shared document only if the server supports RFC 9207; the parameter also protects static clients against mix-up and costs nothing.
- Storing the last good document in the database (AC-38) is a trade-off: it keeps authorizations alive across restarts, configuration refreshes and cluster nodes while a client host is down, and it makes a client id deterministic through its hash. The price is a table and a lookup. A rejected document deletes the stored one (AC-41) because a document that no longer says who it is (client id mismatch, forbidden fields) must not stay trusted; a document that merely cannot be fetched does not (AC-40).
- Transient failure means any answer that is not a valid HTTP 200 JSON document, including 404 and 410. A removed document is not a signal to end grants; the operator ends them by removing the entry (AC-42).
- Cache lifetime is clamped to 5 minutes to 24 hours. Documents are served with `max-age=300` today; the lower limit protects the document hosts and the upper limit makes a change of the document effective within a day.
- Refresh tokens rotate, have an absolute lifetime and a reuse of a rotated token ends the authorization (AC-49 to AC-51): a public client cannot protect its refresh token, so theft must be detected and bounded. The bound is the configuration `publicClientRefreshTokenMaxAge`, default 30 days (F-008 AC-15).
- Consent is required (AC-33) because the client was never vetted by a person who knows it, only by the operator's list. What the consent page shows, whether consent is stored, and the check of the tool permissions of the user at authorize time are F-007.
- Loopback redirect URIs match with any port (AC-22) because desktop clients choose a free port at runtime (RFC 8252). Scheme, host and path stay fixed, and `localhost` and `127.0.0.1` are different entries.
- The error page for an unresolvable or unknown client (AC-27, AC-31) is not a redirect: redirecting to a URI taken from a document that was not accepted would make the server an open redirector. The log line of AC-20 is how an operator finds the client id of a client that is not yet on the list.
- Confirmed by the maintainer: an absent `grant_types` counts as `["authorization_code"]` (AC-20); shared-secret entries in `token_endpoint_auth_methods_supported` are ignored, only `token_endpoint_auth_method` rejects (AC-24); `no-store` is treated as an absent `max-age` (AC-39); the metadata flag and `none` are added only when the list is not empty (AC-3); the block `clientIdMetadataDocuments` is an object with `entries` and `staleMaxAge` (its `refreshTokenMaxAge` moved to `publicClientRefreshTokenMaxAge`, F-008 AC-15, AC-16); the error page is HTTP 400.
- A stored document outlives a failing client host by at most `staleMaxAge` (default 7 days, AC-57), so that a client that withdrew its document does not keep its grants for ever, while a short outage of the host does not end them.
- The cache in front of the table is the shared Spring cache (AC-38) and not a map per node, so that a rejected document (AC-41) ends on every node at once; with the cluster plugin it is a Hazelcast map, without it a local map. Fetch coalescing and the failure back-off (AC-17, AC-18) stay per node.
- Keys of a `jwks_uri` are kept in the shared cache only, not in the table: the key host is the client itself, so while it is unreachable the client cannot make requests either; after a restart the keys are fetched with the next document fetch, and later again after 1 hour or for an unknown `kid` (F-008 AC-36, AC-37, AC-51).
- Two entries with the same `clientId`: the first one is used, the later ones are rejected (AC-2); the environment mechanism refuses duplicates at startup.
- Reuse detection keeps the hash of every rotated refresh token (AC-51, F-008 AC-12): a thief who refreshes twice before the client does not stay unnoticed; a table instead of a column holds them, and the rows go with their authorization.

## Open points
- Whether ChatGPT uses the shared document `https://chatgpt.com/oauth/client.json` once `iss` is supported, or the per-connector document `.../oauth/{callback_id}/client.json`; the latter would need one entry per connector. To be seen in the log on the test cluster.
- The `client_id` that claude.ai uses is not known; it is found with the log line of AC-20 or the access log, and then added to the list.
- Which method ChatGPT chooses (`none` or `private_key_jwt`) is only visible in the token endpoint requests; to be checked together with the discovery URLs it requests.
- Whether an unresolvable client should also be removed from the table by a cleanup after a longer time; rows of removed entries are harmless (AC-42), so no job is planned.

## Non-goals
- The consent page and the content it shows, storing of consent, and the tool permission check of the user at authorize time (F-007).
- Revocation by possession of the token for public clients (RFC 7009 without client authentication; today a request without client authentication is answered with `invalid_client`, F-002 AC-21). A separate ticket before production.
- Discovery of the authorization server at the host root (F-003) and the protected resource metadata of the MCP server.
- The token exchange itself (F-002), the resource binding (F-001) and the session handling of REST calls (F-004); this feature only relies on them.
- Dynamic Client Registration (RFC 7591), patterns in the allow-list, OIDC.
- A user interface to list or revoke grants (F-006).
- Trusting a client by its host alone, and client metadata other than the fields named in AC-20 to AC-26 (for example `logo_uri`, `scope`).

## Contracts
- F-005 must not go live without F-007: without the consent page content (client name, requested resource, tool permission check at authorize time) the always required consent (AC-33) would show a user a page that does not tell what is granted. Until F-007 is done the list stays empty.
- Configuration: new block `security.authentication.oauth2.clientIdMetadataDocuments` in `config/defaults/src/main/resources/edu-sharing.reference.conf` with `entries` (list of objects with `clientId`, `resources`, `scopes`; default empty, commented examples for Claude, Claude Code and ChatGPT), and `staleMaxAge` (default 7 days); the maximum age of the refresh token is the key `publicClientRefreshTokenMaxAge` (F-008 AC-15). `OAuth2Config` and `OAuth2ConfigService` read it.
- Environment: `REPOSITORY_SERVICE_OAUTH2_CIMD_<NAME>` with one JSON object per entry, the same mechanism as `REPOSITORY_SERVICE_OAUTH2_CLIENT_<NAME>`; the implementation checks the existing environment handling and the Helm values and compose files are extended in the same way (to be settled in the implementation, the contract is the variable and the object).
- Authorization server metadata (`/.well-known/oauth-authorization-server`, F-003): `client_id_metadata_document_supported` = true (only with a non-empty list) and `none` in `token_endpoint_auth_methods_supported` (with a non-empty list, AC-3 and AC-56, or while a static client authenticates with `none`, F-008 AC-38); `authorization_response_iss_parameter_supported` = true (always). The other metadata is unchanged.
- Authorization endpoint `GET /oauth2server/authorize`: `iss` in every redirect response; error page (HTTP 400, no redirect) for an unknown or unresolvable CIMD client; `S256` and `resource` required for CIMD clients.
- Token endpoint `POST /oauth2server/token`: `none` and `private_key_jwt` for CIMD clients; `resource` required for CIMD clients; `invalid_grant` for authorizations of unresolvable clients.
- Database: new table for the last good client documents (AC-38) and the new table `oauth2_rotated_refresh_token` (AC-51, F-008 AC-12), both created additively and idempotently by `OAuth2SchemaInitializer`; existing rows stay valid. The column `rotated_refresh_token_hash` of `oauth2_authorization` stays but is unused (F-008 AC-14).
- Outbound network: the repository fetches the allowed client documents and `jwks_uri` over https, with an optional egress proxy. A deployment with a restricted egress has to allow these hosts.
- REST API (`openapi.json`): unchanged.
- Planned checks outside the CI tests (no AC): locally, `oauth-mcp-chain-test.sh` plays Claude Code with `client_id` `https://claude.ai/oauth/claude-code-client-metadata` and redirect `http://127.0.0.1:8765/callback` against the local stack (the stack needs internet access). A live test with Claude and ChatGPT follows on the test cluster once the MCP server runs there; the logs show the discovery URLs requested, the authentication method ChatGPT chooses and the `client_id` of claude.ai.

## Traceability
Tests are under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/` unless noted, in the package `cimd` for the new classes. The fetcher tests use a local https test server with a self-signed certificate and an injectable resolver, so that special-use addresses and pinning can be tested without a network. The flow tests (authorization and token endpoint) use the provider chain built as in `OAuth2AuthorizationServerConfig` with an in-memory table and a fixed clock; tokens and documents are synthetic. Tests are written together with the implementation.

| AC | Test |
|---|---|
| AC-1 | `ClientIdMetadataConfigTest`: `F-005 AC-1 registers each entry as one exact allowed client` |
| AC-2 | `ClientIdMetadataConfigTest`: `F-005 AC-2 rejects an invalid entry and keeps the others` |
| AC-3 | `ClientIdMetadataConfigTest`: `F-005 AC-3 an empty list switches the feature off` |
| AC-4 | `ClientIdMetadataConfigTest`: `F-005 AC-4 reads entries from the environment variables` |
| AC-5 | `ClientIdMetadataRegisteredClientRepositoryTest`: `F-005 AC-5 resolves only listed client ids and fetches nothing for others` |
| AC-58 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-58 logs an unlisted https client id once a minute` |
| AC-6 | `ClientIdMetadataRegisteredClientMapperTest`: `F-005 AC-6 the id is the base64url sha256 of the client id` |
| AC-7 | `AlfrescoOAuth2AuthorizationServiceTest`: `F-005 AC-7 saves and reads an authorization of a CIMD client` |
| AC-8 | `CompositeRegisteredClientRepositoryTest`: `F-005 AC-8 static clients are resolved first and unchanged` |
| AC-9 | `SafeDocumentFetcherTest`: `F-005 AC-9 requests https urls only` |
| AC-10 | `SafeDocumentFetcherTest`: `F-005 AC-10 does not follow a redirect` |
| AC-11 | `SafeDocumentFetcherTest`: `F-005 AC-11 times out after five seconds` |
| AC-12 | `SafeDocumentFetcherTest`: `F-005 AC-12 refuses a body above the size limit` |
| AC-13 | `SafeDocumentFetcherTest`: `F-005 AC-13 sends the plain request headers and keeps no cookie` |
| AC-14 | `SafeDocumentFetcherTest`: `F-005 AC-14 refuses a host that resolves to a special-use address` |
| AC-15 | `SafeDocumentFetcherTest`: `F-005 AC-15 connects to the checked address and verifies the original host` |
| AC-16 | `SafeDocumentFetcherTest`: `F-005 AC-16 uses the egress proxy and logs that pinning is off` |
| AC-17 | `SafeDocumentFetcherTest`: `F-005 AC-17 coalesces parallel fetches of one url` |
| AC-18 | `SafeDocumentFetcherTest`: `F-005 AC-18 does not refetch a failed url for 60 seconds` |
| AC-19 | `SafeDocumentFetcherTest`: `F-005 AC-19 treats an answer other than 200 with a json object as an error` |
| AC-20 | `ClientIdMetadataDocumentValidatorTest`: `F-005 AC-20 rejects a document that breaks a rule and logs the reason once a minute` |
| AC-21 | `ClientIdMetadataDocumentValidatorTest`: `F-005 AC-21 accepts only https redirects of the client host and loopback redirects` |
| AC-22 | `RedirectUriPatternValidatorTest`: `F-005 AC-22 loopback redirect uris match with any port` |
| AC-23 | `ClientIdMetadataDocumentValidatorTest`: `F-005 AC-23 stores the client name in full and sanitises it on output` |
| AC-24 | `ClientIdMetadataDocumentValidatorTest`: `F-005 AC-24 resolves the authentication method from both fields` |
| AC-25 | `ClientIdMetadataDocumentValidatorTest`: `F-005 AC-25 private_key_jwt needs jwks or jwks_uri` |
| AC-26 | `ClientIdMetadataRegisteredClientRepositoryTest`: `F-005 AC-26 fetches jwks_uri of the client host safely or uses embedded jwks` |
| AC-27 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-27 answers an unresolvable client with an error page and no redirect` |
| AC-28 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-28 a redirect uri that does not match the document gets the error page` |
| AC-29 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-29 requires pkce S256` |
| AC-30 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-30 requires a resource of the entry and answers invalid_target` |
| AC-31 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-31 an unlisted and an unresolvable client get the same error page` |
| AC-32 | `ClientIdMetadataAuthorizationEndpointTest`: `F-005 AC-32 defaults to the scopes of the entry and refuses scopes outside it` |
| AC-33 | `ClientIdMetadataRegisteredClientMapperTest`: `F-005 AC-33 requires authorization consent for an allowed client` |
| AC-34 | `AuthorizationResponseIssTest`: `F-005 AC-34 a successful authorization response carries iss` |
| AC-35 | `AuthorizationResponseIssTest`: `F-005 AC-35 a spring error redirect carries iss` |
| AC-36 | `AuthorizationResponseIssTest`: `F-005 AC-36 an own error redirect carries iss` |
| AC-37 | `AuthorizationServerMetadataCustomizerTest`: `F-005 AC-37 announces iss support` |
| AC-56 | `AuthorizationServerMetadataCustomizerTest`: `F-005 AC-56 announces CIMD only with a non-empty list and none with it or a static public client` |
| AC-38 | `OAuth2SchemaInitializerTest`: `F-005 AC-38 creates the client document table idempotently`<br>`ClientIdMetadataDocumentStoreTest`: `F-005 AC-38 stores a valid document with a shared cache in front`<br>`ClientIdMetadataKeysTest`: `F-005 AC-38 the cache entry keeps the fetch time of the keys and survives Java serialization with it` |
| AC-39 | `ClientIdMetadataDocumentStoreTest`: `F-005 AC-39 clamps the cache lifetime and never caches errors`<br>`ClientIdMetadataKeysTest`: `F-005 AC-39 within the lifetime no request is made for the document, only the keys follow the hour` |
| AC-40 | `ClientIdMetadataDocumentStoreTest`: `F-005 AC-40 a failed fetch uses the last good document of the table` |
| AC-41 | `ClientIdMetadataDocumentStoreTest`: `F-005 AC-41 a rejected document deletes the stored one` |
| AC-42 | `ClientIdMetadataRegisteredClientRepositoryTest`: `F-005 AC-42 a removed entry is unresolvable at once` |
| AC-57 | `ClientIdMetadataDocumentStoreTest`: `F-005 AC-57 a stored document is used at most stale max age beyond its expiry` |
| AC-43 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-43 accepts a request without client authentication when the document allows none` |
| AC-44 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-44 accepts a client assertion only for a document that allows private_key_jwt` |
| AC-45 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-45 never accepts a shared secret` |
| AC-46 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-46 requires resource at the token endpoint` |
| AC-47 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-47 issues an access token for the granted resource only` |
| AC-48 | `OAuth2TokenServiceTest`: `F-005 AC-48 the rest audience check never consults the cimd source` |
| AC-49 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-49 issues a refresh token and rotates it` |
| AC-50 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-50 refuses a refresh after the absolute lifetime` |
| AC-51 | `ClientIdMetadataTokenEndpointTest`: `F-005 AC-51 reuse of a rotated refresh token revokes the authorization and its exchanged children` |
| AC-52 | `ClientIdMetadataUnresolvableClientTest`: `F-005 AC-52 a refresh for an unresolvable client is invalid_grant` |
| AC-53 | `ClientIdMetadataUnresolvableClientTest`: `F-005 AC-53 a token exchange for an unresolvable client is invalid_grant` |
| AC-54 | `ClientIdMetadataUnresolvableClientTest`: `F-005 AC-54 introspection of such a token is inactive` |
| AC-55 | `ClientIdMetadataUnresolvableClientTest`: `F-005 AC-55 revocation of such a token answers 200` |
