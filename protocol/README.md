# Protocol

Files here are shared by every Tomu client. The reference implementation is `packages/shared` (`@tomu/shared`), the web app and the server use it.

## Backup file

One encrypted file holds everything a device needs to get its lists back. `packages/shared/src/backup.ts` is the reference. The file name is `tomu-backup-YYYY-MM-DD.tomu`, with the local date.

### Envelope

The file is a JSON object:

```json
{
  "format": "tomu-backup",
  "version": 1,
  "kdf": { "name": "PBKDF2-HMAC-SHA256", "iterations": 600000, "salt": "S" },
  "nonce": "N",
  "content": "C"
}
```

`S` is 16 random bytes, `N` is 12 random bytes, `C` is the AES-256-GCM ciphertext followed by the 128 bit tag, all base64url without padding. Writers use 600,000 iterations.

- **Password:** normalised to NFC, then UTF-8, never trimmed. When saving it needs at least 8 UTF-16 code units after NFC. An empty password is a wrong password.
- **Key:** PBKDF2-HMAC-SHA256 of the password bytes with the salt and the iteration count, 32 bytes.
- **AAD:** exactly the UTF-8 of `tomu-backup:1:PBKDF2-HMAC-SHA256:<iterations>:<S>:<N>`, with `S` and `N` as written in the file and `<iterations>` as a plain integer.
- **Plaintext:** the payload as UTF-8 JSON.

A reader checks in this order and reports the first failure:

| Check                                                                                          | Result           |
| ---------------------------------------------------------------------------------------------- | ---------------- |
| The file is at most 64 MiB (67,108,864 bytes). Writers refuse to write a larger one            | `too_large`      |
| It is a JSON object with `format` `"tomu-backup"`                                              | `not_backup`     |
| `version` is not an integer above 1                                                            | `newer_version`  |
| `version` is 1, the KDF name is known, the iterations are an integer from 600,000 to 5,000,000 | `damaged`        |
| `salt` and `nonce` decode to 16 and 12 bytes, `content` is base64url                           | `damaged`        |
| The password is not empty and the content decrypts                                             | `wrong_password` |
| The plaintext is valid UTF-8 JSON and a valid payload                                          | `damaged`        |

Everything up to the password is checked before any key is derived.

Turning the file's bytes into text drops one leading byte order mark, as a browser's `File.text()` does. A mark still in the text is `not_backup`. A mark at the start of the decrypted payload is skipped.

Numbers, in the envelope and in the payload, are JSON numbers read as IEEE 754 doubles and judged by value, not by spelling: `"version": 1.0` and `"iterations": 6e5` open, and `"version": 2.0` is `newer_version`. The AAD always has the plain integers.

### Payload

```
{ docs, outbox, tombstones, labels, folders, settings }
```

| Field        | Content                                                           |
| ------------ | ----------------------------------------------------------------- |
| `docs`       | `{ id, key, origin, created, kind, state, labels, folder, rank }` |
| `outbox`     | Unsent ops in send order: `{ doc, env: { id, n, c } }`            |
| `tombstones` | `{ id, kind }`, `kind` is `"dropped"` or `"forgotten"`            |
| `labels`     | Private labels: `{ id, name, key }`                               |
| `folders`    | `{ id, name }`                                                    |
| `settings`   | `{ displayName, largeView, binDays }`, `binDays` is 0, 7 or 30    |

In a document, `origin` is `"own"`, `"link"` or `"label"`, `created` says whether the server knows it, `labels` holds private label ids, `folder` is a folder id or `null`, and `rank` is an integer (smaller is higher up).
`kind` is `"list"`, `"label"` or `null` (not loaded yet, then `state` is `null` too).

A stamp is `{ ts, c, id }`: `ts` is a whole number from 0 to 2^53-1, `c` (the client id) and `id` (the op id) are any string.

- List state: `{ initialized, title, titleStamp, dropped, items }`. `items` maps an item id to `{ text, textStamp, checked, checkedStamp, created, pos, posStamp, deleted }`.
- Label state: `{ initialized, name, nameStamp, owner, ownerStamp, links, removed }`. `links` maps a link op id to `{ list, key, stamp }`, `removed` is an array of link op ids.

Stamps, `created` of an item and `pos` may be `null`, but every field is always written. A state holds no applied op ids (`seen`). The file also holds no client id, no `lastSeq`, no wastebin deadlines and no `missing` or `full` flags.

### Reader rules for the payload

- Unknown fields are ignored.
- Document and label ids (also every entry of a document's `labels`) and op ids (`env.id`, keys of `links`, `removed`) are 22 characters base64url, keys 43. A document's `folder` is `null` or a non-empty string, a folder's `id` a non-empty string.
- Item ids are UUIDs as in ops: 8-4-4-4-12 hex digits in either case, the version digit 1 to 8 and the variant digit 8, 9, a or b, or else the nil UUID or `ffffffff-ffff-ffff-ffff-ffffffffffff` (lower case only).
- An outbox `env` has `id`, `n` (16 base64url characters) and `c` (a non-empty string of base64url characters).
- `rank` is a whole number from -(2^53-1) to 2^53-1.
- A missing field, a wrong type, an unknown `origin`, `kind`, tombstone kind or `binDays`, or a key `__proto__` in `items` or `links` rejects the whole file.
- A duplicate id rejects the whole file: two documents, tombstones, labels or folders with the same id, or two outbox entries with the same `doc` and `env.id`. `removed` and the `labels` of a document are sets, a repeated value there does no harm.
- A folder or private label id that points nowhere is dropped.
- Texts may be empty. The length limits of ops do not apply.

## Test vectors

Every file in `vectors/` is normative: a client must give exactly the listed results. Each client's tests read these files. Never regenerate or change existing vectors. Add new ones.

### Encryption

`vectors/aes-gcm.json` is an array of fixed encryption test vectors.

| Field       | Content                                                        |
| ----------- | -------------------------------------------------------------- |
| `docId`     | Document id, 22 characters base64url                           |
| `key`       | AES-256 key, 32 bytes as 43 characters base64url               |
| `opId`      | Op id, 22 characters base64url                                 |
| `nonce`     | GCM nonce, 12 bytes as 16 characters base64url                 |
| `op`        | The op as a JSON object                                        |
| `plaintext` | The exact string that is encrypted, as UTF-8                   |
| `envelope`  | What the server stores: `id` (the op id), `n` (the nonce), `c` |

Base64url is always without padding. `envelope.c` is the AES-GCM ciphertext followed by the 128 bit tag.

- Encrypting `plaintext` with `key`, `nonce` and AAD `docId + ":" + opId` must give exactly `envelope.c`.
- Decrypting `envelope` must give `plaintext`, which must parse to `op` and pass the op schema (`packages/shared/src/schemas/ops.ts`).
- JSON key order and formatting of an op are not part of the protocol. Implementations only need to produce valid JSON and read any key order.

### Ops

`vectors/ops.json` is an array. It fixes which ops a client accepts.

| Field  | Content                                                                               |
| ------ | ------------------------------------------------------------------------------------- |
| `name` | What the case shows                                                                   |
| `json` | The raw JSON text of one op, kept as a string so that number forms like `1e3` remain  |
| `kind` | `"list"`, `"label"`, `"both"` (valid in either kind of document) or `null` (rejected) |

Parsing `json` and validating it (`listOpSchema`, `labelOpSchema`) must give `kind`. Unknown extra fields do not make an op invalid.
Length limits count UTF-16 code units, so an emoji outside the Basic Multilingual Plane counts as two.

### Ordering keys

`vectors/order.json` is an object with two arrays.

| Field        | Content                                                                                            |
| ------------ | -------------------------------------------------------------------------------------------------- |
| `keyBetween` | `{ a, b, key }`: the key between `a` and `b` is exactly `key`. `null` in `a` or `b` is an open end |
| `spreadKeys` | `{ n, keys }`: spreading `n` keys gives exactly `keys`                                             |

### Share links

`vectors/links.json` is an object with two arrays.

| Field   | Content                                                                                    |
| ------- | ------------------------------------------------------------------------------------------ |
| `build` | `{ docId, key, link }`: building the link for `docId` and `key` gives `link`               |
| `parse` | `{ input, result }`: parsing the pasted `input` gives `result`, `{ docId, key }` or `null` |

### List merging

`vectors/merge-list.json` is an array of scenarios.

| Field       | Content                                                                           |
| ----------- | --------------------------------------------------------------------------------- |
| `name`      | What the scenario shows                                                           |
| `ops`       | `{ id, op }`: the op id and the op as a JSON object                               |
| `orders`    | Arrival orders, each a list of indexes into `ops`                                 |
| `view`      | What the UI shows: `{ title, dropped, items }`, each item `{ id, text, checked }` |
| `itemOrder` | Ids of the visible entries in global order. Ticking and `drop` do not change it   |

Applying the ops in every one of the `orders` must give `view` and `itemOrder`. Applying an op again must change nothing.

### Label merging

`vectors/merge-label.json` is an array of scenarios. `name`, `ops` and `orders` are as for lists, with the same rules.

| Field         | Content                                                                                                                               |
| ------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| `initialized` | Whether an `init` op is among the ops                                                                                                 |
| `name_`       | The label's name (`name` is the name of the scenario)                                                                                 |
| `owner`       | The label's owner                                                                                                                     |
| `members`     | Lists in the label: `listId` to `listKey`                                                                                             |
| `live`        | For each list named by a `link` or `unlink`: its live link op ids, sorted by code unit. An `unlink` written now names these in `seen` |

### Entry text

`vectors/clean-text.json` is an array of `{ input, output }`. Cleaning the typed text `input` of one entry (`cleanMultiline` in `apps/web/src/lib/tomu/items.ts`) must give `output`.

### Backup files

`vectors/backup.json` is an array of `{ name, password, file }` with either `payload` or `error`. `file` is the whole text of a backup file. Opening it with `password` must give `payload`, or fail with `error`: `"not_backup"`, `"newer_version"`, `"wrong_password"` or `"damaged"`. The decomposed password is written with an escape (`\u0308`), so no editor normalises it away. `too_large` has no vector.

### Restoring a backup

`vectors/backup-restore.json` is an array of `{ name, now, device, backup, expected }`. `device` holds what a device has stored (`docs`, `outbox`, `tombstones`, `labels`, `folders`, `settings`), `backup` is a payload and `now` is the time of the restore in ms. Restoring must give `expected`: the device's `docs`, `outbox`, `tombstones`, `labels`, `folders` and `settings` afterwards, `unassigned` (lists that lost a label), `added` (how many lists are new) and `clockLast` (the clock).
