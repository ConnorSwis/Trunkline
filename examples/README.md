# Examples

The mod is a platform: what money is, what a customer is and how a business works are a player's to decide. These
folders show that it can be done with the mod's tools. Each is **one way among many**, not a part of the mod: none
of it is in the jar, and nothing in the mod depends on it. Change anything.

| Folder | What it shows |
|---|---|
| members/ | Shared accounts for a domain (membersd). The others can use it |
| mail/ chat/ print/ | The mail (maild), chat (ircd) and print (printd) servers |
| hosting/ | Renting web space to others (hostd); needs members/ |
| desk/ | The owner's desk (desk): manage what you run |
| exchange/ | A telephone company: numbers, calls, texts, SIM cards (pbxd) |
| provider/ | An internet provider selling access to lines, and peering with a neighbour |
| netadmin/ | A dashboard for interfaces, routes, a router and services (netadmin) |
| search/ | A search engine for the sites you list (searchd) |
| business/ | A bank, a shop, a provider of plans, an arcade and a pawn shop; needs members/ and desk/ |
| locker/ | A website for your own locker: its slots, a new code, make free |
| blog/ business-site/ club/ forum/ status/ | Website templates |
| store/ payment/ | Selling through a bank (need business/) |
| snippets/ | Short programs, one library each |

## Using a folder

On the computer in the game, one command (it needs Trunkline and CC: Tweaked's http API):

    pastebin run 9J8g5YaS              lists the examples
    pastebin run 9J8g5YaS exchange     installs one (or several names)

It gets what the example needs too, checks the disk space, asks before it replaces a file you changed, starts
nothing and says what to type next. /srv and /etc are not touched.

Or copy the folder by hand to a computer with a disk (leave tests/ out).

- A program folder (members, mail, chat, print, hosting, desk, search, exchange, provider, business, netadmin): copy it to
  /pkg/<folder> and run its program from there (its README.md). `service enable <name> /pkg/<folder>/<program>.lua`
  keeps it running.
- A site template (blog, business-site, club, forum, status, store, payment): copy it to /pkg/templates/<name>, then
  `site new <name>`. To be paid (store/, payment/), put `bank = "bank.craft"` and `account = "shop"` in the new site's
  data settings, /srv/sites/<site name>/config.

A computer set up with an older version finds the program it started missing: copy the folder as above and enable it
again under the same name. Its data in /srv and /etc is untouched.

To write programs in VS Code with completion for the libraries: [VS Code](../wiki/guides/40-programs.md#writing-in-vs-code).

Definition files (LuaLS) for the modules of these folders are in docs/api/examples/; they are not part of the mod's
API reference.
