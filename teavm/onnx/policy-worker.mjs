import * as ort from './ort.wasm.min.mjs';

ort.env.wasm.numThreads = 1;

const workerUrl = new URL(import.meta.url);
const base = new URL('./', workerUrl);
const modelUrl = new URL(workerUrl.searchParams.get('model'), workerUrl);
const wasmFile = 'ort-wasm-simd-threaded.wasm';

let lastProgressMs = 0;

function postProgress(phase, loaded, total) {
    self.postMessage({progress: {phase, loaded, total}});
}

// A throttled progress line. The final byte of each asset is always reported by
// the caller, because this can drop a message that lands inside the window.
function reportProgress(loaded, total) {
    const now = performance.now();
    if (loaded < total && now - lastProgressMs < 100) return;
    lastProgressMs = now;
    postProgress('download', loaded, total);
}

async function readAssetSizes() {
    try {
        const response = await fetch(new URL('asset-sizes.txt', base));
        if (!response.ok) return new Map();
        const sizes = new Map();
        for (const row of (await response.text()).split('\n')) {
            const [name, size] = row.split('\t');
            if (name && size) sizes.set(name, Number(size) || 0);
        }
        return sizes;
    } catch {
        return new Map();
    }
}

// The assets are downloaded here rather than by ONNX Runtime, because only a
// body we read ourselves can report how much of it has arrived. The runtime
// still compiles that buffer; `wasmBinary` keeps it from fetching the 13 MB
// file a second time.
async function download(url, report) {
    const response = await fetch(url);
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

// ORT Web omits custom metadata. Decode only ModelProto.metadata_props (field 14).
function modelMetadata(bytes) {
    const text = new TextDecoder();
    function fields(data, visit) {
        let pos = 0;
        function integer() {
            let value = 0;
            for (let shift = 0; shift < 64 && pos < data.length; shift += 7) {
                const byte = data[pos++];
                value += (byte & 127) * 2 ** shift;
                if (byte < 128) return value;
            }
            throw new Error('Invalid ONNX varint');
        }
        while (pos < data.length) {
            const tag = integer();
            switch (tag & 7) {
                case 0: integer(); break;
                case 1: pos += 8; break;
                case 5: pos += 4; break;
                case 2: {
                    const length = integer();
                    visit(tag >>> 3, data.subarray(pos, pos + length));
                    pos += length;
                    break;
                }
                default: throw new Error('Invalid ONNX field');
            }
        }
    }
    const result = {};
    fields(bytes, (field, entry) => {
        if (field !== 14) return;
        const pair = [];
        fields(entry, (index, value) => { pair[index] = text.decode(value); });
        if (['zj.policy_schema', 'zj.self_combos', 'zj.q_point_scale', 'zj.q_outcomes',
            'zj.q_noise_floor', 'zj.opp_seats'].includes(pair[1]))
            result[pair[1]] = pair[2];
    });
    return result;
}

const policyOutputs = ['policy_logits'];
const ready = (async () => {
    const sizes = await readAssetSizes();
    const modelName = decodeURIComponent(modelUrl.pathname.split('/').pop() || '');
    const wasmTotal = sizes.get(wasmFile) || 0;
    const modelTotal = sizes.get(modelName) || 0;
    const total = wasmTotal + modelTotal;
    let done = 0;

    postProgress('download', 0, total);
    const wasm = await download(new URL(wasmFile, base), (loaded) =>
        reportProgress(done + loaded, total));
    done += wasm.byteLength;
    postProgress('download', done, total);

    const model = await download(modelUrl, (loaded) =>
        reportProgress(done + loaded, total));
    done += model.byteLength;
    postProgress('start', done, total);

    const metadata = modelMetadata(model);
    if (!['v2.1', 'v2.5'].includes(metadata['zj.policy_schema']))
        throw new Error('Unsupported V2 policy schema');
    ort.env.wasm.wasmBinary = wasm;
    const session = await ort.InferenceSession.create(model, {executionProviders: ['wasm']});
    console.info('Neural policy: loaded ' + modelUrl.href + ' with ONNX Runtime Web CPU');
    self.postMessage({ready: true});
    return {session, metadata};
})();

self.onmessage = async ({data: {id, features, mode = 'policy'}}) => {
    try {
        const {session, metadata} = await ready;
        const coaching = mode === 'coach';
        const input = new ort.Tensor('float32', features, [1, 96, 34]);
        const outputs = await session.run({features: input}, coaching ? session.outputNames : policyOutputs);
        const {policy_logits} = outputs;
        if (policy_logits.dims.length !== 2 || policy_logits.dims[0] !== 1 ||
            policy_logits.dims[1] !== 76 || policy_logits.type !== 'float32') {
            throw new Error('Invalid V2 policy output');
        }
        if (coaching) {
            const logits = {...metadata};
            const buffers = new Set();
            for (const name of session.outputNames) {
                const tensor = outputs[name];
                if (tensor.type !== 'float32') throw new Error('Invalid coach output ' + name);
                logits[name] = tensor.data;
                buffers.add(tensor.data.buffer);
            }
            self.postMessage({id, logits}, [...buffers]);
            return;
        }
        const logits = policy_logits.data;
        self.postMessage({id, logits}, [logits.buffer]);
    } catch (error) {
        self.postMessage({id, mode, error: String(error)});
    }
};

// An initialization failure can precede the first game request.
ready.catch(error => self.postMessage({error: String(error)}));
