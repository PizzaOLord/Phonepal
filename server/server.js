// PhonePal friend server. Node 18+, no dependencies.
'use strict';
const http = require('http');
const fs = require('fs');
const crypto = require('crypto');

const PORT = Number(process.env.PORT || 8765);
const DATA = process.env.DATA_FILE || 'phonepal-data.json';
const ONLINE_MS = Number(process.env.ONLINE_MS || 30000);
const NAME = /^[A-Za-z0-9_]{3,16}$/;

let db = { users: {} };
if (fs.existsSync(DATA)) db = JSON.parse(fs.readFileSync(DATA, 'utf8'));

function save() {
  fs.writeFileSync(DATA + '.tmp', JSON.stringify(db), { mode: 0o600 });
  fs.renameSync(DATA + '.tmp', DATA);
}
const sha = s => crypto.createHash('sha256').update(s).digest('hex');
const scrypt = (pw, salt) => new Promise((ok, no) =>
  crypto.scrypt(pw, salt, 32, (e, k) => (e ? no(e) : ok(k))));

const presence = new Map(); // key -> {at, state, address}
const tokens = new Map();   // token hash -> key
for (const [key, u] of Object.entries(db.users)) if (u.token) tokens.set(u.token, key);

class Fail extends Error { constructor(code, msg) { super(msg); this.code = code; } }
const find = name => {
  const key = String(name || '').toLowerCase();
  return Object.prototype.hasOwnProperty.call(db.users, key) ? [key, db.users[key]] : [key, null];
};
const drop = (list, v) => { const i = list.indexOf(v); if (i >= 0) list.splice(i, 1); };

// Rate limit for register/login: 10 tries per minute per IP.
const tries = new Map();
function limit(ip) {
  const now = Date.now();
  const t = tries.get(ip);
  if (!t || now - t.start > 60000) return void tries.set(ip, { start: now, n: 1 });
  if (++t.n > 10) throw new Fail(429, 'Too many tries, wait a minute');
}

function newToken(key) {
  const u = db.users[key];
  if (u.token) tokens.delete(u.token);
  const token = crypto.randomBytes(24).toString('hex');
  u.token = sha(token);
  tokens.set(u.token, key);
  save();
  return { token, username: u.name };
}

function friendView(key) {
  const u = db.users[key];
  const p = presence.get(key);
  const online = !!p && Date.now() - p.at < ONLINE_MS;
  return {
    username: u.name,
    online,
    state: online ? p.state : 'offline',
    address: online ? p.address : ''
  };
}

const routes = {
  async register(body, _me, ip) {
    limit(ip);
    const { username, password } = body;
    if (typeof username !== 'string' || !NAME.test(username)) throw new Fail(400, 'Name: 3-16 letters, numbers or _');
    if (typeof password !== 'string' || password.length < 6 || password.length > 100) throw new Fail(400, 'Password: at least 6 characters');
    const salt = crypto.randomBytes(16).toString('hex');
    const hash = (await scrypt(password, salt)).toString('hex');
    const [key, existing] = find(username); // checked after the await, so two registers cannot race
    if (existing || key === '__proto__') throw new Fail(409, 'Name already taken');
    db.users[key] = { name: username, salt, hash, friends: [], incoming: [] };
    return newToken(key);
  },
  async login(body, _me, ip) {
    limit(ip);
    const [key, u] = find(body.username);
    if (!u || typeof body.password !== 'string') throw new Fail(401, 'Wrong name or password');
    const hash = await scrypt(body.password.slice(0, 100), u.salt);
    if (!crypto.timingSafeEqual(hash, Buffer.from(u.hash, 'hex'))) throw new Fail(401, 'Wrong name or password');
    return newToken(key);
  },
  // Heartbeat: reports my status and returns friends + requests.
  sync(body, me) {
    if (body.invisible === true) presence.delete(me);
    else {
      const state = ['menu', 'world', 'server'].includes(body.state) ? body.state : 'menu';
      const address = state === 'server' && typeof body.address === 'string' ? body.address.slice(0, 255) : '';
      presence.set(me, { at: Date.now(), state, address });
    }
    const u = db.users[me];
    return {
      friends: u.friends.map(friendView),
      requests: u.incoming.map(k => db.users[k].name)
    };
  },
  offline(_body, me) { presence.delete(me); return {}; },
  logout(_body, me) {
    presence.delete(me);
    tokens.delete(db.users[me].token);
    delete db.users[me].token;
    save();
    return {};
  },
  'friends/add'(body, me) {
    const [key, other] = find(body.username);
    if (!other) throw new Fail(404, 'No player with that name');
    if (key === me) throw new Fail(400, "That's you");
    const u = db.users[me];
    if (u.friends.includes(key)) throw new Fail(409, 'Already friends');
    if (u.incoming.includes(key)) return routes['friends/accept'](body, me);
    if (!other.incoming.includes(me)) {
      if (other.incoming.length >= 100) throw new Fail(409, 'Their request list is full');
      other.incoming.push(me);
      save();
    }
    return { message: 'Request sent' };
  },
  'friends/accept'(body, me) {
    const [key, other] = find(body.username);
    const u = db.users[me];
    if (!other || !u.incoming.includes(key)) throw new Fail(404, 'No request from that player');
    drop(u.incoming, key);
    drop(other.incoming, me);
    u.friends.push(key);
    other.friends.push(me);
    save();
    return { message: 'Friend added' };
  },
  // Also used to decline a request.
  'friends/remove'(body, me) {
    const [key, other] = find(body.username);
    const u = db.users[me];
    drop(u.incoming, key);
    drop(u.friends, key);
    if (other) drop(other.friends, me);
    save();
    return { message: 'Removed' };
  }
};

const server = http.createServer((req, res) => {
  const reply = (code, obj) => {
    res.writeHead(code, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(obj));
  };
  const name = req.url.replace(/^\//, '');
  if (req.method !== 'POST' || !Object.prototype.hasOwnProperty.call(routes, name)) return reply(404, { error: 'Not found' });
  let raw = '';
  req.on('data', d => { raw += d; if (raw.length > 4096) req.destroy(); });
  req.on('end', async () => {
    try {
      let body;
      try { body = JSON.parse(raw || '{}'); } catch { throw new Fail(400, 'Bad JSON'); }
      if (!body || typeof body !== 'object') throw new Fail(400, 'Bad JSON');
      let me = null;
      if (name !== 'register' && name !== 'login') {
        const auth = (req.headers.authorization || '').replace(/^Bearer /, '');
        me = tokens.get(sha(auth));
        if (!me) throw new Fail(401, 'Log in again');
      }
      reply(200, await routes[name](body, me, req.socket.remoteAddress));
    } catch (e) {
      if (!(e instanceof Fail)) console.error(e);
      reply(e instanceof Fail ? e.code : 500, { error: e instanceof Fail ? e.message : 'Server error' });
    }
  });
});
server.listen(PORT, () => console.log('PhonePal server on port ' + PORT));
