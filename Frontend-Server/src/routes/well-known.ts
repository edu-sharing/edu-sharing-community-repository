import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';

/** RFC 8414: the well-known segment of the authorization server metadata */
export const OAUTH_AUTHORIZATION_SERVER_WELL_KNOWN = '/.well-known/oauth-authorization-server';

export interface WellKnownOptions {
    /** CONTEXT_PATH: empty for the root, else with a leading slash and no trailing one */
    readonly contextPath: string;
    /** forwards the request to the backend as `target` (path only), like every proxied path */
    readonly forward: (request: FastifyRequest, reply: FastifyReply, target: string) => FastifyReply;
}

/**
 * Discovery of the OAuth2 authorization server at the host root (RFC 8414, section 3): for the
 * issuer `https://host/edu-sharing` a client asks `/.well-known/oauth-authorization-server/edu-sharing`,
 * which is outside of the context path. Only this one path is answered; the backend serves the
 * metadata at `<ctx>/.well-known/oauth-authorization-server`.
 *
 * Without a context path there is nothing to add: `/.well-known` is a backend path already.
 * Other suffixes, and `openid-configuration`, stay with the not-found handler (404).
 */
export async function wellKnown(app: FastifyInstance, options: WellKnownOptions): Promise<void> {
    const { contextPath, forward } = options;
    if (contextPath === '') {
        return;
    }
    app.all(`${OAUTH_AUTHORIZATION_SERVER_WELL_KNOWN}${contextPath}`, (request, reply) => {
        if (request.method !== 'GET' && request.method !== 'HEAD') {
            return reply.code(405).header('Allow', 'GET, HEAD').send();
        }
        // the query string is not forwarded: the metadata takes none
        return forward(request, reply, `${contextPath}${OAUTH_AUTHORIZATION_SERVER_WELL_KNOWN}`);
    });
}
