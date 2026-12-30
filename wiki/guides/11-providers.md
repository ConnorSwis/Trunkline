---
title: Internet providers
purpose: How a provider works, and how to set one up from an empty field to its first paying customer.
keywords: isp, provider, customer, plan, speed, data limit, sign-up, sign-in page, block, public address, peering, border, business
group: Networks
---

A provider is a player whose [[router]] other people's houses plug into. There is no special block: you switch a router to the role **Provider access router**, run a cable down the street, and every home router on that cable becomes your customer. Your router can name each house, slow it, cap its data, let its service run out or block it. It takes no money. The price and how it is paid are between you and your customers, whether that is a diamond a week in a chest or nothing at all.

```
[Registry]  [computer]
       \     /
   [ACCESS ROUTER]-[Tower])))
          |  street
     +----+-----+
  [home]      [home]  routers
 [computers] [computers]
```

## How a customer reaches the rest of the network

A customer's [home router](guide:networks#router-roles) finds the side which leads to you by itself and gets one outside address there, such as `10.0.0.10`. Everything the house sends arrives at your access router under that address. You check that the house has service, count the bytes and pass them out of whichever side leads to the target: your own computers, your tower, another town or another provider.

Names work from every house without setup, as long as a [[registry_node]] is connected to your network. [Domains](guide:domains) says how to own one.

## Addresses

Each side of an access router is its own network. The router picks a range such as `10.4.7.0/24` for every side, or you type your own on the **Ports** page. It hands out 240 [addresses](guide:networks#addresses) there; give your own servers fixed ones.

`10.x.x.x` addresses are free and private, so another provider may be using the same ones. That is fine for a town which stands alone. If several providers must reach each other, [public addresses](#public-addresses) cannot collide.

## Who counts as a customer

Your router knows a customer by their **home router**, so there is no account or key to hand out. Everything behind one home router is one customer. A phone on your tower is its own customer, and so is a computer plugged straight into the street.

- Picking a home router up and placing it again keeps the record. A newly crafted one is a new customer.
- A cable has one provider: the access router which was there first. A second one laid onto your street serves nobody.
- A router keeps 1024 customers.
- With **New devices wait for approval** (**Access** page), a new house gets nothing at all until you press **Approve**.

If you want names and passwords, for instance so that people can sign up on a web page, that is a program's job; [there is one below](#a-sign-up-page).

## Service, speed and limits

On the **Customers** page one switch decides what people without service get. **Let through**, the default, serves everybody. **Sign-in page only** serves a house only while you have given it service; without, it can look up names, reach your router and reach your sign-up page, and nothing else.

Giving **Service** means setting any of these for one customer:

| Limit | What it does |
|---|---|
| Speed | down and up, at least 1 kB a second. The first 64 kB after a quiet moment still go at full speed, so test with a large download. |
| Data | what may still be sent and received. Only traffic which leaves the house counts. |
| Ends | a date in real time, not Minecraft days |
| Block | stops everything, the sign-up page included, also on their other home routers |

Your router enforces all of this itself, with your computer off. Traffic with your sign-up page uses up no data and is not slowed.

![The router Customers page](screen:router-customers "Customers, and the switch for devices without service")

A house with no service sees this, which is the usual reason a customer says "it is broken":

```
ping 10.0.1.10
fail: restricted from 10.0.0.1
1 sent, 0 received
Next: No service has been bought for this line.
```

`fail: firewall` instead means you blocked them or a rule of yours did. A phone without service says **Most sites here need a sign-up**.

A basic router's [speed](guide:networks#speed) is shared by all your customers, so past a few houses upgrade it, starting with the [[router_upgrade_advanced]].

## From an empty field to the first customer

You need two [[router]] blocks (the second is your customer's), two [[computercraft:computer_advanced]], two [[network_interface]] and [[copper_cable]] for the street. A [[server_rack]] keeps your computer running while you are away.

1. Place your router. Open it, go to **Internet**, press **Change** beside **Role**, choose **Access**, then **Next**.
2. On **Ports**, **Edit** the south side, choose **Manual** and type `10.0.0.1/24`; this is the street. Give the north side `10.0.1.1/24`; this is your office.
3. On the north side, run one cable, sneak-place a network interface at its end and place your computer against it. Under **Devices** reserve `10.0.1.10` for it, then type `ip renew eth0` on it.
4. Run cable south. Your customer places their router against the street, then, away from it, one cable, a network interface and their computer. Their **Internet** page now shows **Connected** and an address such as `10.0.0.10`, and `ping 10.0.1.10` answers.
5. Agree a price and take the payment. Then, on your router's **Customers** page, press the pencil beside their house. Type a name on **Who**. On **Limits** switch **Service** on and pick speed, data and **Ends** (7 days, say). **Save**, and the row says **Active**.
6. Now close the door: **Devices without service**, **Edit**, **Sign-in page only**. Do this after step 5, or your customer is cut off in between.
7. On **Access** set an **Access password** and switch **Only the owner can remove it** on, so that nobody mines your router or cuts the cables you placed.

When the week is over the row says **Ended**. Take the next payment and set a new end.

You can also place the customer's router for them, so that it stays yours. Switch **Managed by provider** on (**Access** page) and give them the **Home password** you type there. With it they run their own home network: addresses, port forwards, rules. They cannot change its role, break it or pick it up.

## Letting a program keep the books

A computer touching your router can do all of the above. This one keeps your customers' names and renews them. Save it as `/accounts.lua`:

<!-- file: office accounts.lua -->
```lua
-- accounts.lua: names for houses, service which ends, and a line when something changes
local router = peripheral.find("trunkline_router")
local command, name, value = ...
local book = {}
if fs.exists("/houses.txt") then
  local h = fs.open("/houses.txt", "r") book = textutils.unserialise(h.readAll()) h.close()
end
local function save()
  local h = fs.open("/houses.txt", "w") h.write(textutils.serialise(book)) h.close()
end
local function check(result, code, message)
  if result then return result end
  if code == "denied" then
    router.requestAccess("office", { "lines", "settings" })
    error("Press Allow on the router, page Computers. Then try again.", 0)
  end
  error(message or code, 0)
end
local function id()
  return book[name] or error("No account " .. tostring(name), 0)
end

if command == "new" then            -- accounts new alex 10.0.0.10
  local house = check(router.device(value))
  check(router.setDevice(house.deviceId, { name = name }))
  book[name] = house.deviceId save() print(name .. " added.")
elseif command == "renew" then      -- accounts renew alex 30   (days)
  check(router.setDevice(id(), { addSeconds = math.floor(tonumber(value) * 86400) },
    { requestId = name .. "-" .. os.epoch("utc") }))
  print(name .. " renewed.")
elseif command == "stop" then       -- accounts stop alex
  check(router.setDevice(id(), { service = false }))
  print(name .. " stopped.")
elseif command == "list" then
  for account, deviceId in pairs(book) do
    local each = check(router.device(deviceId))
    print(account, each.state, each.lease and each.lease.address or "-")
  end
elseif command == "watch" then      -- prints what happens at the router
  while true do
    local _, _, change = os.pullEvent("trunkline_device")
    print(change.action, change.name or change.deviceId or "")
  end
else
  print("accounts new <name> <address> | renew <name> <days> | stop <name> | list | watch")
end
```

<!-- command: accounts-new -->
```
accounts new bob 10.0.0.10
```

The first time, it asks you to press **Allow** beside your computer on the router's **Computers** page. Then:

<!-- command: accounts-use -->
```
accounts renew bob 30
accounts list
accounts stop bob
```

When a program takes payments itself, give each order its own `requestId`: the router then adds the time or data once, even if the order arrives twice. The other calls are in the [router reference](doc:LUA_API.md#service-and-metering).

## A sign-up page

Customers open `town.craft`, make an account, and their line gets their name; you then switch them on. Register the name on your computer (with `10.0.1.10` reserved as above):

<!-- command: names -->
```
domain register town.craft
domain set town.craft @ A 10.0.1.10
```

<!-- extras -->
The page comes with the provider example. Fetch it:

```
pastebin run 9J8g5YaS provider
```

Put the page in place and give it a padlock, so that passwords do not travel readable:

<!-- command: signup -->
```
mkdir /www/app
cp /pkg/provider/signup.lua /www/app/index.lua
cert town.craft
```
<!-- /extras -->
<!-- no-extras -->
The page is a website you write. Put it in `/www/app/index.lua` and run `cert town.craft`, so that passwords do not travel readable.
<!-- /no-extras -->

The page asks `router.device(request.remoteAddress)` which line is visiting, keeps names and passwords with [web.users](api:web) and names the line with `router.setDevice(line.deviceId, { name = name })`. A page of your own needs no more than that.

Save this as `/etc/webd.cfg`:

<!-- file: office etc/webd.cfg -->
```lua
{
  sites = { ["town.craft"] = { root = "/www", secure = true } },
  default = { root = "/www" },
}
```

Start the web server:

<!-- command: webd -->
```
service enable webd
```

Then on the router's **Devices without service** window type `https://town.craft/` as the **Sign-in page**. Houses with no service can now open that page and nothing else of yours. To let them reach a second server, such as a payment computer, add it under **Free addresses** (up to 16).

<!-- extras -->
The same example folder holds `isp.lua`, a complete provider with plans, credit and accounts which customers buy from with the `line` program. A seller of your own speaks the same [access protocol](doc:protocols/access.md).
<!-- /extras -->
<!-- no-extras -->
If customers are to buy plans from their own computers, write a server for the [access protocol](doc:protocols/access.md); the built-in `line` program is its client.
<!-- /no-extras -->

## Linking two providers

Each of you places a second router with the role **Border router**, cabled to your own access router and to the other's border router. Your address ranges must not overlap. Then **both** of you open your border router, **Settings**, **Trusted routers**, and switch the other one on.

```
your access router
  | cable
your border router
  | cable between you
their border router
  | cable
their access router
```

With trust on one side only, a ping across still says `no_route`. With both, it gets a reply and the networks learn each other with no routes to type. A border router can also make deals: **Offer** to carry a neighbour, with a speed, data and end which they **Accept** and you may **Pause**. Set to **Only with an agreement**, it refuses everybody else with `no_transit`.

### Public addresses

Public addresses start with `20.` and are handed out by the registry, so no two providers get the same. On your computer type `lua`:

```
provider = require("trunkline.provider")
print(provider.register("acme").asn)
print(provider.requestPrefix("acme").prefix)
```

This prints your provider number (say `64512`) and your first block (say `20.0.0.0/27`, 30 addresses). Type the number on the router under **Internet**, **Set provider**, and set a street side by hand to `20.0.0.1/27`. The first block is free; each further one costs a credit, bought by using a diamond on a Registry Node. The key to your blocks is in `/.trunkline/provider`, so keep a copy.

## When something goes down

Cables, routers, towers and every customer's limits keep working in unloaded chunks and over a server restart. Computers do not: unload yours and the sign-up page and your programs stop, though paid houses stay online until their time ends. Keep it in the chunk of a [[server_rack]].

If your access router is gone or the street is cut, houses keep their own network but show **Waiting for the provider**. Put the same router item back and the customers, addresses and passwords return with it.

A second town far away gets its own access router and computer, joined by [[fiber_cable]] as in [how networks work](guide:networks). On the new router switch **Automatic addresses (DHCP)** off on the fibre side, or both routers hand out addresses there.

Phones on your tower are set up in [running a phone company](guide:phone-company).
