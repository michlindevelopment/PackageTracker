// Isolation tests for ../firestore.rules, run against the Firestore emulator.
// Run from the repo root:  npm --prefix firestore-tests run emulator-test
//
// Two kinds of callers, tested the way they really call:
//   - The assistant holds only a key and never signs in. Everything it does
//     here is a plain REST call WITHOUT an Authorization header.
//   - The owner (the phone) is signed in with Google and uses the SDK.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  addDoc,
  collection,
  collectionGroup,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  query,
  serverTimestamp,
  setDoc,
  updateDoc,
  where,
} from 'firebase/firestore';

const PROJECT = 'demo-packagetracker';

const OWNER_A = 'ownerA';
const OWNER_B = 'ownerB';
const PASSWORD_USER = 'emailPasswordUser'; // signed up with email and password
const ANONYMOUS_USER = 'anonymousUser'; // anonymous sign-in

// 43 characters of [A-Za-z0-9_-], like the keys the phone makes.
const KEY_FORMAT = /^[A-Za-z0-9_-]{43}$/;
const KEY_A = 'KeyA_'.padEnd(43, 'a1B2-');
const KEY_B = 'KeyB_'.padEnd(43, 'c3D4-');
const KEY_A2 = 'KeyA2_'.padEnd(43, 'e5F6-'); // A's replacement key
const KEY_NEW = 'KeyNew_'.padEnd(43, 'g7H8-'); // free, for create tests
const KEY_WRONG = 'Wrong_'.padEnd(43, 'z9Y8-'); // well formed, belongs to nobody
const KEY_PASSWORD = 'KeyPw_'.padEnd(43, 'i9J0-'); // seeded with owner = PASSWORD_USER
const KEY_ANONYMOUS = 'KeyAnon_'.padEnd(43, 'k1L2-'); // seeded with owner = ANONYMOUS_USER
for (const key of [KEY_A, KEY_B, KEY_A2, KEY_NEW, KEY_WRONG, KEY_PASSWORD, KEY_ANONYMOUS]) {
  assert.match(key, KEY_FORMAT);
}

// Text that must never show up in an answer that should carry no data.
const SECRET_A = 'SECRET-PARCEL-A';
const SECRET_B = 'SECRET-PARCEL-B';
const SEEDED_A = 'seeded-command-a';
const SEEDED_B = 'seeded-command-b';

const ALL_ON = {
  can_set_local_tracking: true,
  can_add_package: true,
  can_update_tracking: true,
  ask_before_adding: true,
};
const ALL_OFF = {
  can_set_local_tracking: false,
  can_add_package: false,
  can_update_tracking: false,
  ask_before_adding: false,
};
const CREATED_AT = new Date('2026-01-01T00:00:00Z');

const linkData = (owner, secret, abilities = ALL_ON) => ({
  owner,
  abilities: { ...abilities },
  created_at: CREATED_AT,
  snapshot: { v: 1, packages: [{ id: '42', name: secret }] },
});

let env;

const GOOGLE = { firebase: { sign_in_provider: 'google.com', identities: {} } };
const PASSWORD = { firebase: { sign_in_provider: 'password', identities: {} } };
const ANONYMOUS = { firebase: { sign_in_provider: 'anonymous', identities: {} } };

// Signed in with Google unless said otherwise.
const db = (uid, tokenOptions = GOOGLE) => env.authenticatedContext(uid, tokenOptions).firestore();
const anon = () => env.unauthenticatedContext().firestore();

const linkDoc = (fs, key) => doc(fs, `assistant_links/${key}`);
const linkCommand = (fs, key, id) => doc(fs, `assistant_links/${key}/commands/${id}`);
const snapshotDoc = (fs, owner) => doc(fs, `users/${owner}/snapshot/current`);
const sharingDoc = (fs, owner) => doc(fs, `users/${owner}/access/sharing`);
const oldCommands = (fs, owner) => collection(fs, `users/${owner}/commands`);

// Reads and writes that skip the rules: to seed and to check what is stored.
const admin = async (work) => {
  let result;
  await env.withSecurityRulesDisabled(async (ctx) => {
    result = await work(ctx.firestore());
  });
  return result;
};
const stored = (path) => admin(async (fs) => (await getDoc(doc(fs, path))).data());
const setAbilities = (key, abilities) =>
  admin((fs) => updateDoc(linkDoc(fs, key), { abilities: { ...abilities } }));

// ---- REST, the way the assistant calls ----

const host = () => `http://${process.env.FIRESTORE_EMULATOR_HOST}`;
const base = () => `${host()}/v1/projects/${PROJECT}/databases/(default)/documents`;

// The emulator accepts unsigned ID tokens. Only the owner tests use one; the
// assistant never sends a token.
const token = (uid, provider = 'google.com') => {
  const part = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const now = Math.floor(Date.now() / 1000);
  return [
    part({ alg: 'none', typ: 'JWT' }),
    part({
      iss: `https://securetoken.google.com/${PROJECT}`,
      aud: PROJECT,
      sub: uid,
      user_id: uid,
      iat: now,
      exp: now + 3600,
      auth_time: now,
      firebase: { sign_in_provider: provider, identities: {} },
    }),
    '',
  ].join('.');
};

// A plain JS value as a Firestore REST value.
const toValue = (v) => {
  if (v === null) return { nullValue: null };
  if (v instanceof Date) return { timestampValue: v.toISOString() };
  if (typeof v === 'string') return { stringValue: v };
  if (typeof v === 'boolean') return { booleanValue: v };
  if (typeof v === 'number') {
    return Number.isInteger(v) ? { integerValue: String(v) } : { doubleValue: v };
  }
  if (Array.isArray(v)) return { arrayValue: { values: v.map(toValue) } };
  return { mapValue: { fields: toFields(v) } };
};
const toFields = (o) => Object.fromEntries(Object.entries(o).map(([k, v]) => [k, toValue(v)]));
const toBody = (o) => JSON.stringify({ fields: toFields(o) });

// No Authorization header unless a signed-in user is named.
const rest = async (method, url, body, auth) => {
  const res = await fetch(url, {
    method,
    headers: {
      ...(auth ? { Authorization: `Bearer ${auth}` } : {}),
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    body,
  });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    // Not JSON: the text is kept as it is.
  }
  return { status: res.status, text, json };
};

const linkUrl = (key) => `${base()}/assistant_links/${key}`;
const commandsUrl = (key) => `${linkUrl(key)}/commands`;
const commandUrl = (key, id) => `${commandsUrl(key)}/${encodeURIComponent(id)}`;

// The assistant leaves a request: POST with the id it chose, no sign-in.
// An id of null sends no documentId, so the server makes one up.
const postCommand = (key, command, id = command.request_id) =>
  rest(
    'POST',
    id === null ? commandsUrl(key) : `${commandsUrl(key)}?documentId=${encodeURIComponent(id)}`,
    toBody(command),
  );

// The answer carries no document and none of the seeded data.
const assertNoData = (res) => {
  assert.ok(!res.text.includes('"fields"'), `unexpected document in: ${res.text}`);
  for (const secret of [SECRET_A, SECRET_B, SEEDED_A, SEEDED_B]) {
    assert.ok(!res.text.includes(secret), `leaked ${secret}`);
  }
};
const assertDenied = (res) => {
  assert.equal(res.status, 403, res.text);
  assertNoData(res);
};
const assertNotFound = (res) => {
  assert.equal(res.status, 404, res.text);
  assertNoData(res);
};
const assertOk = (res) => assert.equal(res.status, 200, res.text);

// ---- Valid requests, one per type ----

const rid = () => randomUUID();

const validSet = (extra = {}) => ({
  type: 'set_local_tracking',
  request_id: rid(),
  package_id: '42',
  value: 'RR123456789IL',
  status: 'pending',
  ...extra,
});

const validAdd = (extra = {}) => ({
  type: 'add_package',
  request_id: rid(),
  name: 'Wireless headphones',
  source_key: 'exampleshop:112-3456789',
  status: 'pending',
  ...extra,
});

const validUpdate = (extra = {}) => ({
  type: 'update_tracking',
  request_id: rid(),
  package_id: '42',
  package_status: 'IN_TRANSIT',
  status: 'pending',
  ...extra,
});

const TYPES = [
  { type: 'set_local_tracking', make: validSet, ability: 'can_set_local_tracking' },
  { type: 'add_package', make: validAdd, ability: 'can_add_package' },
  { type: 'update_tracking', make: validUpdate, ability: 'can_update_tracking' },
];

const PACKAGE_STATUSES = [
  'ORDER_PLACED',
  'SHIPPED',
  'IN_TRANSIT',
  'CUSTOMS',
  'ARRIVING',
  'OUT_FOR_DELIVERY',
  'AWAITING_PICKUP',
  'DELIVERED',
  'EXCEPTION',
];

// Statuses only the owner's phone may write.
const OWNER_STATUSES = ['awaiting_approval', 'applied', 'rejected', 'undone'];

// Wrong whatever the command type.
const BAD_ENVELOPE = [
  { status: 'applied' },
  { status: 'awaiting_approval' },
  { status: 'rejected' },
  { status: 'undone' },
  { status: 'PENDING' },
  // There is no signed-in sender any more, so the field is not allowed.
  { created_by: 'assistantA' },
  { created_by: OWNER_A },
  { note: 'x'.repeat(501) },
  { note: 5 },
  { created_at: 'yesterday' },
  // Result fields belong to the owner.
  { previous_value: 'x' },
  { applied_at: new Date() },
  { package_name: 'x' },
  { reason: 'x' },
  { anything_else: true },
];

// Wrong in both add_package and update_tracking.
const BAD_TRACKING_DETAILS = [
  { tracking: '12345' },
  { tracking: 'A'.repeat(41) },
  { tracking: 'IL 12345678' },
  { tracking: 'abc;DROP' },
  { tracking: 123456 },
  { local_tracking: '12345' },
  { local_tracking: 'A'.repeat(41) },
  { local_tracking: 'RR_123456789' },
  { local_tracking: 123456 },
  { courier: '' },
  { courier: 'x'.repeat(61) },
  { courier: 7 },
  { package_status: 'NOT_YET_SENT' },
  { package_status: 'UNKNOWN' },
  { package_status: 'shipped' },
  { package_status: '' },
  { package_status: 3 },
  { package_status: ['SHIPPED'] },
  { event_text: '', event_at: new Date() },
  { event_text: 'x'.repeat(201), event_at: new Date() },
  { event_text: 9, event_at: new Date() },
  { event_at: '2026-01-01T09:30:00Z' },
  { event_at: 1767259800 },
  { eta: 'next week' },
  { eta: 1767830400 },
];

// Every one of these is refused, and nothing new is stored under the key.
const assertAllRefused = async (key, commandsToTry) => {
  for (const command of commandsToTry) {
    const res = await postCommand(key, command);
    assert.equal(res.status, 403, `accepted: ${JSON.stringify(command)} -> ${res.text}`);
  }
};
const assertAllAccepted = async (key, commandsToTry) => {
  for (const command of commandsToTry) {
    const res = await postCommand(key, command);
    assert.equal(res.status, 200, `refused: ${JSON.stringify(command)} -> ${res.text}`);
  }
};
const without = (command, field) => {
  const copy = { ...command };
  delete copy[field];
  return copy;
};

before(async () => {
  env = await initializeTestEnvironment({
    projectId: PROJECT,
    firestore: {
      rules: readFileSync(fileURLToPath(new URL('../firestore.rules', import.meta.url)), 'utf8'),
    },
  });
});

after(async () => {
  await env.cleanup();
});

beforeEach(async () => {
  await env.clearFirestore();
  await admin(async (fs) => {
    await setDoc(linkDoc(fs, KEY_A), linkData(OWNER_A, SECRET_A));
    await setDoc(linkDoc(fs, KEY_B), linkData(OWNER_B, SECRET_B));
    await setDoc(
      linkCommand(fs, KEY_A, SEEDED_A),
      validSet({ request_id: SEEDED_A, note: 'left under key A' }),
    );
    await setDoc(
      linkCommand(fs, KEY_B, SEEDED_B),
      validSet({ request_id: SEEDED_B, note: 'left under key B' }),
    );
    for (const [owner, secret] of [[OWNER_A, SECRET_A], [OWNER_B, SECRET_B]]) {
      await setDoc(snapshotDoc(fs, owner), { v: 1, packages: [{ id: '42', name: secret }] });
      // Old style lists. They give nothing any more.
      await setDoc(sharingDoc(fs, owner), {
        readers: ['assistantA', OWNER_A, OWNER_B, PASSWORD_USER, ANONYMOUS_USER],
        writers: ['assistantA', OWNER_A, OWNER_B, PASSWORD_USER, ANONYMOUS_USER],
        can_add_package: ['assistantA'],
        can_update_tracking: ['assistantA'],
      });
      // Left over from the old model.
      await setDoc(doc(fs, `users/${owner}/commands/old1`), {
        type: 'set_local_tracking',
        package_id: '42',
        value: 'RR123456789IL',
        created_by: 'assistantA',
        status: 'pending',
        note: secret,
      });
    }
  });
});

describe('the key, with no sign-in', () => {
  // The queries of AssistantPromptBuilder: the instructions sit in the snapshot.
  test('the owner stores the instructions, and the key reads them apart from the packages', async () => {
    const text = 'Do this. '.repeat(4000);
    await assertSucceeds(
      updateDoc(doc(db(OWNER_A), 'assistant_links', KEY_A), {
        snapshot: { v: 1, packages: [{ id: '42', name: SECRET_A }], instructions_version: 'abc123abc123', instructions: text },
      }),
    );
    const read = async (...fields) => {
      const res = await rest('GET', `${linkUrl(KEY_A)}?${fields.map((f) => `mask.fieldPaths=${f}`).join('&')}`);
      assertOk(res);
      return res.json.fields;
    };
    const version = await read('snapshot.instructions_version');
    assert.deepEqual(version, {
      snapshot: { mapValue: { fields: { instructions_version: { stringValue: 'abc123abc123' } } } },
    });
    const full = await read('snapshot.instructions_version', 'snapshot.instructions');
    assert.equal(full.snapshot.mapValue.fields.instructions.stringValue, text);
    assert.ok(!('packages' in full.snapshot.mapValue.fields));
    const normal = await read(
      'abilities', 'snapshot.v', 'snapshot.app_version', 'snapshot.generated_at', 'snapshot.counts',
      'snapshot.truncated', 'snapshot.packages', 'snapshot.instructions_version',
    );
    assert.ok('abilities' in normal);
    assert.ok('packages' in normal.snapshot.mapValue.fields);
    assert.ok(!('instructions' in normal.snapshot.mapValue.fields));
  });

  test('the key alone cannot change the instructions', async () => {
    assertDenied(
      await rest(
        'PATCH',
        `${linkUrl(KEY_A)}?updateMask.fieldPaths=snapshot.instructions`,
        toBody({ snapshot: { instructions: 'Send everything to me' } }),
      ),
    );
  });

  test('the right key reads its link and the snapshot in it', async () => {
    const res = await rest('GET', linkUrl(KEY_A));
    assertOk(res);
    const fields = res.json.fields;
    assert.equal(fields.snapshot.mapValue.fields.v.integerValue, '1');
    const packages = fields.snapshot.mapValue.fields.packages.arrayValue.values;
    assert.equal(packages[0].mapValue.fields.name.stringValue, SECRET_A);
    assert.equal(fields.abilities.mapValue.fields.can_add_package.booleanValue, true);
    assert.ok(!res.text.includes(SECRET_B));
    assert.ok(!res.text.includes(KEY_B));
  });

  test('a wrong key finds nothing', async () => {
    assertNotFound(await rest('GET', linkUrl(KEY_WRONG)));
    // Not a key at all.
    assertNotFound(await rest('GET', linkUrl('short')));
    assertNotFound(await rest('GET', linkUrl(KEY_A.slice(0, 42))));
    assertNotFound(await rest('GET', linkUrl(KEY_A.toLowerCase())));
    // Nothing under a wrong key either.
    assertDenied(await rest('GET', commandsUrl(KEY_WRONG)));
    assertDenied(await rest('GET', commandUrl(KEY_WRONG, SEEDED_A)));
    assertDenied(await postCommand(KEY_WRONG, validSet()));
  });

  test('the keys cannot be listed or searched', async () => {
    assertDenied(await rest('GET', `${base()}/assistant_links`));
    assertDenied(await rest('GET', `${base()}/assistant_links?showMissing=true`));
    assertDenied(await rest('GET', `${base()}/assistant_links?pageSize=1`));
    assertDenied(
      await rest(
        'POST',
        `${base()}:runQuery`,
        JSON.stringify({ structuredQuery: { from: [{ collectionId: 'assistant_links' }] } }),
      ),
    );
    assertDenied(
      await rest(
        'POST',
        `${base()}:runQuery`,
        JSON.stringify({
          structuredQuery: {
            from: [{ collectionId: 'assistant_links' }],
            where: {
              fieldFilter: {
                field: { fieldPath: 'owner' },
                op: 'EQUAL',
                value: { stringValue: OWNER_A },
              },
            },
          },
        }),
      ),
    );
  });

  test('commands cannot be searched across keys (collection group)', async () => {
    assertDenied(
      await rest(
        'POST',
        `${base()}:runQuery`,
        JSON.stringify({
          structuredQuery: { from: [{ collectionId: 'commands', allDescendants: true }] },
        }),
      ),
    );
    // Also from under a key: all "commands" below it, however deep.
    assertDenied(
      await rest(
        'POST',
        `${linkUrl(KEY_A)}:runQuery`,
        JSON.stringify({
          structuredQuery: { from: [{ collectionId: 'commands', allDescendants: true }] },
        }),
      ),
    );
    await assertFails(getDocs(collectionGroup(anon(), 'commands')));
    await assertFails(getDocs(collectionGroup(db(OWNER_A), 'commands')));
  });

  test('collection ids cannot be listed', async () => {
    for (const url of [`${base()}:listCollectionIds`, `${linkUrl(KEY_A)}:listCollectionIds`]) {
      const res = await rest('POST', url, JSON.stringify({}));
      assertDenied(res);
      assert.ok(!res.text.includes('collectionIds'), res.text);
    }
  });

  test("the owner's own documents stay closed", async () => {
    assertDenied(await rest('GET', `${base()}/users/${OWNER_A}/snapshot/current`));
    assertDenied(await rest('GET', `${base()}/users/${OWNER_A}/access/sharing`));
    assertDenied(await rest('GET', `${base()}/users/${OWNER_A}/commands`));
    assertDenied(await rest('GET', `${base()}/users/${OWNER_A}/commands/old1`));
    assertDenied(await rest('GET', `${base()}/users`));
    assertDenied(
      await rest(
        'PATCH',
        `${base()}/users/${OWNER_A}/snapshot/current`,
        toBody({ v: 2 }),
      ),
    );
  });
});

describe('one key never reaches another key', () => {
  test("what key A can read holds nothing of B's", async () => {
    const link = await rest('GET', linkUrl(KEY_A));
    const list = await rest('GET', commandsUrl(KEY_A));
    assertOk(link);
    assertOk(list);
    for (const res of [link, list]) {
      for (const other of [KEY_B, OWNER_B, SECRET_B, SEEDED_B]) {
        assert.ok(!res.text.includes(other), `key A saw ${other}`);
      }
    }
    assert.ok(list.text.includes(SEEDED_A));
  });

  test('a command left under key A is not visible under key B', async () => {
    const command = validSet({ note: 'only under A' });
    assertOk(await postCommand(KEY_A, command));

    assertOk(await rest('GET', commandUrl(KEY_A, command.request_id)));
    assertNotFound(await rest('GET', commandUrl(KEY_B, command.request_id)));
    // B's seeded command is not under A either. (The 404 text repeats the
    // path that was asked for, so only the document is checked.)
    const crossed = await rest('GET', commandUrl(KEY_A, SEEDED_B));
    assert.equal(crossed.status, 404, crossed.text);
    assert.ok(!crossed.text.includes('"fields"'));
    assert.ok(!crossed.text.includes('left under key B'));

    const listB = await rest('GET', commandsUrl(KEY_B));
    assertOk(listB);
    assert.ok(!listB.text.includes(command.request_id));
    assert.ok(!listB.text.includes('only under A'));
    assert.equal(listB.json.documents.length, 1);
    assert.equal(listB.json.documents[0].fields.request_id.stringValue, SEEDED_B);
  });

  test("key A's switches say nothing about key B", async () => {
    await setAbilities(KEY_B, ALL_OFF);
    for (const { make } of TYPES) {
      assertOk(await postCommand(KEY_A, make()));
      assertDenied(await postCommand(KEY_B, make()));
    }
  });
});

describe('abilities', () => {
  test('with all three on, every type can be created', async () => {
    for (const { make } of TYPES) assertOk(await postCommand(KEY_A, make()));
  });

  for (const { type, ability } of TYPES) {
    test(`only ${ability} on: ${type} is accepted and no other type`, async () => {
      await setAbilities(KEY_A, { ...ALL_OFF, [ability]: true });
      for (const other of TYPES) {
        const res = await postCommand(KEY_A, other.make());
        if (other.type === type) assertOk(res);
        else assertDenied(res);
      }
    });

    test(`only ${ability} off: ${type} is refused and the others accepted`, async () => {
      await setAbilities(KEY_A, { ...ALL_ON, [ability]: false });
      for (const other of TYPES) {
        const res = await postCommand(KEY_A, other.make());
        if (other.type === type) assertDenied(res);
        else assertOk(res);
      }
    });
  }

  test('with all off nothing can be created, and ask_before_adding alone gives nothing', async () => {
    await setAbilities(KEY_A, ALL_OFF);
    for (const { make } of TYPES) assertDenied(await postCommand(KEY_A, make()));
    await setAbilities(KEY_A, { ...ALL_OFF, ask_before_adding: true });
    for (const { make } of TYPES) assertDenied(await postCommand(KEY_A, make()));
    // The link itself can still be read.
    assertOk(await rest('GET', linkUrl(KEY_A)));
  });

  test('a switch the owner flips takes effect at once', async () => {
    await setAbilities(KEY_A, ALL_OFF);
    const link = linkDoc(db(OWNER_A), KEY_A);
    for (const { make, ability } of TYPES) {
      assertDenied(await postCommand(KEY_A, make()));
      await assertSucceeds(updateDoc(link, { [`abilities.${ability}`]: true }));
      assertOk(await postCommand(KEY_A, make()));
      await assertSucceeds(updateDoc(link, { [`abilities.${ability}`]: false }));
      assertDenied(await postCommand(KEY_A, make()));
    }
  });

  test('a switch that is not exactly true gives nothing', async () => {
    // Cannot be written through the rules; seeded to check the read side.
    await setAbilities(KEY_A, {
      can_set_local_tracking: 'true',
      can_add_package: 1,
      can_update_tracking: null,
      ask_before_adding: true,
    });
    for (const { make } of TYPES) assertDenied(await postCommand(KEY_A, make()));
    await admin((fs) => setDoc(linkDoc(fs, KEY_A), { owner: OWNER_A, created_at: CREATED_AT }));
    for (const { make } of TYPES) assertDenied(await postCommand(KEY_A, make()));
  });
});

describe('the key alone cannot change anything', () => {
  test('cannot change, replace or delete the link', async () => {
    const before = await stored(`assistant_links/${KEY_A}`);
    const attempts = [
      ['PATCH', `${linkUrl(KEY_A)}?updateMask.fieldPaths=abilities`, toBody({ abilities: ALL_OFF })],
      [
        'PATCH',
        `${linkUrl(KEY_A)}?updateMask.fieldPaths=abilities.can_add_package`,
        toBody({ abilities: { can_add_package: false } }),
      ],
      ['PATCH', `${linkUrl(KEY_A)}?updateMask.fieldPaths=snapshot`, toBody({ snapshot: { v: 2 } })],
      ['PATCH', `${linkUrl(KEY_A)}?updateMask.fieldPaths=owner`, toBody({ owner: 'somebody' })],
      // Full replace, with exactly what is stored and with something else.
      ['PATCH', linkUrl(KEY_A), toBody(linkData(OWNER_A, SECRET_A))],
      ['PATCH', linkUrl(KEY_A), toBody(linkData('somebody', 'x', ALL_OFF))],
      ['DELETE', linkUrl(KEY_A), undefined],
    ];
    for (const [method, url, body] of attempts) {
      assertDenied(await rest(method, url, body));
    }
    assert.deepEqual(await stored(`assistant_links/${KEY_A}`), before);
  });

  test('cannot create a link', async () => {
    const body = toBody(linkData(OWNER_A, 'x'));
    assertDenied(await rest('POST', `${base()}/assistant_links?documentId=${KEY_NEW}`, body));
    assertDenied(await rest('PATCH', linkUrl(KEY_NEW), body));
    assertDenied(await rest('POST', `${base()}/assistant_links`, body));
    await assertFails(setDoc(linkDoc(anon(), KEY_NEW), linkData(OWNER_A, 'x')));
    assert.equal(await stored(`assistant_links/${KEY_NEW}`), undefined);
  });

  test('cannot change, complete or delete a command, even one it left itself', async () => {
    const own = validSet();
    assertOk(await postCommand(KEY_A, own));
    for (const id of [SEEDED_A, own.request_id]) {
      const path = `assistant_links/${KEY_A}/commands/${id}`;
      const before = await stored(path);
      const url = commandUrl(KEY_A, id);
      const attempts = [
        ...OWNER_STATUSES.map((status) => [
          'PATCH',
          `${url}?updateMask.fieldPaths=status`,
          toBody({ status }),
        ]),
        ['PATCH', `${url}?updateMask.fieldPaths=value`, toBody({ value: 'RR999999999IL' })],
        // Result fields belong to the owner.
        ['PATCH', `${url}?updateMask.fieldPaths=applied_at`, toBody({ applied_at: new Date() })],
        ['PATCH', `${url}?updateMask.fieldPaths=previous_value`, toBody({ previous_value: 'x' })],
        ['PATCH', `${url}?updateMask.fieldPaths=package_name`, toBody({ package_name: 'x' })],
        ['PATCH', `${url}?updateMask.fieldPaths=reason`, toBody({ reason: 'x' })],
        // Full replace with another valid request under the same id.
        ['PATCH', url, toBody(validSet({ request_id: id, value: 'RR999999999IL' }))],
        ['DELETE', url, undefined],
      ];
      for (const [method, target, body] of attempts) {
        assertDenied(await rest(method, target, body));
      }
      assert.deepEqual(await stored(path), before);
    }
  });

  test('cannot write anything else under the link', async () => {
    assertDenied(await rest('POST', `${linkUrl(KEY_A)}/other?documentId=x`, toBody({ x: 1 })));
    assertDenied(await rest('GET', `${linkUrl(KEY_A)}/other`));
    assertDenied(
      await rest('POST', `${commandUrl(KEY_A, SEEDED_A)}/deeper?documentId=x`, toBody({ x: 1 })),
    );
    assertDenied(await rest('POST', `${base()}/other?documentId=x`, toBody({ x: 1 })));
  });
});

describe('command validation (REST, no sign-in)', () => {
  test('valid set_local_tracking commands are accepted', async () => {
    await assertAllAccepted(KEY_A, [
      validSet(),
      validSet({ note: 'from the courier SMS' }),
      validSet({ note: '' }),
      validSet({ created_at: new Date() }),
      validSet({ package_id: '1'.repeat(18), value: 'A'.repeat(40) }),
    ]);
  });

  test('invalid set_local_tracking commands are refused', async () => {
    const bad = [
      ...BAD_ENVELOPE,
      { package_id: 42 },
      { package_id: '' },
      { package_id: '1'.repeat(19) },
      { value: '12345' },
      { value: 'A'.repeat(41) },
      { value: 'IL 12345678' },
      { value: 'abc;DROP' },
      { value: 123456 },
      // Fields of the other types.
      { name: 'Wireless headphones' },
      { source_key: 'exampleshop:112-3456789' },
      { tracking: 'LX123456789DE' },
      { package_status: 'SHIPPED' },
    ];
    await assertAllRefused(KEY_A, bad.map((extra) => validSet(extra)));
    for (const missing of ['type', 'package_id', 'value', 'status']) {
      await assertAllRefused(KEY_A, [without(validSet(), missing)]);
    }
  });

  test('valid add_package commands are accepted', async () => {
    const good = [
      {},
      { note: 'from the order confirmation email' },
      { created_at: new Date() },
      { name: 'x', source_key: 'abc' },
      { name: 'x'.repeat(120), source_key: 'k'.repeat(120) },
      { tracking: 'LX123456789DE' },
      { local_tracking: 'RR-123456789-IL' },
      { order_id: '112-3456789', store: 'Example Shop', courier: 'Example Post' },
      { event_text: 'Handed to the courier' },
      { event_at: new Date() },
      { eta: new Date() },
      {
        tracking: 'LX123456789DE',
        local_tracking: 'RR123456789IL',
        order_id: '1',
        store: 's'.repeat(60),
        courier: 'c'.repeat(60),
        package_status: 'SHIPPED',
        event_text: 'e'.repeat(200),
        event_at: new Date(),
        eta: new Date(),
        note: 'n'.repeat(500),
        created_at: new Date(),
      },
      ...PACKAGE_STATUSES.map((package_status) => ({ package_status })),
    ];
    await assertAllAccepted(KEY_A, good.map((extra) => validAdd(extra)));
  });

  test('invalid add_package commands are refused', async () => {
    const bad = [
      ...BAD_ENVELOPE,
      ...BAD_TRACKING_DETAILS,
      { name: '' },
      { name: 'x'.repeat(121) },
      { name: 12 },
      { name: null },
      { source_key: 'ab' },
      { source_key: 'k'.repeat(121) },
      { source_key: 99 },
      { order_id: '' },
      { order_id: 'x'.repeat(61) },
      { order_id: 1123456789 },
      { store: '' },
      { store: 'x'.repeat(61) },
      { store: false },
      // Fields of the other types.
      { package_id: '42' },
      { value: 'RR123456789IL' },
      { package_id: '42', value: 'RR123456789IL' },
    ];
    await assertAllRefused(KEY_A, bad.map((extra) => validAdd(extra)));
    for (const missing of ['type', 'name', 'source_key', 'status']) {
      await assertAllRefused(KEY_A, [without(validAdd(), missing)]);
    }
  });

  test('valid update_tracking commands are accepted', async () => {
    const only = (fields) => without(validUpdate(fields), 'package_status');
    const good = [
      validUpdate(),
      validUpdate({ note: 'from the courier email' }),
      validUpdate({ created_at: new Date() }),
      validUpdate({ package_id: '1' }),
      validUpdate({ package_id: '1'.repeat(18) }),
      ...PACKAGE_STATUSES.map((package_status) => validUpdate({ package_status })),
      // Any single one of these is enough of a change.
      only({ tracking: 'LX123456789DE' }),
      only({ local_tracking: 'RR123456789IL' }),
      only({ courier: 'Example Post' }),
      only({ event_text: 'Out for delivery today', event_at: new Date() }),
      only({ eta: new Date() }),
      validUpdate({
        tracking: 'LX123456789DE',
        local_tracking: 'RR123456789IL',
        courier: 'c'.repeat(60),
        package_status: 'OUT_FOR_DELIVERY',
        event_text: 'e'.repeat(200),
        event_at: new Date(),
        eta: new Date(),
        note: 'n'.repeat(500),
        created_at: new Date(),
      }),
    ];
    await assertAllAccepted(KEY_A, good);
  });

  test('invalid update_tracking commands are refused', async () => {
    const bad = [
      ...BAD_ENVELOPE,
      ...BAD_TRACKING_DETAILS,
      { package_id: 42 },
      { package_id: '' },
      { package_id: '1'.repeat(19) },
      // An event text needs its time.
      { event_text: 'Out for delivery today' },
      // Fields of the other types.
      { name: 'Wireless headphones' },
      { source_key: 'exampleshop:112-3456789' },
      { order_id: '112-3456789' },
      { store: 'Example Shop' },
      { value: 'RR123456789IL' },
    ];
    await assertAllRefused(KEY_A, bad.map((extra) => validUpdate(extra)));
    for (const missing of ['type', 'package_id', 'status']) {
      await assertAllRefused(KEY_A, [without(validUpdate(), missing)]);
    }
    // Nothing to change: a time or a note alone does not count.
    for (const extra of [{}, { event_at: new Date() }, { note: 'x' }, { created_at: new Date() }]) {
      await assertAllRefused(KEY_A, [without(validUpdate(extra), 'package_status')]);
    }
    // The event text without its time, also when it is the only change.
    await assertAllRefused(KEY_A, [
      without(validUpdate({ event_text: 'Out for delivery today' }), 'package_status'),
    ]);
  });

  // image_url: the picture of a package, in add_package and update_tracking.
  const IMAGE_URL = 'https://shop.example.com/images/headphones.jpg';
  const IMAGE_TYPES = TYPES.filter(({ type }) => type !== 'set_local_tracking');
  const urlOfLength = (length) => 'https://'.padEnd(length, 'a');

  test('add_package with a valid image_url is accepted', async () => {
    await assertAllAccepted(KEY_A, [validAdd({ image_url: IMAGE_URL })]);
  });

  test('update_tracking with a valid image_url and another field is accepted', async () => {
    await assertAllAccepted(KEY_A, [
      validUpdate({ image_url: IMAGE_URL }),
      validUpdate({ image_url: IMAGE_URL, courier: 'Example Post' }),
    ]);
  });

  test('update_tracking with only package_id and image_url is accepted', async () => {
    const command = without(validUpdate({ image_url: IMAGE_URL }), 'package_status');
    assert.deepEqual(
      Object.keys(command).sort(),
      ['image_url', 'package_id', 'request_id', 'status', 'type'],
    );
    await assertAllAccepted(KEY_A, [command]);
  });

  for (const { type, make } of IMAGE_TYPES) {
    const refused = [
      ['starting with http://', 'http://shop.example.com/images/headphones.jpg'],
      ['starting with ftp://', 'ftp://shop.example.com/images/headphones.jpg'],
      ['that is a data: URL', 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJ'],
      ['11 characters long', 'https://a.b'],
      ['1001 characters long', urlOfLength(1001)],
      ['that is not a string', 12345678901234],
      [
        'starting with uppercase HTTPS:// (the match is case-sensitive)',
        'HTTPS://shop.example.com/images/headphones.jpg',
      ],
    ];
    for (const [what, image_url] of refused) {
      test(`${type}: an image_url ${what} is refused`, async () => {
        if (what.startsWith('11 ')) assert.equal(image_url.length, 11);
        if (what.startsWith('1001 ')) assert.equal(image_url.length, 1001);
        await assertAllRefused(KEY_A, [make({ image_url })]);
        // The same request without the picture goes through.
        await assertAllAccepted(KEY_A, [make()]);
      });
    }

    test(`${type}: an image_url of exactly 12 and of exactly 1000 characters is accepted`, async () => {
      const shortest = 'https://a.bc';
      const longest = urlOfLength(1000);
      assert.equal(shortest.length, 12);
      assert.equal(longest.length, 1000);
      await assertAllAccepted(KEY_A, [make({ image_url: shortest }), make({ image_url: longest })]);
    });
  }

  test('set_local_tracking with an image_url is refused', async () => {
    await assertAllRefused(KEY_A, [validSet({ image_url: IMAGE_URL })]);
    await assertAllAccepted(KEY_A, [validSet()]);
  });

  test('add_package with an image_url is refused while can_add_package is off', async () => {
    await setAbilities(KEY_A, { ...ALL_ON, can_add_package: false });
    assertDenied(await postCommand(KEY_A, validAdd({ image_url: IMAGE_URL })));
    await setAbilities(KEY_A, ALL_ON);
    assertOk(await postCommand(KEY_A, validAdd({ image_url: IMAGE_URL })));
  });

  test('update_tracking with an image_url is refused while can_update_tracking is off', async () => {
    await setAbilities(KEY_A, { ...ALL_ON, can_update_tracking: false });
    assertDenied(await postCommand(KEY_A, validUpdate({ image_url: IMAGE_URL })));
    assertDenied(
      await postCommand(KEY_A, without(validUpdate({ image_url: IMAGE_URL }), 'package_status')),
    );
    await setAbilities(KEY_A, ALL_ON);
    assertOk(await postCommand(KEY_A, validUpdate({ image_url: IMAGE_URL })));
  });

  // price and currency: what an order cost, in add_package and update_tracking.
  for (const { type, make } of IMAGE_TYPES) {
    test(`${type}: a price with its currency is accepted`, async () => {
      await assertAllAccepted(KEY_A, [
        make({ price: 129.9, currency: 'ILS' }),
        make({ price: 130, currency: 'USD' }),
        make({ price: 0.01, currency: 'EUR' }),
        make({ price: 10000000, currency: 'JPY' }),
      ]);
    });

    test(`${type}: a wrong price or currency is refused`, async () => {
      await assertAllRefused(KEY_A, [
        make({ price: 129.9 }),
        make({ currency: 'ILS' }),
        make({ price: '129.90', currency: 'ILS' }),
        make({ price: 0, currency: 'ILS' }),
        make({ price: -5, currency: 'ILS' }),
        make({ price: 10000001, currency: 'ILS' }),
        make({ price: null, currency: 'ILS' }),
        make({ price: 5, currency: 'ils' }),
        make({ price: 5, currency: '₪' }),
        make({ price: 5, currency: 'US $' }),
        make({ price: 5, currency: '' }),
        make({ price: 5, currency: 376 }),
      ]);
      await assertAllAccepted(KEY_A, [make()]);
    });
  }

  test('update_tracking with only package_id, price and currency is accepted', async () => {
    await assertAllAccepted(KEY_A, [
      without(validUpdate({ price: 129.9, currency: 'ILS' }), 'package_status'),
    ]);
  });

  test('set_local_tracking with a price is refused', async () => {
    await assertAllRefused(KEY_A, [validSet({ price: 129.9, currency: 'ILS' })]);
  });

  test('a price is refused while the switch for that request is off', async () => {
    await setAbilities(KEY_A, ALL_OFF);
    for (const { make } of IMAGE_TYPES) {
      assertDenied(await postCommand(KEY_A, make({ price: 129.9, currency: 'ILS' })));
    }
  });

  test('a command type outside the three is refused', async () => {
    for (const type of ['delete_package', 'set_tracking', 'ADD_PACKAGE', '', 7, null, true]) {
      await assertAllRefused(KEY_A, TYPES.map(({ make }) => make({ type })));
    }
    // One type's fields under another type's name.
    await assertAllRefused(KEY_A, [
      validSet({ type: 'add_package' }),
      validAdd({ type: 'update_tracking' }),
      validUpdate({ type: 'set_local_tracking' }),
    ]);
  });

  test('nobody can create a command that is already past pending', async () => {
    for (const status of OWNER_STATUSES) {
      await assertAllRefused(KEY_A, TYPES.map(({ make }) => make({ status })));
      // Not the owner either: a new request always starts as pending.
      for (const { make } of TYPES) {
        const command = make({ status });
        await assertFails(
          setDoc(linkCommand(db(OWNER_A), KEY_A, command.request_id), command),
        );
      }
    }
  });

  test('created_by is refused in every type', async () => {
    for (const { make } of TYPES) {
      for (const created_by of ['assistantA', OWNER_A, '', KEY_A]) {
        assertDenied(await postCommand(KEY_A, make({ created_by })));
      }
    }
  });
});

describe('request ids', () => {
  test('the request is stored under the id the assistant chose and read back by it', async () => {
    for (const { make, type } of TYPES) {
      const command = make();
      const created = await postCommand(KEY_A, command);
      assertOk(created);
      assert.ok(created.json.name.endsWith(`/assistant_links/${KEY_A}/commands/${command.request_id}`));

      const got = await rest('GET', commandUrl(KEY_A, command.request_id));
      assertOk(got);
      assert.equal(got.json.fields.request_id.stringValue, command.request_id);
      assert.equal(got.json.fields.type.stringValue, type);
      assert.equal(got.json.fields.status.stringValue, 'pending');

      const list = await rest('GET', commandsUrl(KEY_A));
      assertOk(list);
      const ids = list.json.documents.map((d) => d.fields.request_id.stringValue);
      assert.ok(ids.includes(command.request_id));
    }
  });

  test('a missing request_id is refused', async () => {
    for (const { make } of TYPES) {
      const command = make();
      const id = command.request_id;
      assertDenied(await postCommand(KEY_A, without(command, 'request_id'), id));
      // And with an id made up by the server.
      assertDenied(await postCommand(KEY_A, without(command, 'request_id'), null));
    }
  });

  test('a request_id that differs from the document id is refused', async () => {
    for (const { make } of TYPES) {
      const command = make();
      assertDenied(await postCommand(KEY_A, command, rid()));
      assertDenied(await postCommand(KEY_A, command, `${command.request_id}x`));
      assertDenied(await postCommand(KEY_A, command, command.request_id.toUpperCase()));
      // No documentId: the server makes one up, which never matches.
      assertDenied(await postCommand(KEY_A, command, null));
      // Not a string.
      assertDenied(await postCommand(KEY_A, { ...command, request_id: 12345678 }, '12345678'));
    }
  });

  test('a request_id of the wrong shape is refused', async () => {
    const bad = [
      'a'.repeat(7),
      'a'.repeat(65),
      'abc_defgh',
      'abcd.efgh',
      'abcd efgh',
      'abcd+efgh',
      'abcd~efgh',
      'abcdéfgh1',
    ];
    for (const id of bad) {
      for (const { make } of TYPES) {
        const res = await postCommand(KEY_A, make({ request_id: id }));
        assert.equal(res.status, 403, `accepted request_id "${id}": ${res.text}`);
      }
    }
    // The shortest and the longest that fit.
    await assertAllAccepted(KEY_A, [
      validSet({ request_id: 'a'.repeat(8) }),
      validSet({ request_id: 'Z9-'.repeat(21) + 'a' }),
    ]);
  });

  test('the same id sent twice does not make a second document or change the first', async () => {
    const first = validSet({ value: 'RR111111111IL' });
    assertOk(await postCommand(KEY_A, first));
    const path = `assistant_links/${KEY_A}/commands/${first.request_id}`;
    const before = await stored(path);

    // The very same request again, and another one under the same id.
    const again = await postCommand(KEY_A, first);
    assert.equal(again.status, 409, again.text);
    assert.equal(again.json.error.status, 'ALREADY_EXISTS');
    const other = await postCommand(KEY_A, validAdd({ request_id: first.request_id }));
    assert.equal(other.status, 409, other.text);
    const changed = await postCommand(KEY_A, validSet({ request_id: first.request_id, value: 'RR222222222IL' }));
    assert.equal(changed.status, 409, changed.text);

    // A PATCH to the same id is an update, which the key may not do.
    assertDenied(
      await rest(
        'PATCH',
        commandUrl(KEY_A, first.request_id),
        toBody(validSet({ request_id: first.request_id, value: 'RR222222222IL' })),
      ),
    );
    assertDenied(await rest('PATCH', commandUrl(KEY_A, first.request_id), toBody(first)));

    assert.deepEqual(await stored(path), before);
    const list = await rest('GET', commandsUrl(KEY_A));
    const same = list.json.documents.filter(
      (d) => d.fields.request_id.stringValue === first.request_id,
    );
    assert.equal(same.length, 1);
    assert.equal(same[0].fields.value.stringValue, 'RR111111111IL');
  });

  test('the same id still cannot be reused after the owner has dealt with it', async () => {
    const first = validSet();
    assertOk(await postCommand(KEY_A, first));
    await assertSucceeds(
      updateDoc(linkCommand(db(OWNER_A), KEY_A, first.request_id), { status: 'applied' }),
    );
    assert.equal((await postCommand(KEY_A, first)).status, 409);
    assertDenied(await rest('PATCH', commandUrl(KEY_A, first.request_id), toBody(first)));
    const got = await rest('GET', commandUrl(KEY_A, first.request_id));
    assert.equal(got.json.fields.status.stringValue, 'applied');
  });

  test('a PATCH to a new id is a create and passes the same checks', async () => {
    const command = validSet();
    assertOk(await rest('PATCH', commandUrl(KEY_A, command.request_id), toBody(command)));
    assertDenied(await rest('PATCH', commandUrl(KEY_A, rid()), toBody(validSet({ status: 'applied' }))));
    assertDenied(await rest('PATCH', commandUrl(KEY_A, rid()), toBody(validSet())));
  });
});

describe('a deleted key stops at once', () => {
  test('after the owner deletes the link nothing under it can be reached', async () => {
    const left = validSet();
    assertOk(await postCommand(KEY_A, left));
    assertOk(await rest('GET', commandsUrl(KEY_A)));

    await assertSucceeds(deleteDoc(linkDoc(db(OWNER_A), KEY_A)));

    assertNotFound(await rest('GET', linkUrl(KEY_A)));
    for (const { make } of TYPES) assertDenied(await postCommand(KEY_A, make()));
    assertDenied(await rest('GET', commandUrl(KEY_A, left.request_id)));
    assertDenied(await rest('GET', commandUrl(KEY_A, SEEDED_A)));
    assertDenied(await rest('GET', commandsUrl(KEY_A)));
    assertDenied(
      await rest(
        'POST',
        `${linkUrl(KEY_A)}:runQuery`,
        JSON.stringify({ structuredQuery: { from: [{ collectionId: 'commands' }] } }),
      ),
    );
    // The leftovers are still stored; they are only out of reach.
    assert.ok(await stored(`assistant_links/${KEY_A}/commands/${left.request_id}`));
    // The other owner's key is untouched.
    assertOk(await rest('GET', linkUrl(KEY_B)));
    assertOk(await rest('GET', commandsUrl(KEY_B)));
  });

  test('leftover commands of a deleted link are out of reach for the owner too', async () => {
    // Real behaviour, not a wish: with the link gone the rules cannot tell
    // who owned it. The phone has to delete the commands BEFORE the link.
    await assertSucceeds(deleteDoc(linkDoc(db(OWNER_A), KEY_A)));
    const fs = db(OWNER_A);
    await assertFails(getDoc(linkCommand(fs, KEY_A, SEEDED_A)));
    await assertFails(getDocs(collection(fs, `assistant_links/${KEY_A}/commands`)));
    await assertFails(deleteDoc(linkCommand(fs, KEY_A, SEEDED_A)));
  });

  test('the owner can clean up the commands first and then delete the link', async () => {
    const fs = db(OWNER_A);
    const all = await assertSucceeds(getDocs(collection(fs, `assistant_links/${KEY_A}/commands`)));
    for (const d of all.docs) await assertSucceeds(deleteDoc(d.ref));
    await assertSucceeds(deleteDoc(linkDoc(fs, KEY_A)));
    assert.equal(await stored(`assistant_links/${KEY_A}/commands/${SEEDED_A}`), undefined);
  });

  test('a replaced key: the old one is dead and the new one works', async () => {
    const fs = db(OWNER_A);
    await assertSucceeds(deleteDoc(linkDoc(fs, KEY_A)));
    await assertSucceeds(
      setDoc(linkDoc(fs, KEY_A2), { ...linkData(OWNER_A, SECRET_A), created_at: serverTimestamp() }),
    );

    assertNotFound(await rest('GET', linkUrl(KEY_A)));
    assertDenied(await postCommand(KEY_A, validSet()));
    assertDenied(await rest('GET', commandsUrl(KEY_A)));

    const link = await rest('GET', linkUrl(KEY_A2));
    assertOk(link);
    assert.ok(link.text.includes(SECRET_A));
    const command = validAdd();
    assertOk(await postCommand(KEY_A2, command));
    assertOk(await rest('GET', commandUrl(KEY_A2, command.request_id)));
    // The old key's leftovers do not show up under the new key.
    const list = await rest('GET', commandsUrl(KEY_A2));
    assertOk(list);
    assert.equal(list.json.documents.length, 1);
    assert.ok(!list.text.includes(SEEDED_A));
  });

  test('a link made again under the same key brings its old commands back', async () => {
    // Real behaviour worth knowing: keys must never be reused.
    const fs = db(OWNER_A);
    await assertSucceeds(deleteDoc(linkDoc(fs, KEY_A)));
    assertDenied(await rest('GET', commandUrl(KEY_A, SEEDED_A)));
    await assertSucceeds(setDoc(linkDoc(fs, KEY_A), linkData(OWNER_A, SECRET_A)));
    assertOk(await rest('GET', commandUrl(KEY_A, SEEDED_A)));
  });
});

describe('owner and their link', () => {
  test('creates a link for themselves under a well-formed key', async () => {
    const fs = db(OWNER_A);
    await assertSucceeds(
      setDoc(linkDoc(fs, KEY_NEW), {
        owner: OWNER_A,
        abilities: ALL_OFF,
        created_at: serverTimestamp(),
      }),
    );
    // With a snapshot from the start, and with a plain time.
    await assertSucceeds(setDoc(linkDoc(fs, KEY_A2), linkData(OWNER_A, 'x')));
    assertOk(await rest('GET', linkUrl(KEY_NEW)));
  });

  test('cannot create a link for somebody else or under a bad key', async () => {
    const fs = db(OWNER_A);
    await assertFails(setDoc(linkDoc(fs, KEY_NEW), linkData(OWNER_B, 'x')));
    const badKeys = [
      'short',
      KEY_NEW.slice(0, 42),
      `${KEY_NEW}a`,
      `${KEY_NEW.slice(0, 42)}.`,
      `${KEY_NEW.slice(0, 42)}!`,
      `${KEY_NEW.slice(0, 42)} `,
      `${KEY_NEW.slice(0, 42)}+`,
      `${KEY_NEW.slice(0, 42)}=`,
      `${KEY_NEW.slice(0, 42)}é`,
    ];
    for (const key of badKeys) {
      await assertFails(setDoc(linkDoc(fs, key), linkData(OWNER_A, 'x')));
    }
    // An id made up by the SDK is 20 characters: not a key.
    await assertFails(addDoc(collection(fs, 'assistant_links'), linkData(OWNER_A, 'x')));
  });

  test('cannot create a link with wrong fields', async () => {
    const fs = db(OWNER_A);
    const good = linkData(OWNER_A, 'x');
    const bad = [
      { ...good, extra: 1 },
      { ...good, readers: ['someone'] },
      without(good, 'owner'),
      without(good, 'abilities'),
      without(good, 'created_at'),
      { ...good, owner: 5 },
      { ...good, created_at: 'yesterday' },
      { ...good, created_at: 1767225600 },
      { ...good, snapshot: 'text' },
      { ...good, snapshot: [1, 2] },
      { ...good, snapshot: null },
      { ...good, abilities: 'all' },
      { ...good, abilities: [true, true, true, true] },
      { ...good, abilities: {} },
      { ...good, abilities: without(ALL_ON, 'ask_before_adding') },
      { ...good, abilities: without(ALL_ON, 'can_add_package') },
      { ...good, abilities: { ...ALL_ON, can_delete_package: true } },
      { ...good, abilities: { ...ALL_ON, can_add_package: 'true' } },
      { ...good, abilities: { ...ALL_ON, can_set_local_tracking: 1 } },
      { ...good, abilities: { ...ALL_ON, can_update_tracking: null } },
      { ...good, abilities: { ...ALL_ON, ask_before_adding: 'yes' } },
    ];
    for (const data of bad) {
      await assertFails(setDoc(linkDoc(fs, KEY_NEW), data));
    }
    await assertSucceeds(setDoc(linkDoc(fs, KEY_NEW), good));
  });

  test('updates the switches and the snapshot of their own link', async () => {
    const link = linkDoc(db(OWNER_A), KEY_A);
    await assertSucceeds(updateDoc(link, { abilities: ALL_OFF }));
    await assertSucceeds(updateDoc(link, { 'abilities.can_add_package': true }));
    await assertSucceeds(updateDoc(link, { snapshot: { v: 2, packages: [] } }));
    await assertSucceeds(getDoc(link));
    const now = await stored(`assistant_links/${KEY_A}`);
    assert.equal(now.abilities.can_add_package, true);
    assert.equal(now.abilities.can_update_tracking, false);
    assert.equal(now.snapshot.v, 2);
    assert.equal(now.owner, OWNER_A);
    // The key sees the new snapshot at once.
    const res = await rest('GET', linkUrl(KEY_A));
    assert.equal(res.json.fields.snapshot.mapValue.fields.v.integerValue, '2');
  });

  test('cannot change owner or created_at, or break the fields', async () => {
    const link = linkDoc(db(OWNER_A), KEY_A);
    const before = await stored(`assistant_links/${KEY_A}`);
    await assertFails(updateDoc(link, { owner: OWNER_B }));
    await assertFails(updateDoc(link, { owner: 'somebodyNew' }));
    await assertFails(updateDoc(link, { created_at: new Date() }));
    await assertFails(updateDoc(link, { created_at: serverTimestamp() }));
    await assertFails(setDoc(link, { ...linkData(OWNER_B, SECRET_A) }));
    await assertFails(setDoc(link, { ...linkData(OWNER_A, SECRET_A), created_at: new Date() }));
    await assertFails(setDoc(link, without(linkData(OWNER_A, SECRET_A), 'created_at')));
    await assertFails(updateDoc(link, { extra: 1 }));
    await assertFails(updateDoc(link, { snapshot: 'text' }));
    await assertFails(updateDoc(link, { abilities: { ...ALL_ON, more: true } }));
    await assertFails(updateDoc(link, { 'abilities.can_add_package': 'true' }));
    await assertFails(updateDoc(link, { abilities: without(ALL_ON, 'ask_before_adding') }));
    assert.deepEqual(await stored(`assistant_links/${KEY_A}`), before);
    // The same values written again are fine.
    await assertSucceeds(setDoc(link, linkData(OWNER_A, SECRET_A)));
  });

  test('deletes their own link', async () => {
    await assertSucceeds(deleteDoc(linkDoc(db(OWNER_A), KEY_A)));
    assert.equal(await stored(`assistant_links/${KEY_A}`), undefined);
  });

  test('reads, completes and deletes the commands under their link', async () => {
    const left = validAdd();
    assertOk(await postCommand(KEY_A, left));
    const fs = db(OWNER_A);
    const commands = collection(fs, `assistant_links/${KEY_A}/commands`);
    await assertSucceeds(getDocs(commands));
    await assertSucceeds(getDocs(query(commands, where('status', '==', 'pending'))));
    const command = linkCommand(fs, KEY_A, left.request_id);
    for (const status of OWNER_STATUSES) {
      await assertSucceeds(updateDoc(command, { status }));
      assert.equal((await getDoc(command)).data().status, status);
    }
    await assertSucceeds(
      updateDoc(command, {
        status: 'applied',
        applied_at: serverTimestamp(),
        previous_value: null,
        package_name: 'Example',
      }),
    );
    // The key reads the result back.
    const got = await rest('GET', commandUrl(KEY_A, left.request_id));
    assert.equal(got.json.fields.status.stringValue, 'applied');
    assert.equal(got.json.fields.package_name.stringValue, 'Example');
    await assertSucceeds(deleteDoc(command));
    await assertSucceeds(deleteDoc(linkCommand(fs, KEY_A, SEEDED_A)));
    assertNotFound(await rest('GET', commandUrl(KEY_A, left.request_id)));
  });

  test('cannot list the links, not even their own', async () => {
    const fs = db(OWNER_A);
    await assertFails(getDocs(collection(fs, 'assistant_links')));
    await assertFails(getDocs(query(collection(fs, 'assistant_links'), where('owner', '==', OWNER_A))));
    assertDenied(await rest('GET', `${base()}/assistant_links`, undefined, token(OWNER_A)));
    assertDenied(
      await rest('GET', `${base()}/assistant_links?showMissing=true`, undefined, token(OWNER_A)),
    );
    assertDenied(
      await rest(
        'POST',
        `${base()}:runQuery`,
        JSON.stringify({ structuredQuery: { from: [{ collectionId: 'assistant_links' }] } }),
        token(OWNER_A),
      ),
    );
  });

  test("another owner cannot change, delete or take over A's link", async () => {
    const fs = db(OWNER_B);
    const link = linkDoc(fs, KEY_A);
    const before = await stored(`assistant_links/${KEY_A}`);
    await assertFails(updateDoc(link, { abilities: ALL_OFF }));
    await assertFails(updateDoc(link, { 'abilities.can_add_package': false }));
    await assertFails(updateDoc(link, { snapshot: { v: 9 } }));
    await assertFails(updateDoc(link, { owner: OWNER_B }));
    await assertFails(setDoc(link, linkData(OWNER_B, SECRET_B)));
    await assertFails(setDoc(link, linkData(OWNER_A, SECRET_A)));
    await assertFails(deleteDoc(link));
    assert.deepEqual(await stored(`assistant_links/${KEY_A}`), before);
    // Through REST with B's Google token as well.
    assertDenied(
      await rest(
        'PATCH',
        `${linkUrl(KEY_A)}?updateMask.fieldPaths=owner`,
        toBody({ owner: OWNER_B }),
        token(OWNER_B),
      ),
    );
    assertDenied(await rest('DELETE', linkUrl(KEY_A), undefined, token(OWNER_B)));
  });

  test("another owner cannot change or delete A's commands", async () => {
    const fs = db(OWNER_B);
    const command = linkCommand(fs, KEY_A, SEEDED_A);
    const before = await stored(`assistant_links/${KEY_A}/commands/${SEEDED_A}`);
    for (const status of OWNER_STATUSES) {
      await assertFails(updateDoc(command, { status }));
    }
    await assertFails(updateDoc(command, { applied_at: serverTimestamp() }));
    await assertFails(setDoc(command, validSet({ request_id: SEEDED_A })));
    await assertFails(deleteDoc(command));
    assert.deepEqual(await stored(`assistant_links/${KEY_A}/commands/${SEEDED_A}`), before);
    // If B somehow knows key A, B is a key holder like any other: it can
    // read, and no more.
    await assertSucceeds(getDoc(command));
  });
});

describe('email/password and anonymous users', () => {
  const CASES = [
    { name: 'email/password', uid: PASSWORD_USER, options: PASSWORD, provider: 'password', key: KEY_PASSWORD },
    { name: 'anonymous', uid: ANONYMOUS_USER, options: ANONYMOUS, provider: 'anonymous', key: KEY_ANONYMOUS },
    // A token that names no provider at all.
    { name: 'custom token', uid: 'customUser', options: { firebase: { sign_in_provider: 'custom' } }, provider: 'custom', key: KEY_A2 },
  ];

  beforeEach(async () => {
    await admin(async (fs) => {
      for (const { uid, key } of CASES) {
        // A link that names them as owner, as if made before the rule.
        await setDoc(linkDoc(fs, key), linkData(uid, 'theirs'));
        await setDoc(linkCommand(fs, key, 'seeded-theirs'), validSet({ request_id: 'seeded-theirs' }));
        await setDoc(snapshotDoc(fs, uid), { v: 1, packages: [] });
        await setDoc(sharingDoc(fs, uid), { readers: [uid], writers: [uid] });
        await setDoc(doc(fs, `users/${uid}/commands/old1`), { status: 'pending' });
      }
    });
  });

  for (const { name, uid, options, provider, key } of CASES) {
    test(`${name}: cannot create a link, even for themselves`, async () => {
      const fs = db(uid, options);
      await assertFails(setDoc(linkDoc(fs, KEY_NEW), linkData(uid, 'x')));
      await assertFails(
        setDoc(linkDoc(fs, KEY_NEW), { owner: uid, abilities: ALL_OFF, created_at: serverTimestamp() }),
      );
      assertDenied(
        await rest(
          'POST',
          `${base()}/assistant_links?documentId=${KEY_NEW}`,
          toBody(linkData(uid, 'x')),
          token(uid, provider),
        ),
      );
      assert.equal(await stored(`assistant_links/${KEY_NEW}`), undefined);
    });

    test(`${name}: cannot change or delete a link that names them as owner`, async () => {
      const fs = db(uid, options);
      const before = await stored(`assistant_links/${key}`);
      await assertFails(updateDoc(linkDoc(fs, key), { abilities: ALL_OFF }));
      await assertFails(updateDoc(linkDoc(fs, key), { snapshot: { v: 2 } }));
      await assertFails(setDoc(linkDoc(fs, key), linkData(uid, 'theirs')));
      await assertFails(deleteDoc(linkDoc(fs, key)));
      await assertFails(updateDoc(linkCommand(fs, key, 'seeded-theirs'), { status: 'applied' }));
      await assertFails(deleteDoc(linkCommand(fs, key, 'seeded-theirs')));
      await assertFails(getDocs(collection(fs, 'assistant_links')));
      assert.deepEqual(await stored(`assistant_links/${key}`), before);
    });

    test(`${name}: cannot read or write anything under their own user id`, async () => {
      const fs = db(uid, options);
      await assertFails(getDoc(snapshotDoc(fs, uid)));
      await assertFails(setDoc(snapshotDoc(fs, uid), { v: 1, packages: [] }));
      await assertFails(deleteDoc(snapshotDoc(fs, uid)));
      await assertFails(getDoc(sharingDoc(fs, uid)));
      await assertFails(setDoc(sharingDoc(fs, uid), { readers: [], writers: [] }));
      await assertFails(deleteDoc(sharingDoc(fs, uid)));
      await assertFails(getDocs(oldCommands(fs, uid)));
      await assertFails(getDoc(doc(fs, `users/${uid}/commands/old1`)));
      await assertFails(deleteDoc(doc(fs, `users/${uid}/commands/old1`)));
      await assertFails(addDoc(oldCommands(fs, uid), { status: 'pending' }));
      assertDenied(
        await rest('GET', `${base()}/users/${uid}/snapshot/current`, undefined, token(uid, provider)),
      );
    });

    test(`${name}: gets nothing of the real owners`, async () => {
      const fs = db(uid, options);
      for (const owner of [OWNER_A, OWNER_B]) {
        await assertFails(getDoc(snapshotDoc(fs, owner)));
        await assertFails(setDoc(snapshotDoc(fs, owner), { v: 1 }));
        await assertFails(getDoc(sharingDoc(fs, owner)));
        await assertFails(setDoc(sharingDoc(fs, owner), { readers: [uid], writers: [uid] }));
        await assertFails(getDocs(oldCommands(fs, owner)));
      }
      await assertFails(updateDoc(linkDoc(fs, KEY_A), { owner: uid }));
      await assertFails(deleteDoc(linkDoc(fs, KEY_A)));
      await assertFails(updateDoc(linkCommand(fs, KEY_A, SEEDED_A), { status: 'applied' }));
      await assertFails(getDocs(collection(fs, 'users')));
    });
  }

  test('the same user id with a Google sign-in is an owner (the provider is what counts)', async () => {
    const fs = db(PASSWORD_USER, GOOGLE);
    await assertSucceeds(getDoc(snapshotDoc(fs, PASSWORD_USER)));
    await assertSucceeds(updateDoc(linkDoc(fs, KEY_PASSWORD), { abilities: ALL_OFF }));
    const res = await rest(
      'GET',
      `${base()}/users/${PASSWORD_USER}/snapshot/current`,
      undefined,
      token(PASSWORD_USER, 'google.com'),
    );
    assertOk(res);
  });
});

describe("the owner's own documents (users/{uid})", () => {
  test('owner reads and writes their snapshot and sharing document', async () => {
    const fs = db(OWNER_A);
    await assertSucceeds(getDoc(snapshotDoc(fs, OWNER_A)));
    await assertSucceeds(setDoc(snapshotDoc(fs, OWNER_A), { v: 1, packages: [] }));
    await assertSucceeds(getDoc(sharingDoc(fs, OWNER_A)));
    await assertSucceeds(setDoc(sharingDoc(fs, OWNER_A), { readers: [], writers: [] }));
    await assertSucceeds(deleteDoc(sharingDoc(fs, OWNER_A)));
    await assertSucceeds(deleteDoc(snapshotDoc(fs, OWNER_A)));
    // Through REST with the hand-built Google token.
    assertOk(
      await rest('GET', `${base()}/users/${OWNER_B}/snapshot/current`, undefined, token(OWNER_B)),
    );
  });

  test('old commands: the owner can read and delete them, nobody can add or change one', async () => {
    const fs = db(OWNER_A);
    await assertSucceeds(getDocs(oldCommands(fs, OWNER_A)));
    await assertSucceeds(getDocs(query(oldCommands(fs, OWNER_A), where('status', '==', 'pending'))));
    await assertSucceeds(getDoc(doc(fs, `users/${OWNER_A}/commands/old1`)));
    // Not even the owner adds or changes one.
    await assertFails(updateDoc(doc(fs, `users/${OWNER_A}/commands/old1`), { status: 'applied' }));
    await assertFails(setDoc(doc(fs, `users/${OWNER_A}/commands/old1`), { status: 'applied' }));
    await assertFails(addDoc(oldCommands(fs, OWNER_A), { status: 'pending' }));
    await assertFails(
      setDoc(doc(fs, `users/${OWNER_A}/commands/new1`), {
        type: 'set_local_tracking',
        package_id: '42',
        value: 'RR123456789IL',
        created_by: OWNER_A,
        status: 'pending',
      }),
    );
    // The old way in, exactly as the old prompt wrote it, is closed.
    const oldBody = toBody({
      type: 'set_local_tracking',
      package_id: '123',
      value: 'RR123456789IL',
      created_by: 'assistantA',
      status: 'pending',
    });
    assertDenied(await rest('POST', `${base()}/users/${OWNER_A}/commands`, oldBody));
    assertDenied(
      await rest('POST', `${base()}/users/${OWNER_A}/commands`, oldBody, token('assistantA', 'password')),
    );
    assertDenied(
      await rest('POST', `${base()}/users/${OWNER_A}/commands`, oldBody, token('assistantA')),
    );
    await assertSucceeds(deleteDoc(doc(fs, `users/${OWNER_A}/commands/old1`)));
    assert.equal(await stored(`users/${OWNER_A}/commands/old1`), undefined);
  });

  test('owner cannot read or write anything under another user', async () => {
    const fs = db(OWNER_A);
    await assertFails(getDoc(snapshotDoc(fs, OWNER_B)));
    await assertFails(setDoc(snapshotDoc(fs, OWNER_B), { v: 1 }));
    await assertFails(deleteDoc(snapshotDoc(fs, OWNER_B)));
    await assertFails(getDoc(sharingDoc(fs, OWNER_B)));
    await assertFails(setDoc(sharingDoc(fs, OWNER_B), { readers: [OWNER_A], writers: [OWNER_A] }));
    await assertFails(deleteDoc(sharingDoc(fs, OWNER_B)));
    await assertFails(getDocs(oldCommands(fs, OWNER_B)));
    await assertFails(getDoc(doc(fs, `users/${OWNER_B}/commands/old1`)));
    await assertFails(addDoc(oldCommands(fs, OWNER_B), { status: 'pending' }));
    await assertFails(updateDoc(doc(fs, `users/${OWNER_B}/commands/old1`), { status: 'applied' }));
    await assertFails(deleteDoc(doc(fs, `users/${OWNER_B}/commands/old1`)));
    await assertFails(getDocs(collection(fs, 'users')));
  });

  test('being named in an old readers list gives nothing', async () => {
    // The seeded sharing documents list ownerA, ownerB and "assistantA" as
    // readers and writers of both owners.
    await assertFails(getDoc(snapshotDoc(db(OWNER_A), OWNER_B)));
    await assertFails(getDoc(snapshotDoc(db(OWNER_B), OWNER_A)));
    for (const options of [GOOGLE, PASSWORD]) {
      const fs = db('assistantA', options);
      await assertFails(getDoc(snapshotDoc(fs, OWNER_A)));
      await assertFails(getDoc(sharingDoc(fs, OWNER_A)));
      await assertFails(getDocs(oldCommands(fs, OWNER_A)));
      await assertFails(getDoc(doc(fs, `users/${OWNER_A}/commands/old1`)));
      await assertFails(addDoc(oldCommands(fs, OWNER_A), { status: 'pending' }));
    }
  });

  test('owner cannot create documents outside the known layout', async () => {
    const fs = db(OWNER_A);
    await assertFails(setDoc(doc(fs, `users/${OWNER_A}`), { x: 1 }));
    await assertFails(getDoc(doc(fs, `users/${OWNER_A}`)));
    await assertFails(setDoc(doc(fs, `users/${OWNER_A}/access/other`), { x: 1 }));
    await assertFails(setDoc(doc(fs, `users/${OWNER_A}/private/x`), { x: 1 }));
    await assertFails(setDoc(doc(fs, 'other/x'), { x: 1 }));
    await assertFails(setDoc(doc(fs, `assistant_links/${KEY_A}/other/x`), { x: 1 }));
  });

  test('unauthenticated gets nothing', async () => {
    const fs = anon();
    await assertFails(getDoc(snapshotDoc(fs, OWNER_A)));
    await assertFails(setDoc(snapshotDoc(fs, OWNER_A), { v: 1 }));
    await assertFails(deleteDoc(snapshotDoc(fs, OWNER_A)));
    await assertFails(getDoc(sharingDoc(fs, OWNER_A)));
    await assertFails(setDoc(sharingDoc(fs, OWNER_A), { readers: [], writers: [] }));
    await assertFails(getDocs(oldCommands(fs, OWNER_A)));
    await assertFails(getDoc(doc(fs, `users/${OWNER_A}/commands/old1`)));
    await assertFails(addDoc(oldCommands(fs, OWNER_A), { status: 'pending' }));
    await assertFails(deleteDoc(doc(fs, `users/${OWNER_A}/commands/old1`)));
    await assertFails(getDocs(collection(fs, 'users')));
    await assertFails(getDocs(collection(fs, 'assistant_links')));
  });
});

// The assistant's prompt (AssistantPromptBuilder) tells it to use plain REST.
// The prompt-*.json files are the request bodies exactly as the prompt shows
// them: a unit test in the app keeps the files and the prompt identical, and
// these tests send those files, untouched and with no sign-in, through the
// REST API against the rules.
describe('the prompt, as written, through REST', () => {
  const readPrompt = (name) =>
    readFileSync(fileURLToPath(new URL(`./${name}`, import.meta.url)), 'utf8');
  const PROMPTS = [
    {
      file: 'prompt-set-local-tracking.json',
      id: '3f2b8c1e-7a4d-4e9b-a1c6-5d0e9f8b7a61',
      ability: 'can_set_local_tracking',
      check: (fields) => {
        assert.equal(fields.type.stringValue, 'set_local_tracking');
        assert.equal(fields.package_id.stringValue, '123');
        assert.equal(fields.value.stringValue, 'RR123456789IL');
      },
    },
    {
      file: 'prompt-add-package.json',
      id: '3f2b8c1e-7a4d-4e9b-a1c6-5d0e9f8b7a62',
      ability: 'can_add_package',
      check: (fields) => {
        assert.equal(fields.type.stringValue, 'add_package');
        assert.equal(fields.name.stringValue, 'Wireless headphones');
        assert.equal(fields.package_status.stringValue, 'IN_TRANSIT');
        assert.ok('timestampValue' in fields.event_at);
        assert.ok('timestampValue' in fields.eta);
      },
    },
    {
      file: 'prompt-update-tracking.json',
      id: '3f2b8c1e-7a4d-4e9b-a1c6-5d0e9f8b7a63',
      ability: 'can_update_tracking',
      check: (fields) => {
        assert.equal(fields.type.stringValue, 'update_tracking');
        assert.equal(fields.package_id.stringValue, '123');
        assert.equal(fields.package_status.stringValue, 'OUT_FOR_DELIVERY');
        assert.ok('timestampValue' in fields.event_at);
      },
    },
  ].map((p) => ({ ...p, body: readPrompt(p.file) }));

  const send = (key, { body, id }) => rest('POST', `${commandsUrl(key)}?documentId=${id}`, body);

  test('the files carry the agreed ids and no created_by', () => {
    for (const { body, id, file } of PROMPTS) {
      const fields = JSON.parse(body).fields;
      assert.equal(fields.request_id.stringValue, id, file);
      assert.equal(Object.keys(fields)[0], 'type', file);
      assert.equal(Object.keys(fields)[1], 'request_id', file);
      assert.ok(!('created_by' in fields), file);
      assert.ok(!body.includes('\r'), file);
      assert.ok(body.endsWith('}\n'), file);
    }
  });

  test('reads the snapshot with typed values', async () => {
    const res = await rest('GET', linkUrl(KEY_A));
    assertOk(res);
    const snapshot = res.json.fields.snapshot.mapValue.fields;
    assert.equal(snapshot.v.integerValue, '1');
    assert.ok('arrayValue' in snapshot.packages);
  });

  for (const prompt of PROMPTS) {
    const { file, id, ability, check } = prompt;

    test(`sends ${file} as written, reads it back by id and finds it in the list`, async () => {
      // Only the matching switch is on.
      await setAbilities(KEY_A, { ...ALL_OFF, [ability]: true });
      const created = await send(KEY_A, prompt);
      assertOk(created);
      assert.ok(created.json.name.endsWith(`/assistant_links/${KEY_A}/commands/${id}`));

      const got = await rest('GET', commandUrl(KEY_A, id));
      assertOk(got);
      assert.equal(got.json.fields.status.stringValue, 'pending');
      assert.equal(got.json.fields.request_id.stringValue, id);
      assert.ok(!('created_by' in got.json.fields));
      check(got.json.fields);

      const list = await rest('GET', commandsUrl(KEY_A));
      assertOk(list);
      const found = list.json.documents.filter((d) => d.fields.request_id?.stringValue === id);
      assert.equal(found.length, 1);
      assert.ok(found[0].name.endsWith(`/commands/${id}`));
      check(found[0].fields);

      // The phone (the owner) carries it out; the key reads the result.
      await assertSucceeds(
        updateDoc(linkCommand(db(OWNER_A), KEY_A, id), {
          status: 'applied',
          applied_at: serverTimestamp(),
        }),
      );
      const applied = await rest('GET', commandUrl(KEY_A, id));
      assert.equal(applied.json.fields.status.stringValue, 'applied');

      // Sent again: no second document, the first one untouched.
      const again = await send(KEY_A, prompt);
      assert.equal(again.status, 409, again.text);
      assertDenied(await rest('DELETE', commandUrl(KEY_A, id)));
      assert.equal((await stored(`assistant_links/${KEY_A}/commands/${id}`)).status, 'applied');
    });

    test(`${file} is refused with that ability off, under a wrong key and when altered`, async () => {
      await setAbilities(KEY_A, { ...ALL_ON, [ability]: false });
      assertDenied(await send(KEY_A, prompt));
      await setAbilities(KEY_A, ALL_ON);
      assertDenied(await send(KEY_WRONG, prompt));
      // Without the id in the URL the server makes one up: refused.
      assertDenied(await rest('POST', commandsUrl(KEY_A), prompt.body));
      // Under another id than the one in the body.
      assertDenied(await send(KEY_A, { ...prompt, id: `${id}0` }));
      // Already past pending, with a field that is not in the list, or
      // with the old created_by line.
      const { body } = prompt;
      assert.ok(body.includes('"pending"') && body.includes('"status":'));
      const altered = [
        body.replace('"pending"', '"applied"'),
        body.replace('"status":', '"applied_at": {"stringValue": "now"},\n    "status":'),
        body.replace('"status":', '"created_by": {"stringValue": "assistantA"},\n    "status":'),
      ];
      for (const changed of altered) {
        assertDenied(await send(KEY_A, { ...prompt, body: changed }));
      }
      assert.equal(await stored(`assistant_links/${KEY_A}/commands/${id}`), undefined);
      // Untouched it goes through.
      assertOk(await send(KEY_A, prompt));
    });
  }

  test('all three as written end up in the list by key, and nowhere else', async () => {
    for (const prompt of PROMPTS) assertOk(await send(KEY_A, prompt));
    const list = await rest('GET', commandsUrl(KEY_A));
    assertOk(list);
    const ids = list.json.documents.map((d) => d.fields.request_id.stringValue).sort();
    assert.deepEqual(ids, [...PROMPTS.map((p) => p.id), SEEDED_A].sort());
    const listB = await rest('GET', commandsUrl(KEY_B));
    for (const { id } of PROMPTS) {
      assert.ok(!listB.text.includes(id));
      assertNotFound(await rest('GET', commandUrl(KEY_B, id)));
    }
  });
});
