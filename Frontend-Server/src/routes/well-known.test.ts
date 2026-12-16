import assert from 'node:assert/strict';
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { after, before, test } from 'node:test';
import type { AddressInfo } from 'node:net';
import Fastify, { type FastifyInstance } from 'fastify';
import type { Config } from '../config.ts';
import { buildServer } from '../server.ts';
import { BACKEND_PATHS } from './backend-paths.ts';
import { wellKnown } from './well-known.ts';

interface BackendHit {
    url: string;
    method: string;
    headers: http.IncomingHttpHeaders;
}

const RFC8414 = '/.well-known/oauth-authorization-server';
const METADATA = JSON.stringify({ issuer: 'https://repository.example.org/edu-sharing' });

const hits: BackendHit[] = [];
let backend: http.Server;
let backendPort = 0;
let distDir: string;
const apps: FastifyInstance[] = [];

/** a fake tomcat: the metadata of the default context path, 404 for a disabled authorization server */
function startBackend(): Promise<http.Server> {
    const server = http.createServer((request, response) => {
        hits.push({ url: request.url ?? '', method: request.method ?? '', headers: request.headers });
        if (request.url === `/edu-sharing${RFC8414}`) {
            response.writeHead(200, { 'content-type': 'application/json;charset=UTF-8', 'x-backend': 'yes' });
            response.end(METADATA);
        } else if (request.url === `/disabled${RFC8414}`) {
            response.writeHead(404, { 'content-type': 'text/plain' });
            response.end('disabled');
        } else {
            response.writeHead(200, { 'content-type': 'text/plain' });
            response.end(`backend:${request.url}`);
        }
    });
    return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server)));
}

async function startApp(contextPath: string, port = backendPort): Promise<FastifyInstance> {
    const config: Config = {
        host: '127.0.0.1',
        port: 0,
        contextPath,
        backendUrl: `http://127.0.0.1:${port}`,
        backendInternalUrl: `http://127.0.0.1:${port}`,
        elasticUrl: 'http://127.0.0.1:9200',
        elasticIndex: 'workspace_test',
        distDir,
        proxyUnmatched: true,
        proxyTimeoutMs: 5000,
        bodyLimitBytes: 1024 * 1024,
        logLevel: 'silent',
        dev: false,
        trustProxy: true,
        enrichTimeoutMs: 2000,
        configTimeoutMs: 10_000,
        // no background polling - tests count backend hits
        configPollIntervalMs: 0,
        configMaxAgeMs: 60_000,
        backendProbeTimeoutMs: 5000,
        staticCacheMaxBytes: 16 * 1024 * 1024,
        staticCacheMaxFileBytes: 4 * 1024 * 1024,
    };
    const app = await buildServer(config, { elastic: { firstSource: async () => undefined } });
    await app.ready();
    apps.push(app);
    return app;
}

let app: FastifyInstance;

before(async () => {
    distDir = fs.mkdtempSync(path.join(os.tmpdir(), 'es-frontend-server-well-known-'));
    fs.writeFileSync(path.join(distDir, 'index.html'), '<html><head><base href="/edu-sharing/" /></head><body><es-app></es-app></body></html>');
    backend = await startBackend();
    backendPort = (backend.address() as AddressInfo).port;
    app = await startApp('/edu-sharing');
});

after(async () => {
    for (const instance of apps) {
        await instance.close();
    }
    await new Promise<void>((resolve) => backend.close(() => resolve()));
    fs.rmSync(distDir, { recursive: true, force: true });
});

test('F-003 AC-1 forwards the RFC 8414 path to the context path of the backend and returns its answer unchanged', async () => {
    hits.length = 0;
    const response = await app.inject({ method: 'GET', url: `${RFC8414}/edu-sharing` });
    assert.equal(response.statusCode, 200);
    assert.equal(response.headers['content-type'], 'application/json;charset=UTF-8');
    assert.equal(response.headers['x-backend'], 'yes');
    assert.equal(response.body, METADATA);
    assert.deepEqual(
        hits.map((hit) => `${hit.method} ${hit.url}`),
        [`GET /edu-sharing${RFC8414}`],
    );
});

test('F-003 AC-2 forwards Host and the X-Forwarded headers like every proxied path', async () => {
    hits.length = 0;
    await app.inject({
        method: 'GET',
        url: `${RFC8414}/edu-sharing`,
        headers: { host: 'repository.example.org', 'x-forwarded-proto': 'https', 'x-forwarded-host': 'repository.example.org' },
    });
    const discovery = hits.at(-1)!;
    hits.length = 0;
    await app.inject({
        method: 'GET',
        url: '/edu-sharing/rest/_about',
        headers: { host: 'repository.example.org', 'x-forwarded-proto': 'https', 'x-forwarded-host': 'repository.example.org' },
    });
    const other = hits.at(-1)!;
    assert.equal(discovery.headers.host, 'repository.example.org');
    assert.equal(discovery.headers['x-forwarded-proto'], 'https');
    assert.equal(discovery.headers['x-forwarded-host'], 'repository.example.org');
    for (const name of ['host', 'x-forwarded-proto', 'x-forwarded-host']) {
        assert.equal(discovery.headers[name], other.headers[name], name);
    }
});

test('F-003 AC-3 answers HEAD without a body', async () => {
    const get = await app.inject({ method: 'GET', url: `${RFC8414}/edu-sharing` });
    const head = await app.inject({ method: 'HEAD', url: `${RFC8414}/edu-sharing` });
    assert.equal(head.statusCode, get.statusCode);
    assert.equal(head.headers['content-type'], get.headers['content-type']);
    assert.equal(head.headers['x-backend'], get.headers['x-backend']);
    assert.equal(head.body, '');
});

test('F-003 AC-4 passes a backend status other than 200 through', async () => {
    const disabled = await startApp('/disabled');
    const response = await disabled.inject({ method: 'GET', url: `${RFC8414}/disabled` });
    assert.equal(response.statusCode, 404);
    assert.equal(response.body, 'disabled');
});

test('F-003 AC-5 answers 503 when the backend is not reachable', async () => {
    const gone = await startBackend();
    const goneBackendPort = (gone.address() as AddressInfo).port;
    await new Promise<void>((resolve) => gone.close(() => resolve()));
    const unreachable = await startApp('/edu-sharing', goneBackendPort);
    const discovery = await unreachable.inject({ method: 'GET', url: `${RFC8414}/edu-sharing`, headers: { accept: 'application/json' } });
    const other = await unreachable.inject({ method: 'GET', url: '/edu-sharing/rest/_about', headers: { accept: 'application/json' } });
    assert.equal(discovery.statusCode, 503);
    assert.equal(discovery.statusCode, other.statusCode);
    assert.equal(discovery.headers['retry-after'], other.headers['retry-after']);
    assert.equal(discovery.body, other.body);
});

test('F-003 AC-6 answers the path without suffix with 404 and does not forward it', async () => {
    hits.length = 0;
    const response = await app.inject({ method: 'GET', url: RFC8414 });
    assert.equal(response.statusCode, 404);
    assert.equal(hits.length, 0);
});

test('F-003 AC-7 answers another suffix with 404 and does not forward it', async () => {
    hits.length = 0;
    for (const suffix of ['/other', '/edu-sharing/', '/edu-sharing/more', '/edu-sharing/more/deep']) {
        const response = await app.inject({ method: 'GET', url: `${RFC8414}${suffix}` });
        assert.equal(response.statusCode, 404, suffix);
    }
    assert.equal(hits.length, 0);
});

test('F-003 AC-8 answers openid-configuration with 404 and does not forward it', async () => {
    hits.length = 0;
    const response = await app.inject({ method: 'GET', url: '/.well-known/openid-configuration/edu-sharing' });
    assert.equal(response.statusCode, 404);
    assert.equal(hits.length, 0);
});

test('F-003 AC-9 answers other methods with 405 and Allow', async () => {
    hits.length = 0;
    for (const method of ['POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS'] as const) {
        const response = await app.inject({ method, url: `${RFC8414}/edu-sharing` });
        assert.equal(response.statusCode, 405, method);
        assert.equal(response.headers.allow, 'GET, HEAD', method);
    }
    assert.equal(hits.length, 0);
});

test('F-003 AC-10 follows CONTEXT_PATH', async () => {
    const repo = await startApp('/repo');
    hits.length = 0;
    const response = await repo.inject({ method: 'GET', url: `${RFC8414}/repo` });
    assert.equal(response.statusCode, 200);
    assert.deepEqual(
        hits.map((hit) => hit.url),
        [`/repo${RFC8414}`],
    );
    hits.length = 0;
    const old = await repo.inject({ method: 'GET', url: `${RFC8414}/edu-sharing` });
    assert.equal(old.statusCode, 404);
    assert.equal(hits.length, 0);
});

test('F-003 AC-11 registers no extra route for the root context path', async () => {
    // buildServer itself cannot start with an empty CONTEXT_PATH (it registers `/` twice), so the plugin is tested alone
    const root = Fastify();
    const forwarded: string[] = [];
    await root.register(wellKnown, {
        contextPath: '',
        forward: (_request, reply, target) => {
            forwarded.push(target);
            return reply;
        },
    });
    await root.ready();
    for (const method of ['GET', 'HEAD', 'POST'] as const) {
        assert.equal(root.hasRoute({ method, url: RFC8414 }), false, method);
        assert.equal(root.hasRoute({ method, url: `${RFC8414}/edu-sharing` }), false, method);
    }
    assert.deepEqual(forwarded, []);
    await root.close();
    // the path itself belongs to the backend path list, as every path of /.well-known
    assert.ok(BACKEND_PATHS.includes('/.well-known'));
});

test('F-003 AC-12 still forwards well-known and oauth2server below the context path', async () => {
    hits.length = 0;
    const metadata = await app.inject({ method: 'GET', url: `/edu-sharing${RFC8414}` });
    const token = await app.inject({ method: 'POST', url: '/edu-sharing/oauth2server/token', payload: 'grant_type=x', headers: { 'content-type': 'application/x-www-form-urlencoded' } });
    assert.equal(metadata.statusCode, 200);
    assert.equal(metadata.body, METADATA);
    assert.equal(token.statusCode, 200);
    assert.deepEqual(
        hits.map((hit) => `${hit.method} ${hit.url}`),
        [`GET /edu-sharing${RFC8414}`, 'POST /edu-sharing/oauth2server/token'],
    );
});
