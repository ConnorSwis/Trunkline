# Access protocol v1

A customer's program asks the provider of its line for service. Secure stream, port 7443, framing as in README.md.

## Finding the provider

A computer behind a home router reads `trunkline.provision().line` = `{state, wan, gateway, portal}`; a computer wired
to the access network has `portal` on its interface. `portal` is the access router's portal
(`https://name/...`); the host part is the sign-in name. A restricted line can always reach that host, the router's
DNS and the registry. The connection is made with `secure.connect(host, 7443)`, so the provider must hold a
certificate for the name. A password is never sent to an address without one.

**Which line it is** is never taken from the customer: the provider calls `router.device(<source address of
the connection>)` for every request.

`require("trunkline.line")` and the program `line` are a client.

## Messages, in order

`hello` first; `challenge` and `proof` (or `register`) to sign in; then the others in any order.

| op | request fields | reply fields |
|---|---|---|
| hello | client: string | provider: string, server: string, line: string, session: string, terms?: string, register: boolean, guests: boolean |
| challenge | account: string 1..32 `[A-Za-z0-9_-]` | account, nonce: 32 hex, salt: 32 hex, iterations: integer |
| proof | account, proof: 64 hex | account |
| register (only when hello.register) | account, salt: 32 hex, verifier: 64 hex, iterations: integer 1..50000 | account |
| offer | | plans: list of {plan: string, name: string, price: integer, downRate, upRate: bytes/s (0 none), bytes: integer (0 unlimited), seconds: integer (0 no end), data, voice, text: boolean}, balance?: integer |
| activate | plan: string, order: 1..32 hex | status fields, order |
| renew | plan?: string (the current one), order | status fields, order |
| status | | line, session, active: boolean, plan?, remaining?: bytes (-1 no limit), until?: wall ms (0 never), downRate?, upRate?, data?, voice?, text?, balance? |
| release | | line, released: true |

`verifier` = PBKDF2-HMAC-SHA256(password, salt, iterations). `proof` = HMAC-SHA256(verifier,
"trunkline-auth-v1\naccess\n<sign-in name>\n<account>\n<nonce>"): `auth.respond` and `auth.register` compute both.

`order` names one purchase. Sending it again (also over a new connection) never buys twice; `activate` with another
plan under the same order is `conflict`. `activate` of another plan replaces what was there; the same plan, and `renew`,
add to what is left.

## Times

Reply within 10 s (20 s for activate and renew). The server closes after 60 s of silence or 40 requests. A nonce is
good once, for 60 s. Service lasts as installed, also while the provider is off.

## Error codes

bad_request, unsupported_version, unknown_op, no_line (the source is not a line of this router), not_found (account,
or nothing to release), denied, expired (nonce), rate_limited (5 proofs in 5 minutes per line and account),
conflict, unknown_plan, no_funds, line_mismatch, limit, unavailable (router or provider not ready), pending (the order
is kept and will be installed; send it again later).

## Examples

`activate`, good:

    {"v":1,"op":"activate","id":"a3f0","plan":"home","order":"9c1e44d20b7a11f0"}
    {"v":1,"id":"a3f0","ok":true,"order":"9c1e44d20b7a11f0","line":"t:5b0c","session":"4f1d0a9e7c3b2211","active":true,"plan":"home","remaining":-1,"until":1798416000000,"data":true,"voice":true,"text":true,"balance":15}

Bad, no `order` (answered bad_request):

    {"v":1,"op":"activate","id":"a3f0","plan":"home"}

Bad, another version (answered unsupported_version):

    {"v":2,"op":"activate","id":"a3f0","plan":"home","order":"9c1e44d20b7a11f0"}

`proof`, good: `{"v":1,"op":"proof","id":"2","account":"sam","proof":"<64 hex>"}`. Bad: a `password` field instead of
`proof` (denied); a proof for a nonce already used (expired).
