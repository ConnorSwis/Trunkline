# Certificates, secure streams, signed statements

Only JDK cryptography is used (`javax.net.ssl`, `java.security`). Times are UTC epoch milliseconds. Who vouches for a
site: [TRUST.md](../TRUST.md). What is and is not protected: [SECURITY.md](../SECURITY.md).

## 1. Site certificates
- A domain's owner key is its Ed25519 key in the registry (`info` returns `pub`). A **site certificate** is an X.509 v3
  certificate for a separate Ed25519 site key, signed by the owner key of the registered domain. SAN dNSName: the
  exact host, or `*.<registered domain>`; it must be the registered domain or below it. Valid at most 30 days.
  X.509 is encoded with a small DER writer and always parsed and verified by the JDK.
- The domain key never has to be on the web server: `cert` writes `/.trunkline/certs/<host>.cert`
  (`{cert=hex DER, key=hex seed, host, expires}`), which may be carried on a disk. Where the domain key is present,
  `service` renews with less than a third of the life left.
- A client fetches `pub` for the registered domain from the registry (anycast 10.255.0.53, whose address cannot be forged),
  caches it 5 minutes, and accepts a certificate only if that key signed it, the host matches and it is in date. No
  other root exists, and there is no "continue anyway". A transferred domain invalidates its old certificates.

## 2. Secure streams
- TLS 1.3 only, through `SSLEngine` over a Trunkline stream; suites and groups are the JDK defaults for 1.3. No client certificates,
  no early data. At most 64 secure streams per host and 1024 per world; handshake limit 10 s.
- Core package `dev.trunkline.core.secure`:
  - `SiteCert`: `issue(byte[] ownerSeed, byte[] sitePublic, String host, long notBefore, long notAfter) -> byte[] der`;
    `verify(byte[] der, byte[] ownerPublic, String host, long now)` returns the site public key or throws `NetException`.
  - `SecureStream`: `client(host, ownerPublic)`, `server(der, siteSeed)`; non-blocking `unwrap/wrap` style over byte
    queues, state `handshaking|open|closed`, error code. Not tied to HostStack, so it is testable alone.
  - `Signed`: section 3.
- Lua `trunkline.secure` (raw global, never blocks): `issue(ownerSeed, sitePublic, host, days) -> der`,
  `verify(der, ownerPublic, host) -> sitePublic | nil, code, message`, `client(sid, host, ownerPublic) -> true`, `server(sid, der, siteSeed) -> true`.
  After either call the same `send`, `receive`, `shutdown`, `close` and events act on plain data of that socket;
  `trunkline_connected` (client) or `trunkline_writable` (server) fires when the handshake is done, `trunkline_closed sid code` with `untrusted`,
  `expired` or `tls_failed` when it fails. `socket(sid).secure` is `handshaking`, `open` or nil.
- ROM module `trunkline.secure`: `secure.connect(host, port, timeout) -> conn` (does the registry lookup),
  `secure.wrapServer(conn, cert)`, `secure.loadCert(host)`, `secure.ownerKey(host)`, `secure.sign`, `secure.verifySigned`.
- HTTPS is stream port 443. `trunkline.http` takes `https://` URLs, and a site in `webd.cfg` takes `secure = true`
  (uses the stored certificate; also `redirect = true` to send port 80 to it). Cookies gain `Secure`: never sent over http. An https page never
  loads http pictures, and never silently falls back to http. Browser and phone show a closed padlock for https only.

## 3. Signed statements
`Signed` token, text: `<b64url payload JSON>.<b64url certificate DER>.<b64url signature>`; signature is Ed25519 by the site key over
`trunkline-signed-v1\n<purpose>\n<payload bytes>`. Max 4 KiB. Payload always has `iss` (host), `iat`, `exp`. Verifying needs the purpose, the expected
owner key and the time, and returns the payload and issuer. A token for one purpose is never valid for another.
Lua: `secure.sign(cert, purpose, payload, seconds) -> token`, `secure.verifySigned(token, purpose) -> payload, issuer`.
Used by receipts, tickets, endorsements and caller identity (4).

## 4. Caller identity
- An exchange with a site certificate for its domain adds `id` to `REDIRECT`: a signed token, purpose `call`, `{call, from, ip, to}`, 60 s. The caller sends it with its next `INVITE`.
  The called phone accepts it only if the issuer is the domain in `from`, the owner key matches, `call` is this call and `ip` is the sender's real address.
- Texts between exchanges carry the same with purpose `text`, `{id, from, to, hash}` (SHA-256 of the text), passed to the phone.
- The lookup happens before the phone shows a name, at most 2 s, off the server thread; failure or no token means **Unverified**. Phone and desk phone show a check mark for verified,
  or the word Unverified, on the banner, the incoming screen, recents and messages. A contact's name is shown for an unverified caller only as `Unverified: claims to be <number>`.
- Calls inside one exchange without a certificate stay as they are: unverified, but not blocked.

- Display (user decision 2026-12-25): a saved contact is shown by name only, without the number, on banners, toasts, call and message screens; the number stays on the
  contact card and in message details. Someone who is not a contact is shown by number, never by a name they chose alone. An unverified sender with a contact's number keeps the
  "Unverified" wording above, so dropping the number does not help an impostor. Texts arrive as a toast in the style of the incoming call banner, at the top.
