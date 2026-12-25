import * as ort from './ort.wasm.min.mjs';
import {download} from './model-loader.mjs';

ort.env.wasm.numThreads = 1;
const sessions = new Map();
const kv = new Map();

async function init(version, manifest) {
    if (sessions.size) return;
    const assets = [];
    let loaded = 0;
    const progress = bytes => postMessage({progress: loaded + bytes});
    progress(0);
    ort.env.wasm.wasmBinary = await download(new URL('ort-wasm-simd-threaded.wasm', import.meta.url), () => {});
    for (const entry of manifest.split('|')) {
        const [file, size, hash] = entry.split(':');
        const url = new URL('/models/reverse/' + version + '/' + file, import.meta.url);
        const bytes = await download(url, progress, hash, Number(size));
        loaded += bytes.length;
        assets.push([file.split('.')[0], bytes]);
    }
    postMessage({progress: -1});
    for (const [name, bytes] of assets)
        sessions.set(name, await ort.InferenceSession.create(bytes, {executionProviders: ['wasm']}));
}

// Each stage has one live cross-attention context and one growing self cache.
// A zero time dimension explicitly resets self attention on decoder restart.
async function run(graph, feeds) {
    const stage = graph.split('_')[0];
    const inputs = {};
    for (const [name, {data, dims, integer}] of Object.entries(feeds)) {
        if (!data.length && !dims.includes(0)) inputs[name] = kv.get(stage + name);
        else inputs[name] = integer
            ? new ort.Tensor('int64', BigInt64Array.from(data, BigInt), dims)
            : new ort.Tensor('float32', data, dims);
    }
    const results = await sessions.get(graph).run(inputs);
    const output = {};
    for (const [name, tensor] of Object.entries(results)) {
        const retained = ['cross_k','cross_v','new_k','new_v','mask_add'].includes(name);
        if (retained) kv.set(stage + name.replace('new_', 'self_'), tensor);
        output[name] = {dims: tensor.dims, data: retained ? [] : tensor.data};
    }
    return output;
}

onmessage = async ({data: {graph, feeds}}) => {
    try {
        if (graph.startsWith('init/')) {
            const [, version, manifest] = graph.split('/');
            await init(version, manifest);
            postMessage({});
        } else postMessage(await run(graph, feeds));
    } catch (error) { postMessage({error: String(error)}); }
};
