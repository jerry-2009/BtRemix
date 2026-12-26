/**
 * Ambient types for quickjs-v1 standalone `.drpkg` drivers, inline v2 drivers, and `overlay.js` patches.
 * No DOM or Node globals.
 */
type DriverState = boolean | number | string | Uint8Array;
type DriverResult = void | { ok: boolean; error?: string };
type DriverAction = (params: Record<string, unknown>) => DriverResult | PromiseLike<DriverResult>;
type DriverActionOverride = (
    params: Record<string, unknown>,
    next: (overrideParams?: Record<string, unknown>) => Promise<void>,
) => DriverResult | PromiseLike<DriverResult>;
type DriverBytesInterceptor = (
    bytes: Uint8Array,
    next: (modifiedBytes?: Uint8Array) => void,
) => void;

interface BtRemixDriver {
    /** Deep-frozen device configuration injected from `definition.driverRef.config` (empty `{}` if omitted). */
    readonly config: Readonly<Record<string, unknown>>;
    readonly driver: {
        /** Exports helper functions/constants from base `.drpkg` driver to `overlay.js` (callable once during base load). */
        export<T extends Record<string, unknown>>(exports: T): void;
        /** Deep-frozen exports exposed by the base driver (`{}` if nothing was exported). */
        readonly base: Readonly<Record<string, unknown>>;
    };
    readonly transport: {
        send(channel: string, data: Uint8Array): void;
        onBytes(channel: string, handler: (bytes: Uint8Array) => void): void;
        /** Intercepts inbound bytes on [channel] before [onBytes], optionally forwarding modified bytes via `next()`. */
        interceptBytes(channel: string, interceptor: DriverBytesInterceptor): void;
        onConnected(handler: (info: { deviceName?: string }) => void): void;
        onDisconnected(handler: (reason?: string) => void): void;
    };
    readonly runtime: {
        markReady(): void;
        failInit(code: string, message: string): void;
    };
    readonly state: {
        get(key: string): DriverState | null;
        set(key: string, value: DriverState): void;
        setMany(values: Record<string, DriverState>): void;
    };
    readonly action: {
        on(id: string, handler: DriverAction): void;
        /** Wraps or replaces an existing action handler, invoking the base handler via `await next()`. */
        override(id: string, handler: DriverActionOverride): void;
    };
    readonly timers: {
        setTimeout(ms: number, handler: () => void): number;
        clearTimeout(id: number): void;
    };
    readonly log: Record<"info" | "debug" | "warn", (message: string) => void>;
    readonly crypto: {
        crc8(data: Uint8Array, poly?: number, init?: number, xorOut?: number, reflect?: boolean): number;
        crc16(data: Uint8Array, poly?: number, init?: number, xorOut?: number, reflect?: boolean): number;
        crc32(data: Uint8Array): number;
        randomBytes(length: number): Uint8Array;
        sha256(data: Uint8Array): Uint8Array;
        hmacSha256(key: Uint8Array, data: Uint8Array): Uint8Array;
        aesEcbEncrypt(key: Uint8Array, data: Uint8Array, pkcs7Padding?: boolean): Uint8Array;
        aesEcbDecrypt(key: Uint8Array, data: Uint8Array, pkcs7Padding?: boolean): Uint8Array;
        aesCbcEncrypt(key: Uint8Array, iv: Uint8Array, data: Uint8Array, pkcs7Padding?: boolean): Uint8Array;
        aesCbcDecrypt(key: Uint8Array, iv: Uint8Array, data: Uint8Array, pkcs7Padding?: boolean): Uint8Array;
    };
}
declare const btremix: BtRemixDriver;
