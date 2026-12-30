# Chat

`ircd` is a chat server and `irc` the client. Neither is part of the mod.

Copy this folder to /pkg/chat on the server and on every computer which chats.

On the server:

    /pkg/chat/ircd.lua init irc.acme.craft
    service enable ircd /pkg/chat/ircd.lua

On the other computers:

    /pkg/chat/irc.lua irc.acme.craft yourname

People reach the server by its address, or by name with `domain add acme.craft @ A <address>` (port 6667).
The client's library is `chatd.irc`. With shared accounts see ../members.
