# F-003 Discovery of the authorization server at the host root
Status: accepted · Origin: an OAuth2 client that follows the MCP authorization specification (2025-11-25) and RFC 8414 looks for the metadata of an authorization server whose issuer is `https://repository.example.org/edu-sharing` at `https://repository.example.org/.well-known/oauth-authorization-server/edu-sharing` (the well-known segment is inserted between host and issuer path). The repository serves its metadata only below its context path, so such a client does not find the authorization server. The host root belongs to the frontend-server, so it answers this one path. · Owner: Repository maintainers

## Story
As a developer of an OAuth2 client (for example an MCP client) I want to fetch the authorization server metadata at the RFC 8414 location derived from the issuer, so that I find the authorization, token and key endpoints without configuring them by hand.
As a repository operator I want the discovery path to work with Docker Compose and with Helm without a rule of my own at the proxy in front of the repository, so that the setup is the same everywhere.
As a client I want the `issuer` in the metadata to be exactly the issuer I started from, so that my RFC 8414 section 3.3 check passes.

## Acceptance criteria
Discovery route (frontend-server, `<ctx>` is the value of `CONTEXT_PATH`, default `/edu-sharing`, not the root)
- AC-1 `GET /.well-known/oauth-authorization-server<ctx>` (for the default: `/.well-known/oauth-authorization-server/edu-sharing`) is forwarded to the backend as `GET <ctx>/.well-known/oauth-authorization-server`, and status, `Content-Type` and body of the backend response are returned unchanged.
- AC-2 The forwarded request carries the `Host` header of the original request and the `X-Forwarded-Proto` and `X-Forwarded-Host` values the frontend-server sets for every other proxied path.
- AC-3 `HEAD` on the path of AC-1 is answered with the status and headers of the `GET` and no body.
- AC-4 A backend answer other than 200 (for example 404 when the authorization server is disabled) is returned with its status; the route does not turn it into a different status.
- AC-5 If the backend is not reachable, the path of AC-1 is answered like any other proxied path in that case (503, the "service unavailable" answer of the frontend-server).
- AC-6 `GET /.well-known/oauth-authorization-server` without a suffix is answered with 404 and is not forwarded.
- AC-7 `GET /.well-known/oauth-authorization-server/<other>` with a suffix other than `<ctx>` (including `<ctx>/` and `<ctx>/<more>`) is answered with 404 and is not forwarded.
- AC-8 `GET /.well-known/openid-configuration<ctx>` is answered with 404 and is not forwarded (OIDC discovery is not offered).
- AC-9 A method other than `GET` and `HEAD` on the path of AC-1 is answered with 405 and `Allow: GET, HEAD`, and is not forwarded.
- AC-10 With `CONTEXT_PATH=/repo` the route is `/.well-known/oauth-authorization-server/repo` and is forwarded to `/repo/.well-known/oauth-authorization-server`; `/.well-known/oauth-authorization-server/edu-sharing` is then answered with 404.
- AC-11 With the root context path (`CONTEXT_PATH` empty) no additional route exists; `/.well-known/oauth-authorization-server` is forwarded to the backend like every other path of `/.well-known` (backend path list).
- AC-12 `GET <ctx>/.well-known/oauth-authorization-server` and `POST <ctx>/oauth2server/token` are still forwarded to the backend unchanged (`/.well-known` and `/oauth2server` stay in the backend path list).

Metadata (backend)
- AC-13 The metadata that the backend returns for a request with `Host: repository.example.org` and `X-Forwarded-Proto: https` has `issuer` equal to `https://repository.example.org/edu-sharing` (exact string: no trailing slash, no port unless the `Host` header has one, scheme `https`).
- AC-14 In the same metadata, `authorization_endpoint`, `token_endpoint` and `jwks_uri` are `<issuer>/oauth2server/authorize`, `<issuer>/oauth2server/token` and `<issuer>/oauth2server/jwks`.
- AC-15 withdrawn (needs the frontend-server and the repository together; covered by AC-1 and AC-13 and checked in the integration test)

## Open points
- Context path other than `/edu-sharing`: the token validation hard codes `/edu-sharing` as issuer path, so AC-10 only concerns the route, not a working authorization server under another context path.
- Query string of the discovery request: not forwarded in this draft (the backend metadata takes none); to confirm.
- Cache headers of the metadata: whatever the backend sends is passed through (AC-1); no caching rule of its own.

## Non-goals
- OpenID Connect discovery (`/.well-known/openid-configuration`): OIDC is off in the authorization server (AC-8).
- Protected resource metadata (RFC 9728, `/.well-known/oauth-protected-resource/...`): published by the MCP server, not by the repository.
- Resource audience binding (F-001), token exchange (F-002), Client ID Metadata Documents (F-005).
- An ingress or proxy rule that rewrites the path (as `ingress.robots` does for `/robots.txt`): the frontend-server owns the route, so Compose and Helm share one implementation.
- The example client for an MCP server (with `exchangeFrom`) in `.env.sample`: lives in the deploy and SDK repositories, done outside this repository.
- CORS for browser based clients (for example an MCP inspector fetching the metadata cross origin): not offered for now; `/oauth2server/*` sends no CORS headers today. May be added later.
- Other paths below `/.well-known` at the host root (for example `/.well-known/jwks.json`, `security.txt`).

## Contracts
- Frontend-server route (new): `GET|HEAD /.well-known/oauth-authorization-server<ctx>` at the host root, forwarded to `<ctx>/.well-known/oauth-authorization-server` of the backend. Only registered when `CONTEXT_PATH` is not the root. Not part of the REST API (`openapi.json` unchanged).
- Environment variable of the frontend-server: `CONTEXT_PATH` (default `/edu-sharing`) decides the path of the route; no new variable. `TRUST_PROXY` (default true) governs the host and protocol the frontend-server reports.
- Backend endpoint (unchanged path): `GET <ctx>/.well-known/oauth-authorization-server` (Spring, mapped by `web.xml` to the security filter chain); `issuer` as in AC-13 (may need a backend change, see the issuer statement below).
- Issuer behind the proxy (no fixed issuer, AC-13 stays): Spring Authorization Server derives the issuer from the request (`AuthorizationServerSettings` has no fixed issuer): the scheme is fixed by the `scheme` attribute of the external Tomcat connector, the host comes from the forwarded `Host` header, the port derivation is to be verified. The frontend-server forwards the original `Host` header and sets `X-Forwarded-Proto` and `X-Forwarded-Host` (`toBackend` in `Frontend-Server/src/server.ts`); no `RemoteIpValve` or `ForwardedHeaderFilter` was found in this repository (`repository.request.proxyHeader.host` is the edu-sharing own host resolution and does not affect Spring). This is verified with a real request in Docker Compose and on a Kubernetes test cluster in the integration test, outside the CI tests of this spec. If the port in the derived issuer is wrong, the fix (for example `proxyPort` on the external Tomcat connector) belongs to this feature. Constraint: `OAuth2TokenService.OWN_ISSUER_PATH` and `isOwnIssuer` accept tokens only for issuers of a trusted host with the path `/edu-sharing`.
- Docker Compose (`deploy/docker/compose/src/main/compose/1_repository-common.yml`): the frontend-server is the entry point (`repository-frontend-server`, the repository service is internal), but the optional nginx-proxy routes by path and answers every other path of the host with 404, so the host root does not reach it by default. `VIRTUAL_HOST`, `VIRTUAL_PORT`, `VIRTUAL_PATH` and `VIRTUAL_DEST` of the frontend-server are replaced by `VIRTUAL_HOST_MULTIPORTS` (nginx-proxy 1.6 or newer; those four variables are ignored when it is set) with two routes on the same host and port 8080: `<ctx>/` with `dest: /edu-sharing/` (unchanged behaviour) and `/.well-known/oauth-authorization-server<ctx>` without `dest`, so the URI reaches the frontend-server unchanged. An operator with an own reverse proxy routes `/.well-known/oauth-authorization-server<ctx>` unchanged to the frontend-server (RFC 8414); this is stated in a comment next to the variable (there is no compose README). The statement has no AC and is checked in the integration test, like the Helm statement.
- Helm (`deploy/docker/helm/frontend-server/src/main/chart/values.yaml`, `ingress.paths`, template `templates/ingress.yaml`): the ingress of the frontend-server chart (`deploy/docker/helm/frontend-server/src/main/chart/templates/ingress.yaml`) sends only `/` (exact) and the prefixes of `ingress.paths` (default `/edu-sharing`) to the frontend-server, and the service chart keeps `ingress.exact` off. A request to `/.well-known/oauth-authorization-server/edu-sharing` reaches no service of the chart. The default of `ingress.paths` of the frontend-server chart is extended by `/.well-known/oauth-authorization-server` (additive, path type Prefix; a deployment that overrides the list adds it itself) and documented in the chart README. The repository has no helm unit tests; the CI job `check-helmreadme` only compares the README with `values.yaml`. The Helm change is therefore a contract statement without an AC and is checked in the integration test.
- The `ingress.robots` rewrite of the service chart is not used for this path.

## Traceability
Frontend-server tests use the fake backend of `Frontend-Server/src/server.test.ts` (or an equivalent in the new file). Proposed files: `Frontend-Server/src/routes/well-known.test.ts` (node:test) and a Java test under `Backend/services/core/src/test/java/org/edu_sharing/spring/security/server/oauth2/`. Tests are written together with the implementation.

| AC | Test |
|---|---|
| AC-1 | `well-known.test.ts`: `F-003 AC-1 forwards the RFC 8414 path to the context path of the backend and returns its answer unchanged` |
| AC-2 | `well-known.test.ts`: `F-003 AC-2 forwards Host and the X-Forwarded headers like every proxied path` |
| AC-3 | `well-known.test.ts`: `F-003 AC-3 answers HEAD without a body` |
| AC-4 | `well-known.test.ts`: `F-003 AC-4 passes a backend status other than 200 through` |
| AC-5 | `well-known.test.ts`: `F-003 AC-5 answers 503 when the backend is not reachable` |
| AC-6 | `well-known.test.ts`: `F-003 AC-6 answers the path without suffix with 404 and does not forward it` |
| AC-7 | `well-known.test.ts`: `F-003 AC-7 answers another suffix with 404 and does not forward it` |
| AC-8 | `well-known.test.ts`: `F-003 AC-8 answers openid-configuration with 404 and does not forward it` |
| AC-9 | `well-known.test.ts`: `F-003 AC-9 answers other methods with 405 and Allow` |
| AC-10 | `well-known.test.ts`: `F-003 AC-10 follows CONTEXT_PATH` |
| AC-11 | `well-known.test.ts`: `F-003 AC-11 registers no extra route for the root context path` |
| AC-12 | `well-known.test.ts`: `F-003 AC-12 still forwards well-known and oauth2server below the context path` |
| AC-13 | `AuthorizationServerMetadataTest`: `F-003 AC-13 issuer is the public origin plus context path` |
| AC-14 | `AuthorizationServerMetadataTest`: `F-003 AC-14 endpoints are below the issuer` |
| AC-15 | withdrawn |
