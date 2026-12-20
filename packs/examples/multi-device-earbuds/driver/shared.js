(() => {
    "use strict";
    const { action, transport, state, driver } = btremix;

    // Layer 3 hook: wrap base eq.setPreset with await next() and append vendor spatial sync frame.
    action.override("eq.setPreset", async (params, next) => {
        await next(params);
        transport.send("default", driver.base.buildCommand(0x09, btremix.config.syncCode));
    });

    // Layer 3 byte interceptor: swallow private 0x0A frames for spatialAudio, forward others to base.
    transport.interceptBytes("default", (bytes, next) => {
        if (bytes.length === 2 && bytes[0] === 0x0a) {
            state.set("spatialAudio", bytes[1] !== 0);
            return;
        }
        next();
    });
})();
