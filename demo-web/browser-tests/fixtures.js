import {test as base, expect} from '@playwright/test';
import {createHash, randomBytes} from 'node:crypto';
import {mkdir, readFile, rename, rm, writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';

const FONT_CACHE_HOSTS = new Set([
  'fonts.googleapis.com',
  'fonts.gstatic.com',
  'cdn.jsdelivr.net',
]);

const CSS_TTL_HOSTS = new Set(['fonts.googleapis.com']);
const CSS_TTL_MS = 7 * 24 * 60 * 60 * 1000;

// Use a fixed modern desktop User-Agent so fonts.googleapis.com returns woff2 rules
// and Chromium, Firefox, and WebKit share the exact same disk cache entries.
const CANONICAL_UA =
  'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

const inFlight = new Map();
const refreshedUrls = new Set();

function resolveCacheDir() {
  return process.env.GHOSTTY_FONT_CACHE_DIR
    ? resolve(process.env.GHOSTTY_FONT_CACHE_DIR)
    : resolve(import.meta.dirname, '.font-cache');
}

function cachePaths(cacheDir, url) {
  const hash = createHash('sha256').update(url).digest('hex');
  return {
    binPath: resolve(cacheDir, `${hash}.bin`),
    metaPath: resolve(cacheDir, `${hash}.json`),
  };
}

function isExpired(hostname, cachedAt) {
  if (!CSS_TTL_HOSTS.has(hostname)) {
    return false;
  }
  return typeof cachedAt !== 'number' || Date.now() - cachedAt > CSS_TTL_MS;
}

async function readCacheEntry(cacheDir, url, hostname) {
  const {binPath, metaPath} = cachePaths(cacheDir, url);
  try {
    const [rawMeta, body] = await Promise.all([
      readFile(metaPath, 'utf8'),
      readFile(binPath),
    ]);
    const meta = JSON.parse(rawMeta);
    if (!meta || meta.url !== url || typeof meta.status !== 'number') {
      return null;
    }
    if (isExpired(hostname, meta.cachedAt)) {
      return null;
    }
    return {
      status: meta.status,
      contentType: typeof meta.contentType === 'string' ? meta.contentType : '',
      body,
    };
  } catch {
    return null;
  }
}

async function writeCacheEntry(cacheDir, url, entry) {
  await mkdir(cacheDir, {recursive: true});
  const {binPath, metaPath} = cachePaths(cacheDir, url);
  const suffix = `.${process.pid}.${randomBytes(6).toString('hex')}.tmp`;
  const binTmp = `${binPath}${suffix}`;
  const metaTmp = `${metaPath}${suffix}`;
  const metaPayload = JSON.stringify({
    url,
    status: entry.status,
    contentType: entry.contentType,
    cachedAt: Date.now(),
  });

  try {
    await writeFile(binTmp, entry.body);
    await rename(binTmp, binPath);
    await writeFile(metaTmp, metaPayload, 'utf8');
    await rename(metaTmp, metaPath);
  } catch (error) {
    await Promise.allSettled([
      rm(binTmp, {force: true}),
      rm(metaTmp, {force: true}),
    ]);
    throw error;
  }
}

async function fetchAndCache(cacheDir, url) {
  try {
    const response = await fetch(url, {
      headers: {
        'user-agent': CANONICAL_UA,
      },
    });
    if (!response.ok) {
      return null;
    }
    const body = Buffer.from(await response.arrayBuffer());
    const contentType = response.headers.get('content-type') || '';
    const entry = {
      status: response.status,
      contentType,
      body,
    };
    try {
      await writeCacheEntry(cacheDir, url, entry);
    } catch {
      // Cache write failure should not break serving the fetched response.
    }
    return entry;
  } catch {
    return null;
  }
}

async function getFontResource(url) {
  const existing = inFlight.get(url);
  if (existing) {
    return existing;
  }

  const task = (async () => {
    const cacheDir = resolveCacheDir();
    const hostname = new URL(url).hostname;
    const forceRefresh = process.env.GHOSTTY_FONT_CACHE_REFRESH === '1' && !refreshedUrls.has(url);

    if (!forceRefresh) {
      const cached = await readCacheEntry(cacheDir, url, hostname);
      if (cached) {
        return cached;
      }
    }

    const fetched = await fetchAndCache(cacheDir, url);
    if (fetched && process.env.GHOSTTY_FONT_CACHE_REFRESH === '1') {
      refreshedUrls.add(url);
    }
    return fetched;
  })().finally(() => {
    inFlight.delete(url);
  });

  inFlight.set(url, task);
  return task;
}

export const test = base.extend({
  fontCache: [true, {option: true}],
  _fontCache: [async ({context, fontCache}, use) => {
    if (fontCache) {
      await context.route(url => FONT_CACHE_HOSTS.has(url.hostname), async route => {
        const request = route.request();
        if (request.method() !== 'GET') {
          await route.continue();
          return;
        }
        const entry = await getFontResource(request.url());
        if (!entry) {
          await route.abort('failed');
          return;
        }
        await route.fulfill({
          status: entry.status,
          contentType: entry.contentType || undefined,
          headers: {
            'access-control-allow-origin': '*',
            'cache-control': 'public, max-age=31536000',
          },
          body: entry.body,
        });
      });
    }
    await use();
  }, {auto: true}],
});

export const terminalEditor = page => page.locator('[contenteditable="true"]');

export {expect};
