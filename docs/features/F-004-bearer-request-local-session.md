# F-004 Request-local session for REST calls with an own bearer token for the REST API
Status: accepted · Origin: a resource server (for example an MCP server acting for an AI assistant) calls the REST API with the bearer token it got from the token exchange of F-002 (`aud` = the REST audience `<base-url>/edu-sharing/rest`). Such a client does not keep cookies and does not log out, yet every call creates an HTTP session (`Set-Cookie: JSESSIONID`), an Alfresco ticket and a login activity entry that nobody ever ends. A measurement with 100 calls with one token gave 100 `JSESSIONID` cookies and 100 new entries in each of the ticket caches. Calls with a DPoP bound token (EDUC-5 era) already run in a session that lives for the request only; this feature does the same for bearer tokens that are meant for the REST API. · Owner: Repository maintainers

## Story
As a repository operator I want a REST call with a REST-API bearer token to leave no HTTP session and no ticket behind, so that an integration that calls the API many times does not fill the session store and the ticket caches.
As a developer of a resource server I want to call the REST API with my exchanged token without handling cookies, so that every call is independent of the previous one.
As a user I want a call made on my behalf by an assistant not to touch the browser session I may have open in the same client, so that it neither signs me out nor switches my identity there.
As a repository operator I want every other kind of call (basic, ticket, legacy bearer tokens, tokens of trusted issuers, DPoP) to behave exactly as before.

## Acceptance criteria
Which requests get a request-local session
- AC-1 A request that the servlet container maps to the REST or GraphQL servlet (`/rest/*`, `/graphql`; decided from `getServletPath` plus `getPathInfo`, F-008 AC-10) with `Authorization: Bearer <jwt>` (syntax and case-insensitive scheme as in F-008 AC-7) whose `aud` claim contains the REST audience of the home repository (`ResourceBinding.restAudience`) is passed down the filter chain as a request with a request-local session (`RequestLocalSessionRequest`): every `getSession()` and `getSession(true)` of the chain returns a `RequestLocalSession`, `getSession(false)` returns it once it exists.
- AC-2 For such a request the container session is never touched: neither `getSession` nor `getRequestedSessionId` of the original request is called, so no `JSESSIONID` is sent in the response (no `Set-Cookie` for it) and no session is created in the session store.
- AC-3 The decision is taken from the `aud` claim of the unverified token; it only chooses the session mode, the token is verified later as before (`ApiAuthenticationFilter`). A token with a forged signature and the REST audience is answered as before (401) and leaves no session and no ticket.
- AC-4 A bearer token whose `aud` does not contain the REST audience (a legacy token with the client id of a client without `resources` as `aud`, a token of a trusted external issuer, a token with any other audience) passes the filter unchanged: the chain gets the original request.
- AC-5 A bearer value that is not a parseable JWT, or a JWT without `aud`, passes unchanged (and is rejected by `ApiAuthenticationFilter` as before).
- AC-6 `Authorization: Basic`, `Authorization: EDU-TICKET`, a request without `Authorization`, and a bearer request to `/ltiplatform/v13/openid-registration` (self-validated bearer endpoint) pass unchanged.
- AC-7 A request with `Authorization: DPoP` is handled as before: it gets exactly one request-local session (no second wrapper) and `DelegatedAccessAuthenticator.handleDPoPRequest` still finds the `RequestLocalSessionRequest` it requires.
- AC-8 A bearer request with the REST audience to a path other than `/rest/*`, `/graphql`, `/preview` and `/eduservlet/download` (for example `/eduservlet/connector`, `/eduservlet/render`) passes unchanged by this filter; the filters behind it answer such a token with 401 (F-008 AC-4). `/preview` and `/eduservlet/download` get a request-local session (F-008 AC-2).

Ending the ticket
- AC-9 When the request is done, the ticket that the authentication stored in the request-local session (`CCConstants.AUTH_TICKET`) is ended (`AuthenticationToolAPI#logoutWithoutSecurityContext`) and the session is invalidated: any later access to its attributes throws `IllegalStateException`.
- AC-10 The ticket is also ended when the chain ends with an exception, and when the chain answers with an error status (401, 403, 500) without an exception.
- AC-11 If no ticket was made (for example the request was rejected before authentication), nothing is ended.
- AC-12 If ending the ticket fails, the request is not failed and a warning is logged; the failure is not rethrown.
- AC-13 A ticket that the chain replaced in the session (a later `storeAuthInfoInSession` with another ticket) results in the current ticket being ended at the end; the replaced one was logged out by the replacement.

Cookie and other filters
- AC-14 A request that carries a session cookie of a logged-in browser session and a bearer token with the REST audience is answered as the user of the token. The session of the cookie is neither read nor changed, its ticket is not ended and its user is not switched (today the authentication writes the bearer user into the cookie session and logs the old ticket out).
- AC-15 `GuestFilter` does not create a guest session or guest ticket for such a request (like for DPoP); the request is authenticated by its token alone. It creates none either for a request on any path that carries a token for the REST audience in the `Authorization` header or the `accessToken` parameter, or a malformed bearer header (F-008 AC-3, AC-8); such a request is authenticated by the token or refused. A bearer request that carries a token with another audience is still handled by the guest filter as before.
- AC-16 `ContextManagementFilter` and every later filter and servlet see the request-local session through `Context.getCurrentInstance().getRequest()` (the wrapper is the first one of the chain, mapped before them for `/rest/*` and `/graphql`).

Same identity and rights as before
- AC-17 In the request-local session the bearer authentication stores the username of the token as `AUTH_USERNAME`, the ticket as `AUTH_TICKET` and the type `AUTH_TYPE_OAUTH`, and does not track a login activity (`LOGIN_USER_SESSION`) for it.
- AC-18 Tool permissions are evaluated for the user of the token as before; their per-session cache lives in the request-local session, so a second call recomputes them and sees a changed permission immediately.
- AC-19 The response carries `X-Edu-Authenticated: true` for a valid token, exactly as before; a token that cannot be turned into a valid authentication is answered with 401 and `WWW-Authenticate: Bearer error="invalid_token"`, as before.
- AC-20 A bearer token with the REST audience that is bound to a key (`cnf.jkt`) or restricted (`node`, `actions`) is still refused as Bearer (`rejectIfDelegated`); the request-local session leaves no ticket behind.

Filter
- AC-21 The filter that selects the request-local session is named `JwtRequestLocalSessionFilter` (formerly `DPoPSessionFilter`), with the filter name `JWT Request Local Session Filter` in `web.xml`; it keeps its place as the first filter for `/rest/*`, `/graphql`, `/eduservlet/*` and `/preview`.
- AC-22 `RequestLocalSessionRequest#getSession` is thread safe: concurrent first calls from several threads of one request create exactly one request-local session and all of them get that one.

## Decisions
- Only `aud` decides (AC-3), also for tokens of a trusted external issuer that put the REST audience in `aud`: such a token is meant for this REST API and gets a request-local session as well. `iss` is not looked at, it is unverified at that point.
- The icon url of a map node (`MCAlfrescoAPIClient`, property `CCM_PROP_MAP_ICON`) embeds the ticket of the caller; for a request-local session that url is dead once the request is done. Accepted, same as for DPoP.
- Edit locks (`EditLockServiceImpl`, keyed by session id) are only taken through `ConnectorServlet` (`/eduservlet/connector`), which gets no request-local session (AC-8); `/preview` and `/eduservlet/download` take no lock, so no lock is ever held by a request-local session.
- Session attributes written by REST endpoints (`ENFORCED_CONTEXT`, `AUTH_SCOPE`, guest node lists, rendering details, LTI session objects) are lost at the end of such a request. Accepted; a client with a bearer token sends all it needs on every call.
- Monitoring: no metric of its own; the filter logs one debug line per request-local session (user and path, never the token). The effect (no `Set-Cookie: JSESSIONID`, `ticketsCache` and `usernameToTicketIdCache` unchanged after many calls, a browser session sent along stays valid) is measured with `oauth-mcp-chain-test.sh` against a running stack, outside the CI tests of this spec (no AC).

## Non-goals
- Calls with Basic, `EDU-TICKET`, a cookie only, the guest, or the render token: unchanged.
- Legacy bearer tokens (client id as `aud`) and tokens of trusted issuers: unchanged, including their session and ticket.
- Changing the validation of tokens, audiences or scopes (F-001, F-002).
- Sessions of the servlets other than `/preview` and `/eduservlet/download` (those two get a request-local session for a token for the REST audience, F-008 AC-2).
- Making tickets ended on logout out of band: an explicit `logout` call in a request-local session ends the ticket itself, the end at the request end then finds it gone and must not fail the request (AC-12).

## Contracts
- No change of the REST API (`openapi.json` unchanged), the configuration or the Helm values.
- Behaviour change for clients: a response to a REST call with an own bearer token for the REST audience carries no `Set-Cookie: JSESSIONID`; a client that relied on that cookie to reuse a session stops getting one (it has to send the token on every call). The `X-Edu-Authenticated` header is unchanged.
- `web.xml`: the filter `DPoP Session Filter` is renamed to `JWT Request Local Session Filter` (class `JwtRequestLocalSessionFilter`) and keeps its place and mappings; the decision for bearer tokens is limited to `/rest/*`, `/graphql`, `/preview` and `/eduservlet/download` (AC-8, F-008 AC-2). A customer project that overrides `web.xml` has to follow the rename.
- `authentication.ticket.useSingleTicketPerUser=false` (default in `alfresco-global-core.properties`) is the precondition for ending the ticket of one request without logging out another session of the user (same as for DPoP).

## Traceability
Tests: `JwtRequestLocalSessionFilterTest` (renamed from `DPoPSessionFilterTest`, its existing tests kept) and `RequestLocalSessionRequestTest` under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/delegated/` for the filter ACs; a new `GuestFilterTest` for AC-15; `AuthenticationToolAbstract` test for AC-17; AC-14, AC-18 to AC-20 need `ApiAuthenticationFilter`, which has no unit tests today, so a test with mocked `AuthenticationToolAPI`, `OAuth2TokenService` and the chain is written together with the implementation. Tokens in the tests are unsigned or locally signed JWTs with synthetic claims. Tests are written together with the implementation.

| AC | Test |
|---|---|
| AC-1 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-1 a bearer token for the rest audience gets a request local session` |
| AC-2 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-2 the container session is never touched` |
| AC-3 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-3 decides by the audience of the unverified token` |
| AC-4 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-4 a bearer token for another audience passes unchanged` |
| AC-5 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-5 an unparseable bearer value or a token without audience passes unchanged` |
| AC-6 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-6 basic, ticket, no header and the self validated endpoint pass unchanged` |
| AC-7 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-7 a DPoP request is wrapped exactly once` |
| AC-8 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-8 a bearer request with the rest audience to other paths than rest, graphql, preview and eduservlet download passes unchanged` |
| AC-9 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-9 ends the ticket and the session when the request is done` |
| AC-10 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-10 ends the ticket on an exception and on an error status` |
| AC-11 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-11 ends no ticket that was never made` |
| AC-12 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-12 a failure to end the ticket does not fail the request` |
| AC-13 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-13 ends the current ticket when the chain replaced it` |
| AC-14 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-14 a cookie session sent along is neither read nor changed` |
| AC-15 | `GuestFilterTest`: `F-004 AC-15 creates no guest session for a bearer request with the rest audience` |
| AC-16 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-16 later filters see the request local session` |
| AC-17 | `AuthenticationToolAbstractTest`: `F-004 AC-17 stores the identity in a request local session without login tracking` |
| AC-18 | `ApiAuthenticationFilterTest`: `F-004 AC-18 tool permissions are cached in the request local session only` |
| AC-19 | `ApiAuthenticationFilterTest`: `F-004 AC-19 answers authenticated, or 401 with invalid_token as before` |
| AC-20 | `ApiAuthenticationFilterTest`: `F-004 AC-20 still refuses a key bound or restricted token as bearer` |
| AC-21 | `JwtRequestLocalSessionFilterTest`: `F-004 AC-21 is mapped first in web xml under its new name` |
| AC-22 | `RequestLocalSessionRequestTest`: `F-004 AC-22 concurrent first calls create one session` |
