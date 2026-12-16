# F-002 Token exchange of resource-bound access tokens for the REST API
Status: accepted · Origin: a resource server (for example an MCP server acting for an AI assistant) receives an access token that is bound to it (F-001, `aud` = its resource url). It must not forward that token to the REST API, and the REST API refuses it. The resource server needs a defined way to obtain, on behalf of the same user, a short-lived token for the REST API, and only the clients the operator named may do so, only for tokens issued for the resources the operator named, and only for users the operator enabled. Spring's standard access-token exchange does not provide this: it checks neither who holds the subject token nor for which resource it was issued. · Owner: Repository maintainers

## Story
As a repository operator I want to name for a confidential client the resources whose access tokens it may exchange, so that only the resource server I registered can turn a token issued for it into a token for the REST API.
As a developer of a resource server I want to exchange the access token I received (RFC 8693) for a short-lived REST API token of the same user, so that I can call the REST API without ever sending the token I was given.
As a repository operator I want to enable this per user with a tool permission, so that the assistant integration is not available to everybody by default, and to be able to withhold write access.
As a user I want that revoking the grant of an assistant also ends the REST API tokens that were derived from it.

## Acceptance criteria
Client configuration
- AC-1 A static client with `exchangeFrom` (list of absolute `https` or `http` URLs without fragment), a confidential authentication method and the token exchange grant is registered; the list is available to the authorization server as client setting.
- AC-2 A client whose `exchangeFrom` contains an entry that is not an absolute `http(s)` URL, or that has a fragment, is rejected when its configuration is mapped (`IllegalArgumentException`); the other clients are not affected.
- AC-3 A client without `exchangeFrom` (or with an empty list) has no exchange setting.
- AC-4 A client with `exchangeFrom` whose `clientAuthenticationMethod` is neither `private_key_jwt` nor `client_secret_basic` (for example `none`) is rejected when its configuration is mapped (`IllegalArgumentException`).
- AC-5 A client with `exchangeFrom` whose `authorizationGrantTypes` do not contain the token exchange grant is rejected when its configuration is mapped (`IllegalArgumentException`).
- AC-6 A client whose `exchangeFrom` contains the REST audience `<base-url>/edu-sharing/rest` (`<base-url>` is the public base URL of the home repository: client protocol, domain and client port, so `<base-url>/edu-sharing` is `ApplicationInfo.getClientBaseUrl()`, not the internal host and port; exact string comparison) is rejected when its configuration is mapped (`IllegalArgumentException`), so that an exchanged token cannot be exchanged again.
- AC-7 A client with `exchangeFrom`, `private_key_jwt` and the token exchange grant is not a connector: it gets neither the connector default lifetime of access tokens (5 minutes) nor the forced rotation of refresh tokens, and the connector rule of F-001 AC-26 does not apply to it.
- AC-40 A client with both `resources` and `exchangeFrom` is rejected when its configuration is mapped (`IllegalArgumentException`).
- AC-41 An `exchangeFrom` entry that is not the `resources` entry of any registered client is logged as a warning at startup; the client is still registered (it is not rejected).

Exchange request (`POST /oauth2server/token`, `grant_type=urn:ietf:params:oauth:grant-type:token-exchange`, `subject_token_type=urn:ietf:params:oauth:token-type:access_token`)
Every failure below is an OAuth2 error response (HTTP 400, or 401 for `invalid_client`) and no authorization is saved. The checks run inside the provider that issues the token, so that no other provider of the token endpoint is asked afterwards.
- AC-8 A request of an authenticated client with `exchangeFrom` whose subject token is an own, active access token with `aud` equal to one entry of `exchangeFrom`, of a user with the tool permission `TOOLPERMISSION_MCP`, is answered with an access token, `token_type=Bearer` and `issued_token_type=urn:ietf:params:oauth:token-type:access_token`.
- AC-9 The issued access token has `aud` = the REST audience `<base-url>/edu-sharing/rest` only (a single value).
- AC-10 The issued access token has `sub` = the user of the subject token, `azp` = the id of the exchanging client and `act` = `{"sub": "<id of the exchanging client>"}`.
- AC-11 The issued access token expires 5 minutes after its issue, whatever the access token lifetime of the client is, and the response carries no refresh token and none is stored.
- AC-12 The scopes of the issued token (claim `scope` and response parameter `scope`) are the intersection of the requested scopes, the scopes of the subject token's authorization and the scopes of the client; a requested scope outside that intersection is dropped without an error. An empty intersection is answered as in AC-38.
- AC-13 A request without `scope` gets the intersection of the scopes of the subject token's authorization and the scopes of the client; if that intersection is empty the request is answered as in AC-38.
- AC-14 A request with a valid DPoP proof is answered with `token_type=DPoP` and an access token bound to the key of the proof (`cnf.jkt`); a request without proof is answered with a bearer token (`token_type=Bearer`, no `cnf`).
- AC-15 A request with an invalid DPoP proof is answered with `error=invalid_dpop_proof`.
- AC-16 A subject token that is unknown here (not issued by this repository, or not an access token) is answered with `error=invalid_grant`.
- AC-17 A subject token that is expired or invalidated (for example revoked) is answered with `error=invalid_grant`.
- AC-18 A subject token whose `aud` is not an entry of `exchangeFrom` of the requesting client (including a token issued for another client's resource, a token with the client id as `aud`, and a token with several audience values) is answered with `error=invalid_grant`.
- AC-19 A request of a client without `exchangeFrom` is answered with `error=unauthorized_client`.
- AC-20 A request of a client without the token exchange grant is answered with `error=unauthorized_client`.
- AC-21 A request that is not authenticated as a confidential client (authentication method `none` or no authentication) is answered with `error=invalid_client`.
- AC-22 A request with an `actor_token` is answered with `error=invalid_request`.
- AC-23 A request with `requested_token_type` other than `urn:ietf:params:oauth:token-type:access_token` is answered with `error=invalid_request`.
- AC-24 A request with a `resource` or `audience` parameter that is not exactly the REST audience, or with more than one such value, is answered with `error=invalid_target`; with exactly the REST audience (or without both) the request is processed as before.
- AC-37 A subject token that is bound to a DPoP key (`cnf.jkt`) is exchanged without a proof of that key: the exchanging client is confidential and authenticated and does not hold the key of the client that obtained the subject token. The DPoP rules of AC-14 and AC-15 apply to the issued token only.
- AC-38 A request whose scope intersection (AC-12) is empty is answered with `error=invalid_scope`; no token is issued and no authorization is saved. The tool permission of AC-28 is checked before the scope intersection, so a user without `TOOLPERMISSION_MCP` gets `invalid_grant` regardless of the requested scopes.

Spring's standard exchange
- AC-25 A token exchange request that is neither a launch token exchange of a connector nor an access-token exchange handled by this feature (for example `subject_token_type=urn:ietf:params:oauth:token-type:jwt` with a foreign JWT) is answered with HTTP 400 and an OAuth2 error (`invalid_request`), never with a token and never with a server error; Spring's standard token exchange provider is not part of the provider list, and the refusal with `invalid_request` of every token exchange request that no handler took is the last step of the single token exchange provider chain (`TokenExchangeProviderChain`) of the token endpoint, which asks the launch token exchange and the resource token exchange in turn (instead of the `ProviderNotFoundException` of `ProviderManager`); it is not a separate last provider, because that would replace the error of the refusing provider, as `ProviderManager` keeps only the last exception.
- AC-26 The launch token exchange of a connector client and the refresh of a delegated access token are issued exactly as before (behaviour of the connector flow unchanged for connector clients).
- AC-39 The launch token exchange (`ConnectorLaunchTokenExchangeAuthenticationProvider`) refuses a client with `exchangeFrom` with `error=unauthorized_client`, even if the client presents a launch token.
- AC-27 The provider chain of the token endpoint, built as in `OAuth2AuthorizationServerConfig`, answers a refused access-token exchange with the error of the refusing provider and does not issue a token through another provider.

Tool permissions
- AC-28 Without `TOOLPERMISSION_MCP` for the user of the subject token the exchange is answered with `error=invalid_grant` and no authorization is saved; the permission is evaluated for that user, not for the exchanging client. The check runs as the user of the subject token via `runAs` (same pattern as the other callers of `hasToolPermission`); for a user of another authority source the permission is evaluated for that user name, as at login.
- AC-29 With `TOOLPERMISSION_MCP` but without `TOOLPERMISSION_MCP_WRITE` the scope `mcp:write` is removed from the issued token and from the response `scope`; with both permissions it stays (if it is in the intersection of AC-12). If removing `mcp:write` leaves no scope, the request is answered with `error=invalid_scope` (as AC-38), no token is issued and no authorization is saved.
- AC-30 `TOOLPERMISSION_MCP` and `TOOLPERMISSION_MCP_WRITE` are predefined tool permissions and are not in the list of the tool permissions granted to everyone by default.
- AC-31 The tool permission manager of the web client offers `TOOLPERMISSION_MCP` and `TOOLPERMISSION_MCP_WRITE`, and `RestConstants` names them.
- AC-32 withdrawn (translations are not behaviour; they are provided with the permissions)

Revocation
- AC-33 The authorization saved for an exchanged token stores the id of the subject token's authorization as its origin, in the indexed column `parent_id` of `oauth2_authorization` (the attribute in the serialized authorization may stay); authorizations that are not exchanged have no value there.
- AC-34 When an authorization is removed (`OAuth2AuthorizationService.remove`), every authorization that has it as origin is removed too.
- AC-35 When an authorization is saved with an invalidated token (revocation at `/oauth2server/revoke`: Spring invalidates and saves, it does not remove), every authorization that has it as origin is removed. This holds for any invalidated token of the origin, access or refresh.
- AC-36 Removing or invalidating an exchanged authorization leaves its origin and unrelated authorizations untouched.
- AC-42 `OAuth2SchemaInitializer` adds the column `parent_id` to `oauth2_authorization` with `ADD COLUMN IF NOT EXISTS` (additive, like `created_at`) and an index on it; running it again, or on a table that already has the column, changes nothing and existing rows stay valid.

## Open points
- `OAuth2AuthorizationCleanupJob` deletes rows with SQL, not through the service; the exchanged tokens are gone after 5 minutes anyway, so no cascade is planned there.
- F-001 tokens of public clients are bearer tokens unless the client sent a proof at the code exchange; this is relevant for AC-37 only as background and needs no decision.

## Non-goals
- Discovery of the authorization server at the host root (F-003).
- Client ID Metadata Documents (F-005).
- Session handling of bearer calls at the REST API (F-004).
- A user interface to list and revoke grants (F-006).
- The code of the MCP server itself, and scope checks at the REST API.
- Token exchange with another token type than the access token (launch tokens stay with the connector provider), with an `actor_token`, or with a refresh token.
- A refresh token for an exchanged token; the resource server exchanges again when needed.

## Contracts
- Configuration: `security.authentication.oauth2.clients[].exchangeFrom` in `config/defaults/src/main/resources/edu-sharing.reference.conf` (new optional field of a client, list of absolute URLs, default empty; to be documented in the client examples of that file, next to `resources`). Set from the environment as part of the JSON object of `REPOSITORY_SERVICE_OAUTH2_CLIENT_<NAME>` and from the Helm value `config.oauth2.clients.<key>.exchangeFrom`; no new variable or value, only an additional JSON key (the same way as `resources` in F-001).
- Token endpoint `POST {base-url}/edu-sharing/oauth2server/token` with `grant_type=urn:ietf:params:oauth:grant-type:token-exchange`:
  - `subject_token_type=urn:ietf:params:oauth:token-type:access_token` is accepted only as defined here; parameters `subject_token`, `scope`, `requested_token_type` (access token only), `resource`/`audience` (REST audience only, else `invalid_target`); `actor_token` is refused; optional DPoP proof header as at the other grants.
  - Response: `access_token`, `token_type` (`Bearer` or `DPoP`), `expires_in` = 300 at most, `scope`, `issued_token_type`; no `refresh_token`.
  - Errors: `invalid_grant`, `invalid_request`, `invalid_target`, `invalid_client`, `unauthorized_client`, `invalid_dpop_proof`.
  - A token exchange that is not a launch token exchange and not this exchange is refused with `invalid_request` as the last step of the token exchange provider chain `TokenExchangeProviderChain` (before: Spring's standard exchange accepted any active access token for a client with the grant).
- Access token: `aud` = `<base-url>/edu-sharing/rest`, claims `azp` and `act.sub`.
- Tool permissions: new `TOOLPERMISSION_MCP` (exchange allowed) and `TOOLPERMISSION_MCP_WRITE` (scope `mcp:write` kept), predefined, not granted to everyone by default (`ToolPermissionBaseService`, `CCConstants`); visible in the tool permission REST API and the tool permission manager of the web client.
- Database: table `oauth2_authorization` gains the additional indexed column `parent_id` (origin of an exchanged authorization), added by `OAuth2SchemaInitializer` with `ADD COLUMN IF NOT EXISTS` (additive, like `created_at`) and filled by `AlfrescoOAuth2AuthorizationService.save`; the origin may also stay as attribute in the serialized authorization (`attributes`).
- REST API (`{base-url}/edu-sharing/rest/**`): unchanged; the exchanged token is accepted by F-001 AC-18.

## Traceability
Test classes are under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/` unless noted. `ResourceTokenExchangeAuthenticationProviderTest` is new, with a fixture for authorizations in the style of `DelegatedTokenFixture`; `ToolPermissionServiceMcpTest` is new in `Backend/services/core/src/test/java/org/edu_sharing/service/toolpermission/` (or next to `ToolPermissionBaseService` in the module `Backend/alfresco/module`, as the implementation decides). The Frontend spec `toolpermission-manager.component.spec.ts` is new under `Frontend/src/app/pages/user-management-page/toolpermission-manager/`. `OAuth2SchemaInitializerTest` and `AlfrescoOAuth2AuthorizationServiceTest` are persistence tests against a test database. `OAuth2AuthorizationServerConfigTest` (new) checks the startup warning of AC-41. A manual end-to-end check (authorize with `resource`, exchange, REST call, revoke) is added to the integration test of the plan and does not count here.

| AC | Test |
|---|---|
| AC-1 | `RegisteredClientMapperTest`: `F-002 AC-1 stores exchangeFrom of a client as client setting` |
| AC-2 | `RegisteredClientMapperTest`: `F-002 AC-2 rejects an exchangeFrom entry that is not an absolute http(s) url without fragment` |
| AC-3 | `RegisteredClientMapperTest`: `F-002 AC-3 sets no exchange setting for a client without exchangeFrom` |
| AC-4 | `RegisteredClientMapperTest`: `F-002 AC-4 rejects exchangeFrom on a client that is not confidential` |
| AC-5 | `RegisteredClientMapperTest`: `F-002 AC-5 rejects exchangeFrom on a client without the token exchange grant` |
| AC-6 | `RegisteredClientMapperTest`: `F-002 AC-6 rejects the rest audience in exchangeFrom` |
| AC-7 | `RegisteredClientMapperTest`: `F-002 AC-7 a client with exchangeFrom is not a connector` |
| AC-8 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-8 exchanges an own token of a listed resource for a bearer token` |
| AC-9 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-9 issues a token with the rest audience only` |
| AC-10 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-10 sets sub azp and act` |
| AC-11 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-11 issues a token of 5 minutes without refresh token` |
| AC-12 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-12 issues the intersection of requested subject and client scopes` |
| AC-13 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-13 without requested scope issues the intersection of subject and client scopes` |
| AC-14 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-14 binds the token to the dpop key only if a proof is sent` |
| AC-15 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-15 refuses an invalid dpop proof` |
| AC-16 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-16 refuses an unknown subject token with invalid_grant` |
| AC-17 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-17 refuses an expired or invalidated subject token with invalid_grant` |
| AC-18 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-18 refuses a subject token of a resource that is not in exchangeFrom` |
| AC-19 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-19 refuses a client without exchangeFrom` |
| AC-20 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-20 refuses a client without the token exchange grant` |
| AC-21 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-21 refuses a client that is not confidential`<br>`ClientAuthenticationEntryPointTest`: `F-002 AC-21 the entry point answers 401 with a json invalid_client error`<br>`ClientAuthenticationEntryPointTest`: `F-002 AC-21 a token, introspection or revocation request without client authentication gets invalid_client` |
| AC-22 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-22 refuses an actor token` |
| AC-23 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-23 refuses another requested token type` |
| AC-24 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-24 accepts only the rest audience as resource or audience` |
| AC-25 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-25 refuses an exchange that no provider of this repository handles` |
| AC-26 | `ConnectorLaunchTokenExchangeAuthenticationProviderTest`: `F-002 AC-26 the launch token exchange is unchanged next to the resource exchange`<br>`DelegatedRefreshTokenAuthenticationProviderTest`: `F-002 AC-26 the refresh of a delegated token is unchanged next to the resource exchange` |
| AC-27 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-27 the provider chain refuses and does not issue a token through another provider` |
| AC-28 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-28 refuses a user without TOOLPERMISSION_MCP and checks it for the user of the subject token`<br>`ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-28 checks the tool permission before the scope intersection, so a user without it gets invalid_grant` |
| AC-29 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-29 drops mcp:write without TOOLPERMISSION_MCP_WRITE` |
| AC-30 | `ToolPermissionServiceMcpTest`: `F-002 AC-30 the mcp tool permissions are predefined and not granted to everyone` |
| AC-31 | `toolpermission-manager.component.spec.ts`: `F-002 AC-31 offers the mcp tool permissions` |
| AC-32 | withdrawn, no test |
| AC-33 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-33 stores the origin of the exchanged authorization`<br>`AlfrescoOAuth2AuthorizationServiceTest`: `F-002 AC-33 save fills the column parent_id with the origin` |
| AC-34 | `AlfrescoOAuth2AuthorizationServiceTest`: `F-002 AC-34 removing an authorization removes the authorizations exchanged from it` |
| AC-35 | `AlfrescoOAuth2AuthorizationServiceTest`: `F-002 AC-35 invalidating a token of an authorization removes the authorizations exchanged from it` |
| AC-36 | `AlfrescoOAuth2AuthorizationServiceTest`: `F-002 AC-36 removing an exchanged authorization leaves origin and others untouched` |
| AC-37 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-37 exchanges a dpop-bound subject token without a proof of its key` |
| AC-38 | `ResourceTokenExchangeAuthenticationProviderTest`: `F-002 AC-38 refuses an empty scope intersection with invalid_scope` |
| AC-39 | `ConnectorLaunchTokenExchangeAuthenticationProviderTest`: `F-002 AC-39 refuses a client with exchangeFrom with unauthorized_client` |
| AC-40 | `RegisteredClientMapperTest`: `F-002 AC-40 rejects a client with resources and exchangeFrom` |
| AC-41 | `OAuth2AuthorizationServerConfigTest`: `F-002 AC-41 warns about an exchangeFrom entry that is no resource of a client and still registers the client` |
| AC-42 | `OAuth2SchemaInitializerTest`: `F-002 AC-42 adds the column parent_id idempotently` |
