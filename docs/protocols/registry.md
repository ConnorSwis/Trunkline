# Provider registry

The registry (stream 43, one JSON object per line, anycast 10.255.0.53) numbers providers from 64512 and gives out
public blocks of 20.0.0.0/8. `require("trunkline.provider")` is a client. One Registry Node per provider network is
the intended set-up: there is one ledger per world, and registry routes never cross a border.

## Public

`{"op":"provider.info","asn":64512}`, or `"name":"acme"`, or `"prefix":"20.0.0.5/32"`. Reply:
`{"ok":true,"asn":64512,"name":"acme","prefixes":["20.0.0.0/27"],"revision":2,"retired":false}`.

## Signed changes

First `{"op":"nonce"}` -> `{"ok":true,"nonce":"..."}` (once, 60 s, this connection). Then
`{"op","subject","nonce","pub","body","sig"}`: `body` is a JSON string, `pub` and `sig` lower-case hex, `sig` an
Ed25519 signature over `trunkline-provider-v1\n<op>\n<subject>\n<nonce>\n<body>`.

| op | subject | body |
|---|---|---|
| provider.register | the name (1..64) | {id, name} |
| prefix.request | asn, as text | {id, length: 24..27} |
| prefix.release | asn | {id, prefix} (held 24 h before it is given again) |
| provider.retire | asn | {id} |

`id` is 16 hex characters. The same id with the same contents returns the first answer, so a lost reply is safe; other
contents are `conflict`. Replies add `player` and `credits`, and `prefix.request` adds `prefix`. A change counts for
the player who owns the computer that sends it. Tell the border or access router its number with
`router.set({ provider = asn })`.

Limits: 3 providers and 1024 addresses per player. The first /27 is free; each further 32 addresses costs a credit
(a diamond used on a registry node).

## Errors

`{"ok":false,"code","message"}`: invalid, expired (nonce), denied, exists (name taken), not_found, conflict, limit,
no_credit, retired.

## Examples

Good: `{"op":"prefix.request","subject":"64512","nonce":"9a..","pub":"1f..","body":"{\"id\":\"00112233aabbccdd\",\"length\":27}","sig":"c4.."}`

Bad: `{"op":"prefix.request","subject":"64512","body":"{...}"}` without nonce and signature (invalid).
Bad: body `{"id":"1","length":16}` (invalid: id and length).
