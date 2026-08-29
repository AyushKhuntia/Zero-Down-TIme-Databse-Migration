#!/usr/bin/env node
/* ===========================================================================
 * The witness.
 *
 * Every claim this project makes reduces to one number: how many requests
 * failed while the schema changed underneath them. So something has to be
 * knocking on the door the whole time, and it has to be counting.
 *
 * Start it before the first migration and leave it running through expand,
 * deploy, dual-write, backfill, the Nginx switch and the contract. If the
 * failed counter is still 0 at the end, the demo worked. If it is not, the
 * number tells you exactly which phase to look at.
 *
 * No dependencies - plain Node. It also serves its own counters at
 * http://localhost:9000/stats so the dashboard can display them live.
 *
 *   node scripts/traffic-monitor.js
 *   node scripts/traffic-monitor.js --rps 25
 * ===========================================================================
 */
'use strict';

const http = require('http');

function arg(name, fallback) {
    const index = process.argv.indexOf('--' + name);
    if (index !== -1 && process.argv[index + 1]) return process.argv[index + 1];
    return fallback;
}

const HOST = arg('host', process.env.ZDT_HOST || 'localhost');
const PORT = Number(arg('port', process.env.ZDT_PORT || 80));
const RPS = Math.max(1, Number(arg('rps', process.env.ZDT_RPS || 10)));
const STATS_PORT = Number(arg('stats-port', process.env.ZDT_STATS_PORT || 9000));
const TIMEOUT_MS = Number(arg('timeout', 5000));

const NAMES = [
    'Ayush Sharma', 'Rahul Verma', 'Amit Patel', 'Priya Nair', 'Sneha Iyer',
    'Vikram Singh', 'Neha Gupta', 'Arjun Reddy', 'Kavya Menon', 'Rohit Joshi',
    'Ananya Bose', 'Karthik Rao', 'Divya Pillai', 'Manish Khanna', 'Ritu Desai',
    'Suresh Kumar', 'Farah Ansari', 'Nikhil Chawla', 'Meera Krishnan', 'Tanvi Shah'
];

const stats = {
    startedAt: new Date().toISOString(),
    target: `http://${HOST}:${PORT}`,
    requestsPerSecond: RPS,
    sent: 0,
    ok: 0,
    failed: 0,
    ordersCreated: 0,
    readsServed: 0,
    byDeployment: {},
    byStatus: {},
    consecutiveFailures: 0,
    maxConsecutiveFailures: 0,
    outageMs: 0,
    outages: 0,
    lastFailure: null,
    recentFailures: [],
    latencyP50Ms: 0,
    latencyP95Ms: 0,
    latencyMaxMs: 0,
    switches: []
};

const window = [];
let outageStartedAt = null;
let lastSeenDeployment = null;

function recordLatency(ms) {
    window.push(ms);
    if (window.length > 500) window.shift();
    const sorted = window.slice().sort((a, b) => a - b);
    stats.latencyP50Ms = sorted[Math.floor(sorted.length * 0.5)] || 0;
    stats.latencyP95Ms = sorted[Math.floor(sorted.length * 0.95)] || 0;
    stats.latencyMaxMs = Math.max(stats.latencyMaxMs, ms);
}

function bump(bucket, key) {
    bucket[key] = (bucket[key] || 0) + 1;
}

function onSuccess(deployment) {
    stats.ok += 1;
    stats.consecutiveFailures = 0;

    if (outageStartedAt !== null) {
        stats.outageMs += Date.now() - outageStartedAt;
        outageStartedAt = null;
    }

    if (deployment) {
        bump(stats.byDeployment, deployment);
        // A change of deployment mid-run is the cutover. Record when it happened
        // and how many requests had been served, so the switch can be placed
        // against the failure count afterwards.
        if (lastSeenDeployment && deployment !== lastSeenDeployment) {
            stats.switches.push({
                at: new Date().toISOString(),
                from: lastSeenDeployment,
                to: deployment,
                afterRequests: stats.sent,
                failuresSoFar: stats.failed
            });
            console.log(`\n  >> traffic moved: ${lastSeenDeployment} -> ${deployment} `
                + `after ${stats.sent} requests, ${stats.failed} failed\n`);
        }
        lastSeenDeployment = deployment;
    }
}

function onFailure(reason) {
    stats.failed += 1;
    stats.consecutiveFailures += 1;
    stats.maxConsecutiveFailures = Math.max(stats.maxConsecutiveFailures, stats.consecutiveFailures);
    stats.lastFailure = { at: new Date().toISOString(), reason: String(reason).slice(0, 300) };
    stats.recentFailures.unshift(stats.lastFailure);
    if (stats.recentFailures.length > 20) stats.recentFailures.pop();

    if (outageStartedAt === null) {
        outageStartedAt = Date.now();
        stats.outages += 1;
    }
}

function fire() {
    // Two writes for every read: the write path is where a migration breaks.
    const isWrite = stats.sent % 3 !== 2;
    const body = isWrite ? JSON.stringify({
        customerName: NAMES[Math.floor(Math.random() * NAMES.length)],
        amount: Number((Math.random() * 4900 + 100).toFixed(2))
    }) : null;

    const options = {
        host: HOST,
        port: PORT,
        method: isWrite ? 'POST' : 'GET',
        path: isWrite ? '/api/orders' : '/api/orders?limit=5',
        headers: isWrite
            ? { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body) }
            : {}
    };

    const startedAt = Date.now();
    stats.sent += 1;

    const request = http.request(options, response => {
        let raw = '';
        response.on('data', chunk => { raw += chunk; });
        response.on('end', () => {
            recordLatency(Date.now() - startedAt);
            bump(stats.byStatus, String(response.statusCode));

            if (response.statusCode >= 200 && response.statusCode < 300) {
                let deployment = null;
                try {
                    const parsed = JSON.parse(raw);
                    const first = Array.isArray(parsed) ? parsed[0] : parsed;
                    if (first && first.servedBy) deployment = first.servedBy;
                } catch (ignored) { /* a 2xx with an unreadable body still counts as up */ }

                if (isWrite) stats.ordersCreated += 1; else stats.readsServed += 1;
                onSuccess(deployment);
            } else {
                onFailure(`HTTP ${response.statusCode}: ${raw.slice(0, 200)}`);
            }
        });
    });

    request.setTimeout(TIMEOUT_MS, () => {
        request.destroy(new Error(`timeout after ${TIMEOUT_MS}ms`));
    });
    request.on('error', error => {
        recordLatency(Date.now() - startedAt);
        onFailure(error.message);
    });

    if (isWrite) request.write(body);
    request.end();
}

// --- the loop -------------------------------------------------------------
setInterval(fire, Math.max(1, Math.round(1000 / RPS)));

setInterval(() => {
    const serving = lastSeenDeployment || 'unknown';
    const flag = stats.failed === 0 ? 'no failures' : `${stats.failed} FAILED`;
    process.stdout.write(
        `\r  sent ${String(stats.sent).padStart(6)}  ok ${String(stats.ok).padStart(6)}  `
        + `${flag.padEnd(14)}  p95 ${String(stats.latencyP95Ms).padStart(4)}ms  `
        + `serving ${serving.padEnd(10)}`);
}, 1000);

// --- counters, for the dashboard -----------------------------------------
http.createServer((request, response) => {
    response.setHeader('Access-Control-Allow-Origin', '*');
    response.setHeader('Cache-Control', 'no-store');
    if (request.url && request.url.startsWith('/stats')) {
        response.setHeader('Content-Type', 'application/json');
        response.end(JSON.stringify({ ...stats, uptimeSeconds: Math.floor(process.uptime()) }));
    } else {
        response.setHeader('Content-Type', 'text/plain');
        response.end(`traffic monitor -> ${stats.target}\nsent ${stats.sent}, failed ${stats.failed}\n`);
    }
}).listen(STATS_PORT, () => {
    console.log(`Traffic monitor -> http://${HOST}:${PORT} at ~${RPS} req/s`);
    console.log(`Counters        -> http://localhost:${STATS_PORT}/stats`);
    console.log('Leave this running for the whole demo. Ctrl+C for the final report.\n');
});

process.on('SIGINT', () => {
    if (outageStartedAt !== null) stats.outageMs += Date.now() - outageStartedAt;
    const seconds = Math.max(1, Math.floor(process.uptime()));
    console.log('\n\n=====================  ZERO-DOWNTIME REPORT  =====================');
    console.log(`  duration            ${seconds}s`);
    console.log(`  requests sent       ${stats.sent}`);
    console.log(`  succeeded           ${stats.ok}`);
    console.log(`  failed              ${stats.failed}`);
    console.log(`  orders created      ${stats.ordersCreated}`);
    console.log(`  availability        ${((stats.ok / Math.max(1, stats.sent)) * 100).toFixed(3)}%`);
    console.log(`  total outage        ${stats.outageMs}ms across ${stats.outages} window(s)`);
    console.log(`  latency p50 / p95   ${stats.latencyP50Ms}ms / ${stats.latencyP95Ms}ms`);
    console.log(`  served by           ${JSON.stringify(stats.byDeployment)}`);
    console.log(`  status codes        ${JSON.stringify(stats.byStatus)}`);
    if (stats.switches.length) {
        console.log('  traffic switches');
        stats.switches.forEach(s => console.log(`     ${s.from} -> ${s.to} at request ${s.afterRequests}`));
    }
    if (stats.recentFailures.length) {
        console.log('  most recent failures');
        stats.recentFailures.slice(0, 5).forEach(f => console.log(`     ${f.at}  ${f.reason}`));
    }
    console.log('==================================================================\n');
    process.exit(0);
});
