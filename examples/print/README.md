# Print server

`printd` shares the CC printers beside one computer. The client, `lpr`, is part of the mod.

Copy this folder to /pkg/print, then:

    /pkg/print/printd.lua name Office printer
    service enable printd /pkg/print/printd.lua

help.txt lists accounts and prices (with a price, a job waits for `printd release`). Desk section: printing/desk.lua.
