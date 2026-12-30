-- A computer with the network card B: what A talks to.
run(function()
  local t = _G.trunkline
  assert(t.listen(7))
  assert(t.listen(8))
  local datagrams = assert(t.datagramOpen(5000))
  local slow, echo = {}, {}
  parallel.waitForAny(function() stage("end") end, function()
    while true do
      local event, sid = os.pullEvent()
      if event == "trunkline_accept" then
        while true do
          local made = t.accept(sid)
          if not made then break end
          if t.socket(made).localPort == 8 then slow[made] = os.startTimer(3) else echo[made] = true end
        end
      elseif event == "trunkline_readable" and echo[sid] then
        if t.receive(sid) then t.send(sid, "hi") end
      elseif event == "trunkline_datagram" and sid == datagrams then
        local from, port = t.datagramReceive(datagrams)
        if from then t.datagramSend(datagrams, from, port, "hi") end
      elseif event == "timer" then
        for made, timer in pairs(slow) do
          if timer == sid then
            while t.receive(made) do end
            slow[made] = os.startTimer(0.25)
          end
        end
      end
    end
  end)
end)
