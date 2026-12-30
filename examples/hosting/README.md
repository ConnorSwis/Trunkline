# Web hosting

`hostd` rents name.<your domain> to others: accounts, space, pages and domains. The web server library is part of
the mod. It needs the members package (../members) in /pkg/members.

Copy this folder to /pkg/hosting, then:

    /pkg/hosting/hostd.lua init
    service enable hostd /pkg/hosting/hostd.lua

help.txt lists the commands.
