---@meta

---For interacting with CraftOS on the current computer
---
------
---[Official Documentation](https://tweaked.cc/module/os.html)
os = {}

---Loads an API/library into the global environment
---
---This will load and execute the given file and all exported variables and
---functions will be available under the namespace of the filename
---(e.g.`fileName.functionName`)
---
---🚮 **Deprecated** due to it polluting the global namespace\
---You should instead use `require()` to load libraries/APIs
---@param path string Path to the file to load
---@return boolean success If the API was successfully loaded
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:loadAPI)
function os.loadAPI(path) end

---Unloads an API that was loaded with `os.loadAPI()`
---
---🚮 **Deprecated**, see `os.loadAPI()` for more info
---@param name string The name of the API to unload
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:unloadAPI)
function os.unloadAPI(name) end

---Pause execution of the current thread and wait for an event to fire
---
---If no event name is provided, it will resume when any event fires
---
---Unlike `os.pullEventRaw()`, this function will stop when it receives a
---`terminate` event and it will print the error "Terminated"
---
---This works by yielding until it receives a vararg list where the first
---element matches the name of the event provided
---@generic T : ccTweaked.os.event
---@async
---@param event? `T` The event to listen for
---@return `T` event The name of the event that fired
---@return unknown ... Any values returned by the event
---@overload fun(): ccTweaked.os.event, ...
---## Example
---```
---while true do
---    local eventData = { os.pullEvent() }
---    local event = eventData[1]
---
---    if event == "mouse_click" then
---        print("Button", eventData[2], "was clicked at", eventData[3], ",", eventData[4])
---    elseif event == "key" then
---        print("Key code", eventData[2], "was pressed")
---    end
---end
---```
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:pullEvent)
function os.pullEvent(event) end

---@param event "alarm"
---@return "alarm" event Name of the fired event
---@return integer alarmID ID of the alarm that finished
function os.pullEvent(event) end

---@param event "char"
---@return "char" event Name of the fired event
---@return string character String representing the pressed character
function os.pullEvent(event) end

---@param event "computer_command"
---@return "computer_command" event Name of the fired event
---@return string ... Arguments passed to the command
function os.pullEvent(event) end

---@param event "disk"
---@return "disk" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side Side or network ID of the connected disk drive
function os.pullEvent(event) end

---@param event "disk_eject"
---@return "disk_eject" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side Side or network ID of the disk drive that had a disk removed
function os.pullEvent(event) end

---@param event "file_transfer"
---@return "file_transfer" event Name of the fired event
---@return ccTweaked.os.event.file_transfer.TransferredFiles
function os.pullEvent(event) end

---@param event "http_check"
---@return "http_check" event Name of the fired event
---@return string URL The URL requested to be checked
---@return boolean success Whether the check succeeded
---@return string|nil reason fail reason, if any
function os.pullEvent(event) end

---@param event "http_failure"
---@return "http_failure" event Name of the fired event
---@return string URL The URL requested
---@return string error error message describing the failure
---@return ccTweaked.http.Response|nil response HTTP response if the connection succeeded but the response indicated failure
function os.pullEvent(event) end

---@param event "http_success"
---@return "http_success" event Name of the fired event
---@return string URL The URL requested
---@return ccTweaked.http.Response|nil response Successful HTTP response
function os.pullEvent(event) end

---@param event "key"
---@return "key" event Name of the fired event
---@return integer keyCode The ID of the key pressed (from `keys`)
---@return boolean held Whether the key is held or this is the press (first) event
function os.pullEvent(event) end

---@param event "key_up"
---@return "key_up" event Name of the fired event
---@return integer keyCode the ID of the key pressed (from `keys`)
function os.pullEvent(event) end

---@param event "modem_message"
---@return "modem_message" event Name of the fired event
---@return ccTweaked.peripherals.computerSide side The side of the modem that received the message
---@return integer channel The channel that the message was sent on
---@return integer replyChannel The reply channel set by the sender
---@return unknown message The message as sent by the sender
---@return integer|nil distance The distance between the sender and receiver in blocks, or `nil` if sent between dimensions
function os.pullEvent(event) end

---@param event "monitor_resize"
---@return "monitor_resize" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the resized monitor
function os.pullEvent(event) end

---@param event "monitor_touch"
---@return "monitor_touch" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the touched monitor
---@return integer x The X coordinate of the touch, in characters
---@return integer y The Y coordinate of the touch, in characters
function os.pullEvent(event) end

---@param event "mouse_click"
---@return "mouse_click" event Name of the fired event
---@return integer button The mouse button that was clicked (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the click
---@return integer y The Y-coordinate of the click
function os.pullEvent(event) end

---@param event "mouse_drag"
---@return "mouse_drag" event Name of the fired event
---@return integer button The mouse button that is being pressed (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the mouse
---@return integer y The Y-coordinate of the mouse
function os.pullEvent(event) end

---@param event "mouse_scroll"
---@return "mouse_scroll" event Name of the fired event
---@return integer direction The direction of the scroll (-1 = up, 1 = down)
---@return integer x The X-coordinate of the mouse when scrolling
---@return integer y The Y-coordinate of the mouse when scrolling
function os.pullEvent(event) end

---@param event "mouse_up"
---@return "mouse_up" event Name of the fired event
---@return integer button The mouse button that was released (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the mouse
---@return integer y The Y-coordinate of the mouse
function os.pullEvent(event) end

---@param event "paste"
---@return "paste" event Name of the fired event
---@return string text The text that was pasted into the computer
function os.pullEvent(event) end

---@param event "peripheral"
---@return "peripheral" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the modem that the peripheral was attached to
function os.pullEvent(event) end

---@param event "peripheral_detach"
---@return "peripheral_detach" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the modem that the peripheral was detached from
function os.pullEvent(event) end

---@param event "rednet_message"
---@return "rednet_message" event Name of the fired event
---@return integer sender The ID of the sending computer
---@return unknown message The message that was sent
---@return string|nil protocol The protocol of the message, if any
function os.pullEvent(event) end

---@param event "redstone"
---@return "redstone" event Name of the fired event
function os.pullEvent(event) end

---@param event "setting_changed"
---@return "setting_changed" event Name of the fired event
---@return string name The name of the setting that was changed
---@return unknown newValue The value that the setting was set to
---@return unknown oldValue The previous value of the setting
function os.pullEvent(event) end

---@param event "speaker_audio_empty"
---@return "speaker_audio_empty" event Name of the fired event
---@return string name The name of the speaker whose buffer has emptied
function os.pullEvent(event) end

---@param event "task_complete"
---@return "task_complete" event Name of the fired event
---@return integer taskID The ID of the task that has completed
---@return boolean success Whether the task succeeded
---@return string|nil errorMessage If the task failed, an error message explaining the failure
---@return unknown ... Additional parameters returned from the task, if any
function os.pullEvent(event) end

---@param event "term_resize"
---@return "term_resize" event Name of the fired event
function os.pullEvent(event) end

---@param event "terminate"
---@return "terminate" event Name of the fired event
function os.pullEvent(event) end

---@param event "timer"
---@return "timer" event Name of the fired event
---@return integer id The ID of the timer that finished
function os.pullEvent(event) end

---@param event "turtle_inventory"
---@return "turtle_inventory" event Name of the fired event
function os.pullEvent(event) end

---@param event "websocket_closed"
---@return "websocket_closed" event Name of the fired event
---@return string url The URL of the WebSocket that was closed
---@return string|nil reason The server-provided reason that the websocket was closed, or `nil` if it was not closed gracefully
---@return integer|nil code The connection close code indicating why the socket was closed, or `nil` if it was not closed gracefully
function os.pullEvent(event) end

---@param event "websocket_failure"
---@return "websocket_failure" event Name of the fired event
---@return string url The URL of the site requested
---@return string error An error describing the failure
function os.pullEvent(event) end

---@param event "websocket_message"
---@return "websocket_message" event Name of the fired event
---@return string url The URL of the WebSocket
---@return string message The received message
---@return boolean isBinary Whether this is a binary message
function os.pullEvent(event) end

---@param event "websocket_success"
---@return "websocket_success" event Name of the fired event
---@return string url The URL of the WebSocket
---@return ccTweaked.http.Websocket websocket The handle for the WebSocket
function os.pullEvent(event) end

---Pause execution of the current thread and wait for an event to fire,
---including the terminate event
---
---This behaves nearly the exact same as `os.pullEvent()` except this also
---allows you to handle the `terminate` event, rather than stopping
---
---If no event name is provided, it will resume when any event fires
---
---This works by yielding until it receives a vararg list where the first
---element matches the name of the event provided
---@generic T : ccTweaked.os.event
---@async
---@param event? `T` The event to listen for
---@return `T` event The name of the event that fired
---@return unknown ... Any values returned by the event
---@overload fun(): ccTweaked.os.event, ...
---## Example
---```
---while true do
---    local event = os.pullEventRaw()
---    if event == "terminate" then
---        print("Caught terminate event!")
---    end
---end
---```
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:pullEventRaw)
function os.pullEventRaw(event) end

---@param event "alarm"
---@return "alarm" event Name of the fired event
---@return integer alarmID ID of the alarm that finished
function os.pullEventRaw(event) end

---@param event "char"
---@return "char" event Name of the fired event
---@return string character String representing the pressed character
function os.pullEventRaw(event) end

---@param event "computer_command"
---@return "computer_command" event Name of the fired event
---@return string ... Arguments passed to the command
function os.pullEventRaw(event) end

---@param event "disk"
---@return "disk" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side Side or network ID of the connected disk drive
function os.pullEventRaw(event) end

---@param event "disk_eject"
---@return "disk_eject" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side Side or network ID of the disk drive that had a disk removed
function os.pullEventRaw(event) end

---@param event "file_transfer"
---@return "file_transfer" event Name of the fired event
---@return ccTweaked.os.event.file_transfer.TransferredFiles
function os.pullEventRaw(event) end

---@param event "http_check"
---@return "http_check" event Name of the fired event
---@return string URL The URL requested to be checked
---@return boolean success Whether the check succeeded
---@return string|nil reason fail reason, if any
function os.pullEventRaw(event) end

---@param event "http_failure"
---@return "http_failure" event Name of the fired event
---@return string URL The URL requested
---@return string error error message describing the failure
---@return ccTweaked.http.Response|nil response HTTP response if the connection succeeded but the response indicated failure
function os.pullEventRaw(event) end

---@param event "http_success"
---@return "http_success" event Name of the fired event
---@return string URL The URL requested
---@return ccTweaked.http.Response|nil response Successful HTTP response
function os.pullEventRaw(event) end

---@param event "key"
---@return "key" event Name of the fired event
---@return integer keyCode The ID of the key pressed (from `keys`)
---@return boolean held Whether the key is held or this is the press (first) event
function os.pullEventRaw(event) end

---@param event "key_up"
---@return "key_up" event Name of the fired event
---@return integer keyCode the ID of the key pressed (from `keys`)
function os.pullEventRaw(event) end

---@param event "modem_message"
---@return "modem_message" event Name of the fired event
---@return ccTweaked.peripherals.computerSide side The side of the modem that received the message
---@return integer channel The channel that the message was sent on
---@return integer replyChannel The reply channel set by the sender
---@return unknown message The message as sent by the sender
---@return integer|nil distance The distance between the sender and receiver in blocks, or `nil` if sent between dimensions
function os.pullEventRaw(event) end

---@param event "monitor_resize"
---@return "monitor_resize" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the resized monitor
function os.pullEventRaw(event) end

---@param event "monitor_touch"
---@return "monitor_touch" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the touched monitor
---@return integer x The X coordinate of the touch, in characters
---@return integer y The Y coordinate of the touch, in characters
function os.pullEventRaw(event) end

---@param event "mouse_click"
---@return "mouse_click" event Name of the fired event
---@return integer button The mouse button that was clicked (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the click
---@return integer y The Y-coordinate of the click
function os.pullEventRaw(event) end

---@param event "mouse_drag"
---@return "mouse_drag" event Name of the fired event
---@return integer button The mouse button that is being pressed (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the mouse
---@return integer y The Y-coordinate of the mouse
function os.pullEventRaw(event) end

---@param event "mouse_scroll"
---@return "mouse_scroll" event Name of the fired event
---@return integer direction The direction of the scroll (-1 = up, 1 = down)
---@return integer x The X-coordinate of the mouse when scrolling
---@return integer y The Y-coordinate of the mouse when scrolling
function os.pullEventRaw(event) end

---@param event "mouse_up"
---@return "mouse_up" event Name of the fired event
---@return integer button The mouse button that was released (1 = left, 2 = right, 3 = middle)
---@return integer x The X-coordinate of the mouse
---@return integer y The Y-coordinate of the mouse
function os.pullEventRaw(event) end

---@param event "paste"
---@return "paste" event Name of the fired event
---@return string text The text that was pasted into the computer
function os.pullEventRaw(event) end

---@param event "peripheral"
---@return "peripheral" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the modem that the peripheral was attached to
function os.pullEventRaw(event) end

---@param event "peripheral_detach"
---@return "peripheral_detach" event Name of the fired event
---@return ccTweaked.peripherals.computerSide|string side The side or network ID of the modem that the peripheral was detached from
function os.pullEventRaw(event) end

---@param event "rednet_message"
---@return "rednet_message" event Name of the fired event
---@return integer sender The ID of the sending computer
---@return unknown message The message that was sent
---@return string|nil protocol The protocol of the message, if any
function os.pullEventRaw(event) end

---@param event "redstone"
---@return "redstone" event Name of the fired event
function os.pullEventRaw(event) end

---@param event "setting_changed"
---@return "setting_changed" event Name of the fired event
---@return string name The name of the setting that was changed
---@return unknown newValue The value that the setting was set to
---@return unknown oldValue The previous value of the setting
function os.pullEventRaw(event) end

---@param event "speaker_audio_empty"
---@return "speaker_audio_empty" event Name of the fired event
---@return string name The name of the speaker whose buffer has emptied
function os.pullEventRaw(event) end

---@param event "task_complete"
---@return "task_complete" event Name of the fired event
---@return integer taskID The ID of the task that has completed
---@return boolean success Whether the task succeeded
---@return string|nil errorMessage If the task failed, an error message explaining the failure
---@return unknown ... Additional parameters returned from the task, if any
function os.pullEventRaw(event) end

---@param event "term_resize"
---@return "term_resize" event Name of the fired event
function os.pullEventRaw(event) end

---@param event "terminate"
---@return "terminate" event Name of the fired event
function os.pullEventRaw(event) end

---@param event "timer"
---@return "timer" event Name of the fired event
---@return integer id The ID of the timer that finished
function os.pullEventRaw(event) end

---@param event "turtle_inventory"
---@return "turtle_inventory" event Name of the fired event
function os.pullEventRaw(event) end

---@param event "websocket_closed"
---@return "websocket_closed" event Name of the fired event
---@return string url The URL of the WebSocket that was closed
---@return string|nil reason The server-provided reason that the websocket was closed, or `nil` if it was not closed gracefully
---@return integer|nil code The connection close code indicating why the socket was closed, or `nil` if it was not closed gracefully
function os.pullEventRaw(event) end

---@param event "websocket_failure"
---@return "websocket_failure" event Name of the fired event
---@return string url The URL of the site requested
---@return string error An error describing the failure
function os.pullEventRaw(event) end

---@param event "websocket_message"
---@return "websocket_message" event Name of the fired event
---@return string url The URL of the WebSocket
---@return string message The received message
---@return boolean isBinary Whether this is a binary message
function os.pullEventRaw(event) end

---@param event "websocket_success"
---@return "websocket_success" event Name of the fired event
---@return string url The URL of the WebSocket
---@return ccTweaked.http.Websocket websocket The handle for the WebSocket
function os.pullEventRaw(event) end

---Pauses execution for the specified number of seconds. An alias for `_G.sleep()`
---@param time number The number of seconds to sleep for, rounded up to the nearest multiple of 0.05
---As it waits for a fixed amount of world ticks, time will automatically be
---rounded up to the nearest multiple of 0.05 seconds. If you are using
---coroutines or the parallel API, it will only pause execution of the current
---thread, not the whole program.
---## Example
---```
---print("Going to sleep for 2 seconds!")
---sleep(2)
---print("Slept for 2 seconds!")
---```
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:sleep)
function os.sleep(time) end

---Get the current CraftOS version. Defined by `bios.lua`
---@return string version CraftOS version (e.g. `CraftOS 1.8`)
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:version)
function os.version() end

---Run a new process
---
---This does not provide access to the `shell` API, for this, you should instead
---use `shell.run()`
---
---If the program cannot be found, or failed to run, it will print the error and
---return false. If you want to handle this more gracefully, use an alternative
---such as `loadfile()`.
---## Example
---```
---local pENV = {}
---local path = "/add.lua"
---local PID = os.run(pENV, path, 2, 2)
---```
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:run)
---@param env table The environment to load the path under. For example, passing `_E` will pass the environment you are currently using.
---@param path string The path to the program to launch
---@param ... any Additional arguments to pass to the program
function os.run(env, path, ...) end

---Adds an event to the event queue that can later be listened to with `os.pullEvent()`
---@param name ccTweaked.os.event The name of the event to queue
---@param ... any The parameters of the event that can be read later
---@triggers `any`
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:queueEvent)
function os.queueEvent(name, ...) end

---Start a timer that will fire a `timer` event when it reaches the specified
---number of seconds.
---
---As this waits for a fixed amount of world ticks, `seconds` will be rounded up
---to the nearest multiple of 0.05 seconds
---@param seconds number The number of seconds until the timer fires
---@return integer ID The ID of the new timer
---@throws If `seconds` is below zero
---@triggers `timer`
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:startTimer)
function os.startTimer(seconds) end

---Cancels a timer that was started with `os.startTimer()`
---@param ID integer The ID of the timer to cancel
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:cancelTimer)
function os.cancelTimer(ID) end

---Set an alarm that will fire an `alarm` event at the requested game-time.
---@param time number The game-time to fire the event at (0.0 - 24.0)
---@return integer ID The ID of the new alarm
---@throws if the `time` is out of range
---@triggers `alarm`
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:setAlarm)
function os.setAlarm(time) end

---Cancels an alarm that was started with `os.setAlarm()`
---@param ID integer The ID of the alarm to cancel
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:cancelAlarm)
function os.cancelAlarm(ID) end

---Shut down this computer immediately
---
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:shutdown)
function os.shutdown() end

---Reboot this computer immediately
---
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:reboot)
function os.reboot() end

---Get the ID of this computer
---@return integer ID The ID of this computer
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:getComputerID)
function os.getComputerID() end

---Get the ID of this computer
---@return integer ID The ID of this computer
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:computerID)
function os.computerID() end

---Get the label of this computer
---@return string|nil label The label of this computer or `nil` if none is set
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:getComputerLabel)
function os.getComputerLabel() end

---Get the label of this computer
---@return string|nil label The label of this computer or `nil` if none is set
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:computerLabel)
function os.computerLabel() end

---Set the label of this computer
---@param label string? The new label for this computer or `nil` to clear it
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:setComputerLabel)
function os.setComputerLabel(label) end

---Get the number of seconds that this computer has been running for
---@return number uptime This computer's uptime in seconds
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:clock)
function os.clock() end

---Get the current time in one of the below formats
---
---- `ingame` - The current world time (default)
---- `utc` - Get the hour of the day in UTC time
---- `local` - Get the hour of the day in the timezone that the server is located in
---
---This function can also be given the table from calling `os.date("*t")` in
---which case, this function returns a [UNIX
---timestamp](https://www.unixtimestamp.com/)
---@param locale? ccTweaked.os.locale|ccTweaked.os.dateTable The locale to get the time in
---@return number time The hour of the selected locale or a UNIX timestamp depending on the value passed in
---@throws If an invald locale is passed in
---## Examples
---### Get game time
---```
---textutils.formatTime(os.time())
-----> "12:29 PM"
---```
---### Get UNIX timestamp
---```
---os.time(os.date("*t"))
-----> 1658310967
---```
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:time)
function os.time(locale) end

---Get the amount of days since UNIX epoch in one of the below formats
---
---- `ingame` - The number of days since the save was created (default)
---- `utc` - Get the number of days since 1 January 1970 in UTC time
---- `local` - Get the number of days since 1 January 1970 in the server's local timezone
---
---@param locale? ccTweaked.os.locale
---@return number days Value depends on `locale` passed in
---@throws If an invalid locale is passed
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:day)
function os.day(locale) end

---Get the number of milliseconds since an epoch
---@param locale ccTweaked.os.locale The locale to get the epoch from
---@return number milliseconds Number of milliseconds since the selected epoch
---@throws If an invalid locale is passed
------
---[Official Documentation](https://tweaked.cc/module/os.html#v:epoch)
function os.epoch(locale) end

---Get a date string (or table)
---
---The format string takes the same formats as [C's strftime
---function](http://www.cplusplus.com/reference/ctime/strftime/). It can be
---prefixed with an exclamation mark (!) to use UTC time instead of the server's
---local timezone.
---
---If the format is exactly `*t` (optionally prefixed with !), a table will be
---returned instead. This table has fields for the year, month, day, hour,
---minute, second, day of the week, day of the year, and whether Daylight Savings
---Time is in effect. This table can be converted to a UNIX timestamp (days since
---1 January 1970) with date.
---@param format? string The format of the string to return. Defaults to `%c`
---@param time? number The time (in seconds) to convert to a string. Defaults to the current time
---@return string|ccTweaked.os.dateTable
---@throws If an invalid format is passed
---## Examples
---### Get Date String
---```
---os.date("%d %b, %Y")
-----> "20 Jun, 2022"
---```
---### Get Date Table
---```
---os.date("*t")
----->
---{
---    year = 2022,
---    yday = 171,
---    month = 6,
---    day = 20,
---    wday = 2,
---    hour = 14,
---    min = 30,
---    sec = 14,
---    isdst = false
---
---}
---```
function os.date(format, time) end
