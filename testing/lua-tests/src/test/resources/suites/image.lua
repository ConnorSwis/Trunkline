-- Pictures and the form widgets which the browser draws.
local image = require("trunkline.image")
local html = require("trunkline.html")

test("nfp pictures parse within limits", function()
  local picture = truthy(image.parseNfp("e f\n01\n\n"))
  eq(picture.width, 3); eq(picture.height, 2)
  eq(picture.rows[1].bg, "e f"); eq(picture.rows[2].bg, "01 ")
  eq(select(2, image.parseNfp(("0"):rep(165))), "too_large")
  eq(select(2, image.parseNfp(("0\n"):rep(83))), "too_large")
  eq(select(2, image.parseNfp(("0"):rep(70000))), "too_large")
  eq(select(2, image.parseNfp("")), "invalid")
end)

test("bimg files written by textutils parse", function()
  local data = textutils.serialise({ { { "ab", "0f", "e1" }, { "c\136", "00", "ff" } }, version = "1.0.0",
    animated = false })
  local picture = truthy(image.parseBimg(data))
  eq(picture.width, 2); eq(picture.height, 2); eq(picture.rows[1].text, "ab"); eq(picture.rows[2].text, "c\136")
end)

test("a bimg file is data and never runs", function()
  _G.imageRan = nil
  for _, source in ipairs({
    "(function() _G.imageRan = true end)()",
    "{ (function() while true do end end)() }",
    "{ { { ('x'):rep(1e9), '0', '0' } } }",
    "{ { { 'a', '0', '0' } } } os.shutdown()",
    "{{{{{{{{{{ 1 }}}}}}}}}}",
    "{ { { 'ab', '0', '00' } } }",
    "{ { { 'a', '0', '0' }, { 'ab', '00', '00' } } }",
    "{", "", "nil",
  }) do
    local picture, code = image.parseBimg(source)
    eq(picture, nil, source); eq(code, "invalid", source)
  end
  eq(_G.imageRan, nil)
end)

test("greyscale terminals get only greys", function()
  local text, fg, bg = image.blitRow({ text = "ab ", fg = "eb0", bg = "be " }, 3, "f", false)
  eq(text, "ab ")
  truthy((fg .. bg):match("^[078f]+$"), fg .. " " .. bg)
  truthy(fg:sub(1, 1) ~= bg:sub(1, 1), "text must stay readable")
  truthy(fg:sub(2, 2) ~= bg:sub(2, 2), "text must stay readable")
  eq(select(3, image.blitRow({ text = " ", fg = "0", bg = " " }, 1, "b", true)), "b")
end)

test("pictures take rows in the layout and are clipped to the screen", function()
  local picture = truthy(image.parseNfp(("e"):rep(40) .. "\n" .. ("b"):rep(40)))
  local page = html.layout('<p>a</p><img src="x.nfp" alt="alt text">', 26, { ["x.nfp"] = picture })
  local rows = 0
  for _, line in ipairs(page.lines) do
    if line[1] and line[1].blit then
      rows = rows + 1
      eq(line[1].width, 26)
    end
  end
  eq(rows, 2)
  local plain = html.layout('<img src="y.nfp" alt="alt text">', 26, {})
  eq(plain.lines[1][1].text, "[alt text]")
  eq(html.imageSources(html.parse('<img src=a><p><img src=a><img src=b>'))[2], "b")
end)

test("a text area keeps its lines and shows the end of them", function()
  local page = html.layout('<form><textarea name="t" rows="2" cols="10">\nfirst\nsecond\nthird</textarea>'
    .. '<input type="submit"></form>', 26)
  local field = page.fields[1]
  eq(field.kind, "textarea"); eq(field.value, "first\nsecond\nthird")
  eq(html.widgetText(field, 12, 1), "|second    |")
  eq(html.widgetText(field, 12, 2), "|third     |")
  local rows = 0
  for _, line in ipairs(page.lines) do
    for _, segment in ipairs(line) do
      if segment.field == 1 then rows = rows + 1 end
    end
  end
  eq(rows, 2)
  eq(html.formData(page, 1, 2)[1][2], "first\nsecond\nthird")
end)
