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
| `settings`   | `{ displayName, largeView, viewSize, binDays }`, see below        |

In `settings`, `binDays` is 0, 7 or 30 and `viewSize` is 14, 16, 18, 21 or 24. `viewSize` is missing in files from before it existed; it then stands for 24 if `largeView` is true, else 18. A writer always writes both, with `largeView` true if `viewSize` is above 18, so that older readers get the nearest they have.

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
- A missing field (other than `viewSize`), a wrong type, an unknown `origin`, `kind`, tombstone kind, `binDays` or `viewSize`, or a key `__proto__` in `items` or `links` rejects the whole file.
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

`vectors/backup-restore.json` is an array of `{ name, now, device, backup, expected }`. Restoring the payload `backup` at the time `now` (ms) into a device that holds `device` must give `expected`. `apps/web/src/lib/tomu/restore.ts` is the reference.

The rules apply in this order:

1. A document with a `dropped` tombstone on the device is skipped, with its outbox entries.
2. A file never deletes. No `drop` from the file is applied or sent. A deletion is unsent if the file marks the list as deleted (a `dropped` tombstone, or a list state with `dropped` true) and also holds an outbox entry for it, or an `unlink` naming it. All entries of that id and those `unlink`s are skipped, the ids in their `seen` are taken out of `removed` of that label's state in the file, and the file's tombstone is not taken over.
3. A list state of the file with `dropped` true is skipped as a whole.
4. A document the device has no record of is added with the file's fields and state, `lastSeq` 0, `missing` and `full` false, not in the wastebin. A `forgotten` tombstone for it is removed. New documents that are not labels (lists, and those of unknown kind) go above everything on the device: sorted by the file's `rank`, then `id`, they get `min - count` to `min - 1`, where `count` is their number and `min` the smallest `rank` of any record on the device. On a device without records they get `0` to `count - 1`. New labels get rank 0.
5. A record of unknown kind (still loading) takes the file's kind, state and `key`, with `lastSeq` 0 and `missing` false. Rule 6 applies to it too.
6. A record the device has keeps its content, title and `rank`. Its `origin` moves up (`own` over `link` over `label`), except on the word of a document of the file that is `own` and empty (unknown kind, or a label that is not initialised): an own record without content changes nothing. Private labels it lacks are added, the folder is set if it has none, and it leaves the wastebin.
7. A tombstone of the file is taken over only for an id with no record (also none added now) and no tombstone on the device, and not for an unsent deletion.
8. In the file's order: an outbox entry the device already has (same `doc` and `env.id`) is skipped. So is one that no known key opens, if the device or the file has a record for its `doc`. The others are appended to the outbox and, where there is a record, applied to its state. An entry for a document with no record anywhere is appended unopened.
9. Private labels and folders merge by id and the device's names win. A label of the device without a key that the file also holds gets one: that of the device's own, uninitialised label record with its id (an interrupted share), else the file's.
10. A private label is shared, and goes, if after rule 8 the device or the file has an initialised label document with its id, or a record with its id whose `origin` is not `own`. It is removed from every record that has it, also one still loading. A list that loses it and is not a member of the shared label (neither in the device's record after rule 8 nor in the file's state) is listed in `unassigned`, with the list's title and the label's name. An own record without content changes nothing.
11. `displayName`, `viewSize` and `binDays` are taken from the file if the device is not onboarded. An onboarded device only takes `displayName`, and only if it has none. An empty `displayName` of the file never replaces a name. `onboarded` never changes.
12. The clock observes every stamp in every state of the file (also of documents that are skipped or whose content is not taken) and the `ts` of every op applied in rule 8. No new ops are written. `added` is the number of documents added by rule 4 that are lists after rule 8.

**Ops.** The vectors hold real envelopes. Before planning, decrypt each entry of `backup.outbox` with the key of the record with its `doc`, in `backup.docs` or in `device.docs`; either one that opens it will do. The result (op by op id) is what "a known key opens" means above. A `link` entry of the outbox also has to remember its list, so that it is not sent before that list is created; the vectors do not show this.

**Format.** `backup` is a payload as above. `device` has the same six fields with these differences: a document also has `lastSeq`, `missing`, `full` and `binUntil` (`null`: not in the wastebin), a label's `key` may be `null` (a label from before labels had keys), and `settings` is `{ displayName, viewSize, binDays, onboarded, clockLast }`. Vectors from before `viewSize` have `largeView` in its place, `true` for 24 and `false` for 18. States have the payload's shape, without `seen`; a client that keeps applied op ids starts these vectors with none. `expected` has `docs`, `outbox`, `tombstones`, `labels` and `folders` in the shape of `device`, `settings` without `clockLast`, `unassigned` (`{ list, label }`, title and name), `added` and `clockLast`.

**Clock.** `clockLast` is the largest of `device.settings.clockLast` and every observed `ts` that is at most `now + 86400000` (24 h). Later ones are ignored, and `now` itself is not observed.

**Comparing.** `outbox` is in send order and must match exactly. The order of `docs`, `tombstones`, `labels`, `folders` and `unassigned` does not matter, nor does the order inside a document's `labels` or a label state's `removed`. Every field is written, `null` included, and no other field may differ.

**Twice.** Restoring the same file into the result changes nothing (`added` is 0; `unassigned` may name lists again).
