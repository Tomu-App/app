# Protocol

Files here are shared by every Tomu client. The reference implementation is `packages/shared` (`@tomu/shared`), the web app and the server use it.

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
