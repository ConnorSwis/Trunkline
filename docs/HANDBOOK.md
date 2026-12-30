# Handbook

One page for each idea, each ending with something that works, then projects. In the game, the `help` pages are the manual.

## Basics

### Start here

An Internet made of blocks. Cables carry packets, routers hand out addresses, and every service is a program on a computer that somebody placed. Nothing is built in: stop that computer and the service is gone.

So anything here can be copied, replaced or run by a rival. That is the game.

#### The pieces

- network interface: a computer's network card
- copper cable for a room, fibre for distance
- patch cable: thin copper for the last stretch to a small device
- router: gives out addresses
- registry node: who owns which name
- server rack: keeps a chunk running

Every page ends with something to try. Build the pieces in order and later ones stand on earlier ones.

#### Try it

Put a computer and a network interface on a cable to a router, then run:

```
netsetup
ip
```
ip shows an address. You are online.

#### Build next

A second computer. Ping one from the other.

### Addresses and routes

An address says where a computer is: 10.0.1.5/24 means host 5 on the network 10.0.1. A router connects networks and, by DHCP, gives new computers an address, the way out (gateway) and a name server.

A packet for another network goes to the gateway, which passes it on until it arrives. Each hop lowers a counter, so a loop cannot run forever.

#### Your own settings

```
ip
ip renew eth0
ip set eth0 static 10.0.1.9/24 10.0.1.1
```
Servers should have a fixed address: names point at it.

#### Looking inside

```lua
local i = trunkline.interfaces().eth0
print(i.address, i.gateway)
```

#### Try it

```
ping 10.0.1.1
traceroute 10.0.1.1
```

#### Build next

A second router joined by fibre. Traceroute across and watch the hops.

### Home routers and lines

A router you place is a home router. All its sides but the outside one are one home network (192.168.1), and it works with no provider at all.

The outside side, the WAN, is the one whose cable reaches your provider's access router. That cable is your line. Everything at home then shares one address outside.

#### See your line

```
line
line signin
```
line says whether there is a line, and signs in with the provider.

#### Reached from outside

From outside nobody can call a computer at home until the router forwards a port to it. For a website netsetup shows the name record and the forward (443), and does them after your yes. A computer may change router settings only when you allow it on the router's screen.

#### Try it

Run ip on a computer at home, then line.

#### Build next

A website at home with a forwarded port.

### Names

Numbers are hard to remember, so you rent a name like acme.craft from the registry. The computer which registers it keeps a key in /.trunkline/keys. Whoever has that key owns the name: copy it somewhere safe.

A name points at records. A: an address. CNAME: another name. MX: where mail goes. SRV: which computer and port a service uses.

#### Register and point

```
domain register acme.craft
domain set acme.craft @ A 10.0.1.9
domain records acme.craft
nslookup acme.craft
```
The lease lasts 90 days and renews itself while the key holder runs.

For many records, or names changed often, run your own name server: dnsd.

#### Try it

```
ping acme.craft
```

#### Build next

A subdomain for a friend: domain set acme.craft sam A their-address.

## Web

### Websites

A web server is a computer running webd. A browser asks it for a path and gets a page back. Pages are a small kind of HTML: headings, paragraphs, lists, links, pictures and forms.

#### Make one

```
site new blank
webd
```
From another computer: browser and the address or name.

Change it with site edit index.lhtml, save, reload. webd picks it up while development mode is on; site publish turns that off.

Keep it running after a reboot:

```
service enable webd
```

#### Try it

Open your page from a pocket computer. Screens there are 26 wide, so write short lines.

#### Build next

A second page and a link to it.

### Padlocks

Plain traffic can be read by whoever runs the wires. https encrypts it and proves the server holds the key of the name. It does not say the owner is honest.

```
cert acme.craft
```
Then in /etc/webd.cfg give the site secure = true (netsetup can ask for you). A certificate lasts 30 days and renews itself where the domain key is.

#### Who says so

An authority is a player who vouches for business names: certd init, certd approve. Each visitor chooses which authorities to trust, on the padlock page of the browser (key p).

#### Try it

Open https://acme.craft and press p.

#### Build next

Become the authority your town trusts.

### Code in pages

A file ending .lhtml is HTML with Lua in it. The Lua runs on the server when the page is asked for. The visitor only gets the result, and nothing you write can run on their computer.

```
<h1>Hi <?= query.name or "you" ?></h1>
<?lua for i = 1, 3 do ?>
<p>Line <?= i ?></p>
<?lua end ?>
```
&lt;?= ?> always escapes, so a visitor cannot sneak HTML in.

#### Applications

app/_site.lua gets routes, sign-in, forms with tokens and tables on disk:

```lua
local app = require("trunkline.app")
  .new({ name = "notes", signup = true })
local notes = app.db:table("notes")
app:get("/", function(c)
  c:page("Notes",
    #notes:find() .. " notes")
end)
return app:handler()
```

#### Try it

site new form, then site owner you, then webd. Send an entry and look at it as the owner.

#### Build next

A vote page: one table, one form, one vote each.

## Talking

### Mail

maild is a program in examples/mail of Trunkline's source, not part of the mod: type `pastebin run 9J8g5YaS mail`, or copy it to /pkg/mail by hand. The folder's mailbox reads it.

An address is name@domain. The sender's server looks up the domain's MX record and hands the letter to that server, which keeps it until the reader asks. If it is off, the sender retries.

#### Run a mail server

The name needs an A and an MX record (see Names).

```
maild init acme.craft
maild adduser sam@acme.craft
service enable maild
  /pkg/mail/maild.lua
maild check
```
maild check says what is wrong with the names.

#### Read and write

```
/pkg/mail/mailbox.lua
```
c writes, r replies, d deletes.

#### Try it

Send yourself a letter, then one to another domain.

#### Build next

A list: maild alias add all@acme.craft sam ann

### Phones and chat

An exchange gives phones numbers and connects calls. Voice goes between the two ends; the exchange only arranges it. It also holds texts for those who are away.

The exchange is a program somebody runs, not part of the mod. The mod's source has a complete one in examples/exchange. On a computer type `pastebin run 9J8g5YaS exchange`, or copy it to /pkg/exchange by hand, then:

```
/pkg/exchange/pbxd.lua init acme.craft
/pkg/exchange/pbxd.lua add 100
service enable pbxd
  /pkg/exchange/pbxd.lua
```
The last command is one line. With sign-up open, a pocket computer takes a number:

```
phone signup acme.craft
phone send 100 hello
```

#### SIM cards and carriers

A SIM card sets a phone up in one move. A town can have several phone companies: see Carriers, SIMs and wholesale.

#### Chat

```
/pkg/chat/ircd.lua init irc.acme.craft
/pkg/chat/ircd.lua
```
Then on any computer which has examples/chat in /pkg/chat (`pastebin run 9J8g5YaS chat`, or copy it by hand):

```
/pkg/chat/irc.lua irc.acme.craft
```

#### Try it

Text one number from another.

#### Build next

A menu: press 1 for the shop, 2 for the bank.

## Running it

### Members

membersd is a program in examples/members of Trunkline's source, not part of the mod: type `pastebin run 9J8g5YaS members`, or copy it to /pkg/members by hand. Below, membersd means /pkg/members/membersd.lua. On a computer which only uses its accounts, run /pkg/members/membersd.lua use first.

One account for a whole domain. membersd keeps the people; mail, phone, chat, print and web sites ask it who someone is. Passwords never leave it.

```
membersd init acme.craft
membersd add
membersd invite
service enable membersd
  /pkg/members/membersd.lua
```
The first member is the owner. Another service joins with a one-time code:

```
membersd code mail
maild members join acme.craft CODE
```
The bank, shop, provider and web host use the same account: run bank members join acme.craft CODE (a code from membersd code web) on their computer. With signInWith = "members.other.craft" in their settings, people of another domain may sign in too. An account of the program's own always wins over a member of the same name.

Every account has a permanent id. A name given out again never gets the old holder's roles or goods.

Suspend a member and every session closes within a minute. If membersd is off, nobody is let in instead.

#### Try it

Invite a friend and have them sign in at /account.

#### Build next

Roles of your own: membersd roles sam miner

### The owner's desk

The desk is a program in examples/desk of Trunkline's source, not part of the mod: type `pastebin run 9J8g5YaS desk`, or copy it to /pkg/desk by hand. Below, desk means /pkg/desk/desk.lua.

One screen for what you run: people, mail boxes, numbers, print accounts, sites, what you sell, and, your bank, shop and provider where those examples run. Records which need your decision are under Review.

```
desk
desk init
```
desk init adds https pages at /desk, for your phone. Managing from elsewhere is off until you say so; desk approvals on also asks your linked phone before anything is cut off or deleted.

Other computers can join with desk code and desk join; then service enable desk desk agent. A bank, shop or provider which has joined sends staff and owner to the desk, so there is one sign-in for all of it.

Your own section is one file in /etc/desk, or a running program adds it with desk.publish.

#### Try it

desk, then add a mail box in one press.

#### Build next

A section for your farm: a figure and a "Water" button.

## Business

### Money, banks and taking payments

A bank holds money. A shop asks the bank, the customer approves on their own phone, and the shop checks a signed receipt. The shop never sees a password. Nothing here is real money.

#### A bank

The mod has no bank. The parts of one are example modules in examples/business of the source: biz.ledger for the books, biz.approve to ask the phone, biz.checkout for the web pages of a bank, biz.counter, biz.agree, biz.trade and others (examples/business/PARTS.md). docs/BUSINESS.md builds a small bank from them. The bank example is a complete one, with vault chests and items. Type `pastebin run 9J8g5YaS business` (it gets members and desk too), or copy examples/business, examples/members and examples/desk to /pkg/business, /pkg/members and /pkg/desk by hand, then:

```
/pkg/business/bank/bank.lua
```

#### Take payments yourself

Your site needs https and an account at the bank. biz.pay is part of examples/business.

```lua
package.path = "/pkg/business/?.lua;" .. package.path
local pay = require("biz.pay")
  .new({ bank = "bank.craft",
    account = "shop" })
local order = pay:request(3, {
  back = "https://shop.craft/paid",
  what = "A cake" })
-- send the buyer to order.url
```
When they come back, or later, hand over once:

```lua
pay:fulfil(order.ref, function(o)
  print("cake for " .. o.ref)
  return true
end)
```
fulfil() hands an order over once, also if your computer restarts in the middle. pay:resume() looks for buyers who never came back.

#### Try it

Buy something from your own shop, twice, and check that the second time gives nothing.

#### Build next

A ticket booth: pay, then a redstone door opens.

## Sharing

### Sharing what you made

Anyone can publish programs, site templates and themes from their own https site. Others install them by name. Every file is signed with the site's certificate.

```
pkg publish till.lua
pkg list shop.craft
pkg install shop.craft/till
pkg update
```
A program can do everything the computer can. Signed means "from them", not "safe": read it first.

#### Try it

Publish a three-line program and install it elsewhere.

#### Build next

A template others start their sites from.

### Search and hosting

Visitors find sites by address, by bookmarks and by what they choose. Nothing lists your site unless you ask somebody to.

#### Make your own directory

A page of links is enough to start. A network can suggest it: a router's suggestions give phones a homepage, search engine or directory to accept or dismiss.

```lua
local r = peripheral.find(
  "trunkline_router")
r.unlock("secret")
r.set({ suggestions = {
  home = "start.town.craft" } })
```

#### Search and rented space

A search engine (examples/search) reads sites which allow it and answers searches. A web host (examples/hosting) keeps customers' files, quotas and domains. Customers' Lua is never run, because CC cannot limit its memory. Both are programs in Trunkline's source, not part of the mod.

#### Let somebody edit your site

```
site content
site grant editor designer
site preview
site publish
site release "new look"
site rollback 1
```
site content turns releases on. The code from grant is typed once with site join. Editors change pages, never programs.

#### Try it

Make a page of links and accept it as a suggestion on your phone.

#### Build next

Charge for hosting and share the address.

## Running it

### Staying up

A computer only runs while its chunk is loaded. A server rack in the chunk keeps it loaded, within the server's limit.

```
service enable webd
service status
service logs webd
```
A program which stops is started again, waiting longer each time, up to 60 s. Any program works:

```
service enable greeter /greeter.lua
```

#### Telling your other computers

trunkline.events sends signed events to other computers and retries them; trunkline.hooks is its short form. An order in the shop can ring a bell at home. See Events and doing it once.

#### Try it

Reboot a server and check service status.

#### Build next

A status page which shows whether your services answer.

### When it breaks

Work from the wire up: cable, address, name, service.

```
ip
netstat -i
ping 10.0.1.1
nslookup acme.craft
diagnose acme.craft
```
diagnose tries each step and says which one fails. A router screen shows its devices, routes, firewall and leases.

A network analyzer on a block shows its path. Router screens list devices and rules.

#### Messages you may see

- needs a service: the network sells access.
- no_transit: a router will not carry this traffic.
- suspended: somebody on the way has blocked the other.
- loop: routes point in a circle.
- carrier_denied: this Wi-Fi only lets carriers' SIMs in.

Server owners see the whole picture with /trunkline stats.

#### Reading the lights

The same colour means the same on every device:

- Dark: off, not linked or unused.
- Blue, one slow blink: works, but still needs setting up.
- Green, steady: linked and well.
- Amber, quick: traffic in the last second.
- Red, slow double blink: a problem you have to fix.

For blue and red, open the device: the line at the top says what to do. The red lamp on a radio tower's highest mast only warns flyers; the status lamp is on the front of the tower's base.

#### Try it

Break a fibre, diagnose, repair.

#### Build next

A firewall rule which blocks ping, and then find it again.

### Moving and resetting devices

Breaking a device does not cost its settings. The item remembers which device it is; the world keeps the rest.

#### Move one

Break it, carry the item, place it. Names, passwords, Wi-Fi keys, numbers, contacts, rights and saved faxes come back. So do the things in a fax machine or locker: they stay inside, like a shulker box.

What pointed at the old place follows: records, keys and linked computers. Leases, calls and counters start again.

A device which was never set up drops as a plain item and stacks as before. Cables, masts and racks have nothing to keep.

#### With a wrench

A wrench from another mod works on the blocks. Use turns a block which has a direction. Sneak and use picks it up with its state. Trunkline has no wrench of its own.

#### Whose it is

The owner stays the owner, whoever breaks or places it. A thief's copy of your router keeps your password and shows him nothing.

#### Reset

Three ways to a blank device:

- Craft the item alone. Things inside must be taken out first.
- Press Reset on the screen of the placed device (owner or operator).
- Call factoryReset() from a program which may change the device.

Reset by its owner, what was set up is gone for good. Reset by anybody else, or by a machine, an operator can bring it back for 14 days.

A cellphone has its own reset: Settings, Reset this phone.

#### Operators

```
/trunkline devices list
/trunkline devices info 1a2b3c4d
/trunkline devices give 1a2b3c4d
/trunkline devices clear 1a2b3c4d
```
give makes the item of a broken device again; older items of it become blank.

#### If something goes wrong

If the item burns or falls out of the world, the things inside stay in the world's keeping; ask an operator. A copy of an item, made in creative or with commands, places a blank device.

#### Try it

Set a password on a switch, move it, and look: it is still there.

#### Build next

Carry a set-up router to a new town and plug it in.

### Providers

An internet provider is a player with a program. The mod has no provider built in: an access router serves the lines, and a computer beside it keeps the accounts and tells the router what each line may use.

#### What the program does

It registers a provider number and a block of public addresses, signs customers in, takes payment, and installs speed, data and time on a line. The router enforces them, also while the computer is off.

#### Allow it

On the router's screen, page Computers, allow the computer: lines for selling, routes for neighbours, settings for the rest.

#### Neighbours

Between border routers of two owners nothing is shared by itself. Their programs agree on routes, and on whose traffic may cross.

#### Start from an example

The mod's source has examples/provider (isp.lua, peer.lua) and docs/protocols with every message.

#### Try it

Look at the lines on your access router's screen.

#### Build next

Free service for your village, then paid.

### Carriers, SIMs and wholesale

One town can have many phone companies. A company runs an exchange. Somebody else may own the mast and rent it out. A SIM card moves a number between phones.

#### SIM cards

Craft a Blank SIM and put it in a disk drive beside the company's computer. Its program gives the number a password and writes the card: in the example exchange that is /pkg/exchange/sim.lua, which asks for number, name, Wi-Fi, home page, contacts and apps. Then right-click the phone with the card. Settings > SIM card takes it out.

```
sim read
sim erase
```
Whoever holds the card has the number; the company ends a lost one. Server operators can read a Wi-Fi password written on one.

#### Renting a mast

On an access point or tower you may choose "Customers of your carriers" instead of a password, and add each carrier's domain with a speed, an amount of data and an end date. Phones with a SIM of that carrier connect by themselves.

A new SIM needs one other network first: Wi-Fi, or a tower which is open. The mast admits a card by a pass which the carrier's exchange signs, and the phone gets it when it first registers its number. Until then **Settings > Networks** shows the mast as **carriers only** and says so when tapped. So give new customers a way to that first registration, such as the shop's own Wi-Fi.

#### Carrying other routers

A provider offers a neighbour router an agreement, and the neighbour accepts it. Both directions use one allowance. A router which is closed to strangers only carries those with an agreement. A paid path wins over a free one; when it ends, traffic takes the next path or is told why it cannot.

```lua
local r = peripheral.find(
  "trunkline_router")
r.unlock("secret")
for _, row in ipairs(
    r.neighbours()) do
  if row.sells then
    print(row.sells.name,
      row.sells.state)
  end
end
```

#### Try it

Look at the Traffic page of your router while somebody browses.

#### Build next

Sell a slice of your line to a neighbour with two customers of their own.

## Building

### Events and doing it once

A program often needs to know that something happened: a received fax, a finished call, a printed page. Trunkline says so with events. An event is only a hint. The record it talks about is the truth, so check the record when in doubt.

Events come in order and may come twice. If some were lost because a list was full, you are told there is a gap: then read the records again.

#### Listen on this computer

```lua
local events = require(
  "trunkline.events").open({
  dir = "/srv/events" })
events:on("call.*", function(e)
  print(e.type, e.subject)
end)
```
The program which makes events also calls deliver() now and then, so that other computers hear of them. webd, a print server and an exchange do. Without them, run eventd: it delivers the journal and also makes events of what routers and fax machines of this computer report (help eventd).

#### Do a thing exactly once

Giving out goods, adding time and moving items go through trunkline.ops. It writes down "doing" before it starts, so after a restart it can find out instead of guessing.

```lua
local ops = require("trunkline.ops")
  .open("/srv/ops")
ops:run("order:42", "gift", {}, {
  apply = function()
    print("handed over")
    return true
  end })
```
Run it twice: the second time it does nothing and returns the same result. Without a verify function, a stop in the middle goes to a person: ops:review() lists them.

#### Try it

Run the ops example twice, then restart the computer and run it again.

#### Build next

A bell which rings for every finished call.

### Passes, uses and bills

Selling time or a number of visits is common, so Trunkline keeps it for you. A grant says who may use what, until when, or how often.

```lua
local access =
  require("trunkline.access")
  .open("/srv/passes")
access:grant({ subject = "ada",
  what = "pool", seconds = 604800,
  op = "order:7" })
print(access:check("ada", "pool") ~= nil)
```
The same op never grants twice. Granting again with a new op adds a week to a running pass.

#### Bills and standing charges

biz.billing (examples/business) keeps invoices: what is owed, the customer's approval, whether it was paid and whether you delivered are kept apart. A mandate lets a shop charge up to a cap each period, once the customer has agreed on their phone at the bank. Cancelling ends it at once.

Prices, grace periods and reminders are yours. The module only keeps the books.

#### Try it

Grant yourself an hour and check it. Then revoke it with the id you got.

#### Build next

A monthly club: an invoice with every = 2592000.

### The locker

Six slots, each behind its own 4 digit code. Anyone types a code and takes what is in that slot.

#### Owner

Place it and it is yours. Click a free slot, put things in and close it: the locker shows a code. Give that code to whoever should collect. Click a used slot to set a new code, keep the code for next time, or free an empty slot.

#### By program

A computer next to the locker is refused until you switch attached control on, on the Network page.

```lua
local lockers = require("trunkline.locker")
local l = lockers.wrap("left")
for _, slot in ipairs(l.slots()) do
  print(slot.slot, slot.used)
end
```
lockers.connect(address, key) does the same over the network. The key is on the owner's screen.

#### Try it

Put something in a slot, close it and collect it with the code.

#### Build next

A shop which loads a slot after each payment and texts the code.

### Apps and notices

A secure site can be installed on a cellphone as an app. It gets an icon, and it may send notices if the person switches them on. It never gets a microphone. It may ask to call, text and keep contacts; the phone then fills those into the page, and the site never receives them.

#### Make your site an app

Put a small file called trunkline-app.json in your site folder, and a link on your page:

```
{"manifest":1,"name":"Shop",
 "version":"1","start":"/",
 "permissions":["notify"]}
```
```
<a href="trunkline:install">
Install</a>
```

#### Send a notice

```lua
local notify =
  require("trunkline.notify")
  .new("/srv/notify/shop", {
    host = "shop.craft",
    name = "Shop" })
notify:broadcast({
  title = "Open",
  body = "Bread is in.",
  path = "/" })
```
Put a file app/notify.lua in the site which passes requests to notify:handle(request, response). A notice waits at your site until the phone fetches it. Tapping it only opens your page.

#### Try it

Install your own site, switch notices on and send one.

#### Build next

A notice for one customer: shop:code(account) on a signed-in page, shop:send(account, notice) later.

## Projects

### 1: A page of your own

#### Goal

A friend opens yourname.craft and reads your page.

#### Parts

A computer, an interface, a registry node, netsetup, site, webd.

#### Hints

- The name points at the server, so give the server a fixed address.
- site check finds mistakes.
- If the browser says not found, ask nslookup first.

#### Done when

It loads by name from another computer after you reboot the server.

#### Then

Add a padlock and a picture (nfp).

### 2: A guestbook

#### Goal

Visitors leave a note and see the others.

#### Parts

App/_site.lua, trunkline.app, a db table, a form.

#### Hints

- c:check(spec) validates the form.
- Every posting form needs <?raw c:token() ?>.
- Cap the table: db:table("notes", {max = 100}).

#### Done when

Notes survive a reboot and a note with &lt;b> in it shows as typed.

#### Then

Let the owner delete notes, and page them with c:paginate.

### 3: A club with members

#### Goal

Only members see the clubhouse page.

#### Parts

Membersd, webd members join, an https site. There is a ready one: type `pastebin run 9J8g5YaS club`, or copy examples/club to /pkg/templates/club by hand, then site new club.

#### Hints

- Roles are plain words; c:is("staff") checks one.
- Invitations beat open sign-up.
- Suspend someone and watch them lose the page.

#### Done when

A stranger is turned away and a member is let in.

#### Then

A phone number for each member, and a mail list.

### 4: A shop that takes money

#### Goal

Pay on the phone, the goods drop out.

#### Parts

A bank (yours or a rival's), a shop computer, two chests, biz.pay (examples/business). The shop example (/pkg/business/shop/shop.lua) is a ready one to compare with.

#### Hints

- The shop believes only a signed receipt.
- claim() is true once: hand over after it.
- Sold out after paying must stay paid.

#### Done when

A second buyer cannot get the same order twice.

#### Then

A redstone lift, a vending wall, or a delivery turtle told by a hook.

### 5: A phone company

#### Goal

Your town calls your numbers, with a help line.

#### Parts

An exchange program (examples/exchange, or your own), a certificate, access points or a radio tower with you as carrier.

#### Hints

- No certificate: callers show as Unverified.
- The example's signup range keeps numbers tidy.
- Its counts feed a bill; suspend enforces it.

#### Done when

A new phone gets a number and reaches the help queue.

#### Then

A second exchange across the map, linked to yours.

### 6: A bank

#### Goal

Others keep their money and things with you.

#### Parts

biz.ledger and biz.checkout (docs/BUSINESS.md), with counter, agree, trade and site (examples/business/PARTS.md), or the bank example (/pkg/business/bank/bank.lua), vault and counter chests, phone links.

#### Hints

- Wall in the vault. The program cannot stop a pickaxe.
- Going out: books first, then items. Coming in: items first. Note each move before you start it.
- Join your desk, so that you can watch it from home.
- Corrections are entries with a reason, never edits.

#### Done when

The vault covers what you owe, coin and item, after a week of play.

#### Then

Standing orders, a business account, or settlement with a rival bank.

### 7: A search engine

#### Goal

People find sites they did not know.

#### Parts

The search example (`pastebin run 9J8g5YaS search`, or copy examples/search to /pkg/search by hand; its searching.index module is the engine), plus a list of sites.

#### Hints

- Ask sites to list themselves at /add.
- Respect robots.txt and go slowly.
- Rank titles above body text.

#### Done when

A stranger searches and finds a neighbour.

#### Then

A directory with categories, adverts paid through the bank, or your own crawler.

### 8: A toll bridge

#### Goal

Travellers buy a week on your web page and the gate opens for them.

#### Parts

A bank (a rival's or your own), your https site, a computer with a gate on its redstone.

#### Hints

- Ask the bank with biz.pay. The back address takes the buyer home.
- In pay:fulfil, grant the buyer "toll" with trunkline.access, seconds = 604800.
- At the gate, ask for the buyer's name and a code your site showed them.
- Open the gate only when access:check says the grant is good.

docs/BUSINESS.md builds the whole bridge.

#### Done when

A friend with no computer of their own pays and crosses twice.

#### Then

Sell a single crossing: uses = 1.

### 9: A ticket door

#### Goal

A show with numbered tickets which work once.

#### Parts

A computer at the door with a screen and redstone, and a printer.

#### Hints

- Grant each ticket with trunkline.access, uses = 1, and print its number.
- The guest types the number at the door; access:use takes it.
- Make the numbers long and random, so that nobody guesses one.
- access:revoke cancels a refunded ticket.

#### Done when

A ticket opens the door once and never again.

#### Then

Sell tickets on a web page.

### 10: A parcel locker

#### Goal

A buyer types four digits and takes the parcel.

#### Parts

A locker with attached control on (its Network page), a computer next to it, a chest with goods on the computer's other side. A phone number for the computer (help phone) to send the code.

#### Hints

- local l = require("trunkline.locker").wrap("left")
- Take a slot with used = false from l.slots().
- l.load(slot, "right", 1, 8) moves goods from the chest, and the slot gets a code.
- l.setCode(slot) gives a fresh random code.
```lua
local lockers = require(
  "trunkline.locker")
local phone = require(
  "trunkline.phone")
local l = lockers.wrap("left")
for _, s in ipairs(l.slots()) do
  if not s.used then
    local n = l.load(
      s.slot, "right", 1, 8)
    assert(n and n > 0, "no goods")
    local code = l.setCode(s.slot)
    phone.sendText(
      phone.load().settings,
      "5550100",
      "Locker code " .. code)
    break
  end
end
```

#### Done when

The buyer collects with the code, and a second try gets nothing.

#### Then

Wait for the event trunkline_locker with "emptied", then close the order.

### 11: A small provider

#### Goal

Two neighbours share your line, each with their own limits.

#### Parts

An access router, two homes each with a home router on the provider's cable, and a computer running a provider program.

#### Hints

- examples/provider/isp.lua is a start: change what it offers.
- Allow the computer on the router's screen, page Computers.
- At home, run line signin.
- A neighbour provider needs border routers and peer.lua.

#### Done when

One neighbour runs out of data and the other keeps browsing.

#### Then

Rent a mast to a phone company.

### 12: A site designer

#### Goal

You design pages for a shop, the owner keeps control.

#### Parts

The owner's https site with releases, your computer.

#### Hints

- The owner runs site content once, then site grant editor designer.
- You run site join with the code, then site push with --at.
- Check with site preview before publishing.
- A bad release is one command back: site rollback.
- When you finish, the owner revokes your grant.

#### Done when

A new page goes live, then comes back out again.

#### Then

Make themes people install with pkg.

### 13: A door that sends a code

#### Goal

A door opens only after somebody types the code which was just sent to their mail.

#### Parts

A computer with an interface beside the door, a mail account for it (run mail login once), a mail server.

#### Hints

- Save the program below as door.lua and put your own addresses in the list.
- It prints the same words for everybody. A listed address takes a little longer, because a code is really sent, so do not count on the list staying secret.
- No code for your own address? Wait a minute, then check mail status on this computer.
- A code proves that the person can read that mail now, not who they are. For your own money or goods, ask their phone with trunkline.confirm instead.
- Holding Ctrl+T stops a program. Put the computer where only you can reach it.

```lua
local verify = require("trunkline.verify")
local allowed = { ["ada@acme.craft"] = true }

while true do
  write("Your mail address: ")
  local address = read():lower()
  local id
  if allowed[address] then
    -- Nothing is said when this fails: only listed addresses would see it.
    id = verify.start(address, { name = "the front door" })
  end
  print("If you are on the list, a code is coming.")
  write("Code: ")
  if verify.check(id, read()) then
    redstone.setOutput("back", true)
    sleep(3)
    redstone.setOutput("back", false)
  else
    print("No.")
  end
end
```

#### Done when

The door opens for your code, stays shut for a wrong one, and will not take the same code twice.

#### Then

Send the code to a phone number instead, or ask for one on a page of your own site.
