(() => {
    function open(path) {
        const transport = {
            worker: null,
            pending: new Map(),
            nextId: 0,
            progress: {phase: 'start', loaded: 0, total: 0, ready: false, error: ''},
        };
        transport.state = () => transport.progress;
        transport.close = (reason) => {
            if (reason) {
                console.error('Neural policy: ' + reason);
                transport.progress.error = String(reason);
            }
            transport.worker?.terminate();
            transport.worker = null;
            for (const finish of transport.pending.values()) finish(null);
        };
        transport.request = (features, mode, callback, batch = 1) => {
            if (!transport.worker) {
                callback(null);
                return;
            }
            const id = transport.nextId++;
            const timeout = setTimeout(() => transport.close('Inference timed out'), 20000);
            transport.pending.set(id, (logits) => {
                clearTimeout(timeout);
                transport.pending.delete(id);
                callback(logits);
            });
            try {
                transport.worker.postMessage({id, features, mode, batch}, [features.buffer]);
            } catch (error) {
                transport.close(error);
            }
        };

        try {
            const url = new URL('nn/policy-worker.mjs', document.baseURI);
            url.searchParams.set('model', new URL(path, document.baseURI).href);
            transport.worker = new Worker(url, {type: 'module'});
            transport.worker.onmessage = ({data}) => {
                if (data.progress) {
                    Object.assign(transport.progress, data.progress);
                    return;
                }
                if (data.ready) {
                    transport.progress.ready = true;
                    return;
                }
                if (data.error && (data.mode === 'coach' || data.mode === 'batch')) {
                    console.error('Neural ' + data.mode + ': ' + data.error);
                    transport.pending.get(data.id)?.(null);
                } else if (data.error) transport.close(data.error);
                else transport.pending.get(data.id)?.(data.logits);
            };
            transport.worker.onerror = (error) => transport.close(error.message || 'Worker failed');
            transport.worker.onmessageerror = () => transport.close('Worker response could not be decoded');
            return transport;
        } catch (error) {
            transport.close(error);
            return null;
        }
    }

    window.zjOnnxPolicy = {open};
})();

// The practice decoder awaits one graph at a time per worker.
window.zjPractice = {
    open() {
        const worker = new Worker(new URL('nn/practice-worker.mjs', document.baseURI), {type: 'module'});
        let pending;
        function finish(result) {
            const callback = pending;
            pending = null;
            callback?.(result);
        }
        worker.onerror = event => finish({error: event.message || 'Practice worker failed'});
        worker.onmessageerror = () => finish({error: 'Invalid practice response'});
        return {
            run(graph, feeds, progress, done) {
                pending = done;
                worker.onmessage = ({data}) => {
                    if (data.progress !== undefined) progress(data.progress);
                    else finish(data);
                };
                worker.postMessage({graph, feeds});
            },
            close() {
                worker.terminate();
                queueMicrotask(() => finish({error: 'Cancelled'}));
            }
        };
    }
};
