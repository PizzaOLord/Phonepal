// PhonePal friend server for Cloudflare's free plan.
// One Durable Object holds accounts (saved) and presence (in memory).
import { DurableObject } from 'cloudflare:workers';

const NAME = /^[A-Za-z0-9_]{3,16}$/;
const enc = new TextEncoder();
const hex = buf => [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, '0')).join('');
const random = n => hex(crypto.getRandomValues(new Uint8Array(n)));
const sha = async s => hex(await crypto.subtle.digest('SHA-256', enc.encode(s)));
async function pbkdf2(password, salt) {
  const key = await crypto.subtle.importKey('raw', enc.encode(password), 'PBKDF2', false, ['deriveBits']);
  return hex(await crypto.subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt: enc.encode(salt), iterations: 100000 }, key, 256));
}

class Fail extends Error { constructor(code, msg) { super(msg); this.code = code; } }
const drop = (list, v) => { const i = list.indexOf(v); if (i >= 0) list.splice(i, 1); };

export class Hub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.presence = new Map(); // key -> {at, state, address}
    this.tries = new Map();    // ip -> {start, n}
    this.onlineMs = Number(env.ONLINE_MS || 30000);
  }

  user(key) { return this.ctx.storage.get('u:' + key); }
  put(key, u) { return this.ctx.storage.put('u:' + key, u); }
  async find(name) {
    const key = String(name || '').toLowerCase().slice(0, 16);
    return [key, await this.user(key)];
  }

  limit(ip) {
    const now = Date.now();
    const t = this.tries.get(ip);
    if (!t || now - t.start > 60000) return void this.tries.set(ip, { start: now, n: 1 });
    if (++t.n > 10) throw new Fail(429, 'Too many tries, wait a minute');
  }

  async newToken(key, u) {
    if (u.token) await this.ctx.storage.delete('t:' + u.token);
    const token = random(24);
    u.token = await sha(token);
    await this.put(key, u);
    await this.ctx.storage.put('t:' + u.token, key);
    return { token, username: u.name };
  }

  async fetch(request) {
    try {
      const route = new URL(request.url).pathname.slice(1);
      const routes = ['register', 'login', 'sync', 'offline', 'logout', 'friends/add', 'friends/accept', 'friends/remove'];
      if (request.method !== 'POST' || !routes.includes(route)) throw new Fail(404, 'Not found');
      const raw = await request.text();
      if (raw.length > 4096) throw new Fail(413, 'Too big');
      let body;
      try { body = JSON.parse(raw || '{}'); } catch { throw new Fail(400, 'Bad JSON'); }
      if (!body || typeof body !== 'object') throw new Fail(400, 'Bad JSON');
      // One request at a time for anything that changes accounts, so nothing races.
      const run = () => this.handle(route, body, request);
      const result = route === 'sync' || route === 'offline' ? await run() : await this.ctx.blockConcurrencyWhile(async () => {
        try { return await run(); } catch (e) { if (e instanceof Fail) return e; throw e; }
      });
      if (result instanceof Fail) throw result;
      return Response.json(result);
    } catch (e) {
      if (!(e instanceof Fail)) console.error(e);
      return Response.json({ error: e instanceof Fail ? e.message : 'Server error' },
        { status: e instanceof Fail ? e.code : 500 });
    }
  }

  async handle(route, body, request) {
    if (route === 'register' || route === 'login') {
      this.limit(request.headers.get('CF-Connecting-IP') || 'local');
      const { username, password } = body;
      if (route === 'register') {
        if (typeof username !== 'string' || !NAME.test(username)) throw new Fail(400, 'Name: 3-16 letters, numbers or _');
        if (typeof password !== 'string' || password.length < 6 || password.length > 100) throw new Fail(400, 'Password: at least 6 characters');
        const [key, existing] = await this.find(username);
        if (existing) throw new Fail(409, 'Name already taken');
        const salt = random(16);
        return this.newToken(key, { name: username, salt, hash: await pbkdf2(password, salt), friends: [], incoming: [] });
      }
      const [key, u] = await this.find(username);
      if (!u || typeof password !== 'string' || await pbkdf2(password.slice(0, 100), u.salt) !== u.hash)
        throw new Fail(401, 'Wrong name or password');
      return this.newToken(key, u);
    }

    const auth = (request.headers.get('Authorization') || '').replace(/^Bearer /, '');
    const me = await this.ctx.storage.get('t:' + await sha(auth));
    if (!me) throw new Fail(401, 'Log in again');
    const u = await this.user(me);

    if (route === 'sync') {
      if (body.invisible === true) this.presence.delete(me);
      else {
        const state = ['menu', 'world', 'server'].includes(body.state) ? body.state : 'menu';
        const address = state === 'server' && typeof body.address === 'string' ? body.address.slice(0, 255) : '';
        this.presence.set(me, { at: Date.now(), state, address });
      }
      const friends = await Promise.all(u.friends.map(async key => {
        const p = this.presence.get(key);
        const online = !!p && Date.now() - p.at < this.onlineMs;
        return { username: (await this.user(key)).name, online, state: online ? p.state : 'offline', address: online ? p.address : '' };
      }));
      const requests = await Promise.all(u.incoming.map(async key => (await this.user(key)).name));
      return { friends, requests };
    }
    if (route === 'offline') { this.presence.delete(me); return {}; }
    if (route === 'logout') {
      this.presence.delete(me);
      await this.ctx.storage.delete('t:' + u.token);
      delete u.token;
      await this.put(me, u);
      return {};
    }

    const [key, other] = await this.find(body.username);
    if (route === 'friends/remove') {
      drop(u.incoming, key);
      drop(u.friends, key);
      await this.put(me, u);
      if (other) { drop(other.friends, me); await this.put(key, other); }
      return { message: 'Removed' };
    }
    if (route === 'friends/add') {
      if (!other) throw new Fail(404, 'No player with that name');
      if (key === me) throw new Fail(400, "That's you");
      if (u.friends.includes(key)) throw new Fail(409, 'Already friends');
      if (!u.incoming.includes(key)) {
        if (!other.incoming.includes(me)) {
          if (other.incoming.length >= 100) throw new Fail(409, 'Their request list is full');
          other.incoming.push(me);
          await this.put(key, other);
        }
        return { message: 'Request sent' };
      }
    }
    // accept, or add someone who already asked us
    if (!other || !u.incoming.includes(key)) throw new Fail(404, 'No request from that player');
    drop(u.incoming, key);
    drop(other.incoming, me);
    u.friends.push(key);
    other.friends.push(me);
    await this.put(me, u);
    await this.put(key, other);
    return { message: 'Friend added' };
  }
}

export default {
  fetch(request, env) {
    return env.HUB.get(env.HUB.idFromName('main')).fetch(request);
  }
};
