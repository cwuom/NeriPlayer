// 在本机跑真正的一起听服务端（NeriPlayer-LTW 的 src/worker.js），用来联调 iOS 端。
//
//   bun ios/tools/room-test-server.mjs <NeriPlayer-LTW 目录> [端口]
//
// 只替换 Cloudflare 提供的那几样：房间对象、存储、闹钟和 WebSocket，数据都在内存里，退出就没了
import { plugin } from 'bun';
import { resolve } from 'node:path';

const [root, port = '18768'] = process.argv.slice(2);
if (!root) {
  console.error('usage: bun room-test-server.mjs <NeriPlayer-LTW directory> [port]');
  process.exit(2);
}

plugin({
  name: 'cloudflare',
  setup(build) {
    build.module('cloudflare:workers', () => ({
      loader: 'object',
      exports: { DurableObject: class { constructor(ctx, env) { this.ctx = ctx; this.env = env; } } }
    }));
  }
});

/** 服务端手里的那一头；[link] 是 Bun 的真连接，接通前先攒着 */
class ServerSocket {
  link = null;
  waiting = [];
  attachment = null;
  accept() {}
  serializeAttachment(value) { this.attachment = structuredClone(value); }
  deserializeAttachment() { return this.attachment; }
  send(text) { if (this.link) this.link.send(text); else this.waiting.push(text); }
  close(code = 1000, reason = '') { this.link?.close(code, reason); }
  attach(link) { this.link = link; this.waiting.splice(0).forEach((text) => link.send(text)); }
}

globalThis.WebSocketPair = class { constructor() { this[1] = new ServerSocket(); this[0] = this[1]; } };
globalThis.WebSocketRequestResponsePair = class { constructor(request, response) { this.request = request; this.response = response; } };
const PlainResponse = globalThis.Response;
globalThis.Response = class extends PlainResponse {
  constructor(body, init = {}) {
    super(body, init.status === 101 ? { status: 200 } : init);
    if (init.status === 101) this.upgrade = init.webSocket;
  }
};

const worker = await import(resolve(root, 'src/worker.js'));

class RoomState {
  sockets = new Set();
  data = new Map();
  timer = null;
  autoResponse = null;
  constructor(id) {
    this.id = id;
    this.storage = {
      get: async (key) => structuredClone(this.data.get(key)),
      put: async (key, value) => void this.data.set(key, structuredClone(value)),
      deleteAll: async () => this.data.clear(),
      deleteAlarm: async () => clearTimeout(this.timer),
      setAlarm: async (at) => {
        clearTimeout(this.timer);
        this.timer = setTimeout(() => this.room.alarm(), Math.max(0, at - Date.now()));
      }
    };
  }
  blockConcurrencyWhile(work) { return work(); }
  acceptWebSocket(socket) { this.sockets.add(socket); socket.state = this; }
  getWebSockets() { return [...this.sockets]; }
  setWebSocketAutoResponse(pair) { this.autoResponse = pair; }
}

const env = { LISTEN_TOGETHER_TOKEN_SECRET: 'local-testing-only-not-a-real-secret' };
const rooms = new Map();
env.ROOMS = {
  idFromName: (name) => name,
  get(name) {
    if (!rooms.has(name)) {
      const state = new RoomState(name);
      state.room = new worker.ListeningRoomDO(state, env);
      rooms.set(name, state);
    }
    const { room } = rooms.get(name);
    return { fetch: (input, init) => room.fetch(input instanceof Request && !init ? input : new Request(input, init)) };
  }
};

const server = Bun.serve({
  port: Number(port),
  hostname: '127.0.0.1',
  async fetch(request, server) {
    const response = await worker.default.fetch(request, env, { waitUntil() {}, passThroughOnException() {} });
    console.log(request.method, new URL(request.url).pathname, response.upgrade ? 101 : response.status);
    if (response.upgrade) return server.upgrade(request, { data: response.upgrade }) ? undefined : new PlainResponse('upgrade failed', { status: 400 });
    return response;
  },
  websocket: {
    open(link) { link.data.attach(link); },
    async message(link, text) {
      const { state } = link.data;
      if (state.autoResponse && text === state.autoResponse.request) return void link.send(state.autoResponse.response);
      try { console.log('  ws <-', JSON.parse(text).type, link.data.attachment?.nickname ?? ''); } catch { console.log('  ws <-', String(text).slice(0, 40)); }
      await state.room.webSocketMessage(link.data, text);
    },
    async close(link, code, reason) {
      link.data.state.sockets.delete(link.data);
      await link.data.state.room.webSocketClose(link.data, code, reason, true);
    }
  }
});
console.log(`room server on http://127.0.0.1:${server.port}`);
