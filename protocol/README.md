# Protocol

Files here are shared by every Tomu client. The reference implementation is `packages/shared` (`@tomu/shared`), the web app and the server use it.

## Test vectors

`vectors/aes-gcm.json` is an array of fixed encryption test vectors. Each client's tests read this file. This section is normative.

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

Never regenerate or change existing vectors. Add new ones.
