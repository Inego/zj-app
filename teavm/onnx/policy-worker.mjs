import * as ort from './ort.wasm.min.mjs';

ort.env.wasm.numThreads = 1;
const model = new URL(import.meta.url).searchParams.get('model');
const ready = ort.InferenceSession.create(model, {
    executionProviders: ['wasm'],
}).then(session => {
    console.info('Neural policy: loaded ' + model + ' with ONNX Runtime Web CPU');
    return session;
});

self.onmessage = async ({data: {id, features}}) => {
    try {
        const session = await ready;
        const input = new ort.Tensor('float32', features, [1, 96, 34]);
        const {policy_logits} = await session.run({features: input});
        if (policy_logits.dims.length !== 2 || policy_logits.dims[0] !== 1 ||
            policy_logits.dims[1] !== 76 || policy_logits.type !== 'float32') {
            throw new Error('Invalid V2 policy output');
        }
        const logits = policy_logits.data;
        self.postMessage({id, logits}, [logits.buffer]);
    } catch (error) {
        self.postMessage({id, error: String(error)});
    }
};

// An initialization failure can precede the first game request.
ready.catch(error => self.postMessage({error: String(error)}));
