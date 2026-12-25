import hashes from './hashes.mjs';

async function digest(bytes) {
    const hash = await crypto.subtle.digest('SHA-256', bytes);
    return Array.from(new Uint8Array(hash), b => b.toString(16).padStart(2, '0')).join('');
}

export async function download(url, report, hash = hashes[url.pathname.split('/').pop()], size) {
    if (!hash) throw new Error('Unknown model asset ' + url);
    const key = new URL('/.zj-models/' + hash, url);
    let cache;
    try {
        cache = await caches.open('zj-models-v1');
        const hit = await cache.match(key);
        if (hit) {
            const bytes = new Uint8Array(await hit.arrayBuffer());
            if (await digest(bytes) === hash) {
                report(bytes.length);
                return bytes;
            }
            await cache.delete(key);
        }
    } catch (error) { console.warn('Model cache unavailable', error); }
    const bytes = await read(url, report);
    if ((size && size !== bytes.length) || await digest(bytes) !== hash)
        throw new Error('Model integrity check failed for ' + url);
    try { await cache?.put(key, new Response(bytes)); }
    catch (error) { console.warn('Model cache write failed', error); }
    return bytes;
}

async function read(url, report) {
    const response = await fetch(url, {cache: "no-cache"});
    if (!response.ok) throw new Error(url + ' returned HTTP ' + response.status);
    if (!response.body) {
        const bytes = new Uint8Array(await response.arrayBuffer());
        report(bytes.byteLength);
        return bytes;
    }
    const reader = response.body.getReader();
    const chunks = [];
    let loaded = 0;
    for (;;) {
        const {done, value} = await reader.read();
        if (done) break;
        chunks.push(value);
        loaded += value.byteLength;
        report(loaded);
    }
    const bytes = new Uint8Array(loaded);
    let offset = 0;
    for (const chunk of chunks) {
        bytes.set(chunk, offset);
        offset += chunk.byteLength;
    }
    report(loaded);
    return bytes;
}
