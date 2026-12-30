# Wire protocols: DNS, registry, HTTP, chat, login, mail, phone signalling
Text is UTF-8. JSON messages: max 8 KiB per datagram, 64 KiB per line, max nesting 16. Unknown fields are ignored; malformed input is dropped or answered with an error and never crashes a server.

## DNS: datagram 53
Query `{"v":1,"id":n,"q":"www.acme.craft","t":"A","rd":true}`. Reply `{"v":1,"id":n,"q":name,"t":type,"rc":"ok"|"nxdomain"|"servfail"|"refused"|"format","aa":bool,"an":[rr],"ns":[rr],"ar":[rr]}`.
rr `{"n":name,"t":type,"ttl":s, ...}`: A `a`; CNAME/NS `d`; MX `p`,`d`; SRV `p`,`w`,`port`,`d`; TXT `s`. Replies echo `q` and `t`, and clients reject replies without a matching echo. Names: lower-case letters, digits, hyphen; labels 1-63; total at most 253; `_service._proto` labels allowed for SRV; `*` wildcard as leftmost label. Clients use a random id and random source port and accept a reply only from the queried address, id and question. Negative cache 30 s. TTL clamp 5..86400 s. CNAME chain max 8, delegation depth max 8.

## Registry: stream 43, one JSON object per line; anycast 10.255.0.53 (also answers DNS 53 for the root)
`{"op":"check","domain"}` `{"op":"info","domain"}` `{"op":"nonce"}` -> `{"ok":true,"nonce":hex}` (single use, 60 s, bound to the connection).
Signed ops `{"op", "domain", "nonce", "pub", "body", "sig"}`: signature is Ed25519 over the UTF-8 string `trunkline-registry-v1\n<op>\n<domain>\n<nonce>\n<body>` where `body` is a JSON string. Ops: `register` (body `{}`), `set-records` `{"serial":n,"records":[..]}` (serial must increase), `set-ns` `{"ns":[{"host","a"}]}`, `transfer` `{"newPub"}`, `renew`, `release`.
`pub`, `sig`, `nonce` are lower-case hex. `check` returns `available`; `info` returns `pub, expiresIn, serial, records, ns`. Errors `{"ok":false,"code","message"}`. TLDs shipped: `craft net mc` (configurable). Register `name.tld`, or a new TLD if the server allows it (default off).

## HTTP subset: stream 80
`METHOD /path?query HTTP/1.1`, CRLF headers, `Host` required, `Content-Length` bodies only (no chunked), one request per connection unless `Connection: keep-alive`. Methods GET HEAD POST. Header block max 16 KiB, default body max 256 KiB. Cookies: name=value, Path, Max-Age, scoped to exact host. URLs `http://host[:port]/path`; bare domains accepted.
Dynamic handlers: `*.lua` under the site's `app/` directory, loaded once by the operator's server, returning `function(request, response)`. Never loaded from an upload directory.

## Chat: stream 6667, IRC line syntax (512 bytes)
Supported: CAP-free registration `NICK USER PASS? PING PONG JOIN PART PRIVMSG NOTICE TOPIC NAMES LIST WHO WHOIS MODE(+o +v +b +i +k +l +m +n +t) KICK INVITE AWAY QUIT MOTD OPER`. Standard numerics where they exist. Account extension: `REGISTER <iterations> <saltHex> <verifierHex>`, `AUTH <account>` -> `AUTHCHALLENGE <saltHex> <iterations> <nonceHex>`, `AUTHPROOF <hex>`. Discovery: SRV `_irc._stream.<domain>`, else port 6667 on the domain. Not claimed RFC-compliant.

## Challenge login (chat, mail, phone registration)
verifier = PBKDF2-HMAC-SHA256(password, salt, iterations), 32 bytes. proof = HMAC-SHA256(verifier, "trunkline-auth-v1\n" + service + "\n" + serverName + "\n" + account + "\n" + nonce). Nonce single use. A stolen verifier can be used to log in to that server, so it is stored server-side only; documented as a limitation.

## Mail: stream 25 (delivery and submission), JSON lines
`{"op":"hello","domain"}`; delivery `{"op":"deliver","from","to":[..],"message":{id,date,subject,body,headers,attachments:[{name,type,data(base64)}]}}`. A receiving server accepts an external sender domain only if the connection's source address belongs to that domain's MX hosts (addresses cannot be forged on this network). Client ops after `auth-start`/`auth-proof`: `submit list fetch move delete mark folders`. Folders inbox sent trash. Outbound queue with backoff, bounce after expiry, never bounce a bounce. Limits: 32 KiB message, 16 KiB attachments total, 16 recipients, per-account rate and mailbox quota.

## Phone signalling: datagram 5060
`{"v":1,"m":"INVITE"|"TRYING"|"RINGING"|"OK"|"ACK"|"BYE"|"CANCEL"|"BUSY"|"DECLINE"|"REDIRECT"|"REGISTER"|"CHALLENGE"|"ERROR"|"KEEPALIVE","call":uuid,"seq":n,"from","to", ...}`. Requests are retransmitted 500 ms doubling up to 4 s, giving up after 16 s. Ring timeout 45 s. KEEPALIVE every 5 s, call dropped after 15 s silence. Identity `number@domain` or `number` (own exchange) or `ip:10.0.1.7`. `REDIRECT` carries `targets` (max 8), tried in order, max 4 redirects. SRV `_phone._datagram.<domain>` finds the exchange. A signalling message for a call is accepted only from that call's peer address.

## Notes

- Chat also has channel mode `+s`, `CHANNEL REGISTER|DROP #name` and the operator command `KILL`. The login proof uses the
  server name in the prefix of the `AUTHCHALLENGE` line; a saved login refuses a changed server name. Numeric `263` answers a
  command the server is too busy to take now; the client retries later.
- Mail: client operations and reply fields are written in the header of `rom/modules/main/trunkline/mail.lua`.
- Phone signalling also has `re`, `account`/`nonce`/`proof` on `REGISTER`, `server` on `CHALLENGE`, `ringSeconds`, targets
  `ip:a.b.c.d:port` and `ERROR no_call`. An exchange's directory is one JSON line `{"op":"directory"}` on stream 5060,
  unauthenticated, named numbers and groups only. More calls on one phone, fax and transfers: [phone.md](phone.md).
- Caller identity is only as strong as the exchange which routed the call. On a direct call it is a claim; clients show the
  peer address.
- Only phone blocks and carried pocket computers carry audio. A program on a placed computer can signal a call but never
  opens a microphone.
- Registry replies to `info`, `register` and `renew` carry `lease`, the full lease in seconds (0: never).
