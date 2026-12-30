# Mail

`maild` receives, keeps and delivers mail for your domains; `mailbox` reads and writes it on a computer. Neither is
part of the mod. A phone reads mail only through a website made for it.

Copy this folder to /pkg/mail, then:

    /pkg/mail/maild.lua init acme.craft
    /pkg/mail/maild.lua adduser alice@acme.craft
    service enable maild /pkg/mail/maild.lua

The domain needs an address and an MX record: `domain add acme.craft @ A <address>` and
`domain add acme.craft @ MX 10 @`. With shared accounts see ../members. desk section: mailer/desk.lua.

To read and write, run `/pkg/mail/mailbox.lua`. It shares its saved account with the mod's `mail login`.
