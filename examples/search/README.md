# A search engine

`searchd` reads the sites you list and finds their pages. Copy this folder to /pkg/search, then:

    /pkg/search/searchd.lua init
    /pkg/search/searchd.lua add acme.craft
    service enable searchd /pkg/search/searchd.lua

searching/ holds the crawler's index (index.lua) and the engine (searchd.lua). It honours robots rules.
