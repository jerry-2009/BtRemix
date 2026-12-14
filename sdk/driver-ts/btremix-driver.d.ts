/** Ambient types for a single-file quickjs-v1 driver. No DOM or Node globals. */
type DriverState = boolean | number | string | Uint8Array;
type DriverResult = void | { ok: boolean; error?: string };
type DriverAction = (params: Record<string, unknown>) => DriverResult | PromiseLike<DriverResult>;
interface BtRemixDriver {
    readonly transport: {
        send(channel: string, data: Uint8Array): void;
        onBytes(channel: string, handler: (bytes: Uint8Array) => void): void;
        onConnected(handler: (info: {deviceName?: string}) => void): void;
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
    readonly action: { on(id: string, handler: DriverAction): void };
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
