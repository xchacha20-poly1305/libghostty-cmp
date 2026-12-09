// Give unkernel.wasm a stable filename so index.html can preload it in both dev and Pages builds.
config.module = config.module || {};
config.module.rules = config.module.rules || [];
config.module.rules.push({
    test: /unkernel\.wasm$/,
    type: "asset/resource",
    generator: {
        filename: "unkernel.wasm",
    },
});
