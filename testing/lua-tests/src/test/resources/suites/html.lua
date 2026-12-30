local html = require("trunkline.html")

local function lineText(line)
  local out, x = {}, 1
  for _, s in ipairs(line) do
    out[#out + 1] = (" "):rep(s.x - x) .. (s.text or "{field}")
    x = s.x + s.width
  end
  return table.concat(out)
end

local function text(page)
  local out = {}
  for _, line in ipairs(page.lines) do out[#out + 1] = lineText(line) end
  return table.concat(out, "\n")
end

local function find(node, tag, out)
  out = out or {}
  if node.tag == tag then out[#out + 1] = node end
  for _, c in ipairs(node.children or {}) do find(c, tag, out) end
  return out
end

test("comments, doctype, entities, rawtext and lone angle brackets", function()
  local page = html.layout("<!DOCTYPE html><!-- a > b --><title>T &amp; U</title>"
    .. "<script>if 1<2 then end</script><style>p{}</style><p>2 < 3 &lt;ok&gt; &#65;&#x42; &bogus;</p>", 51)
  eq(page.title, "T & U")
  eq(text(page), "2 < 3 <ok> AB &bogus;")
end)

test("implicit and mismatched closing tags", function()
  local doc = html.parse("<ul><li>a<li>b</ul><p>one<p>two<div><p>x</div>after")
  eq(#find(doc, "li"), 2)
  eq(#find(doc, "p"), 3)
  eq(#find(doc, "li")[1].children, 1)
  eq(text(html.layout("<div><p>one</div>two", 20)), "one\n\ntwo")
  eq(text(html.layout("<b>bold</i> still</b>", 20)), "bold still")
end)

test("attributes with mixed quotes, empty values and query strings", function()
  local a = find(html.parse([[<a title="it's" data-x="" href='/q?a=1&amp;b=2' checked>x</a>]]), "a")[1]
  eq(a.attr.title, "it's"); eq(a.attr["data-x"], ""); eq(a.attr.href, "/q?a=1&b=2"); eq(a.attr.checked, "")
  eq(a.attr.a, nil)
end)

test("words wrap to the width and long words are split", function()
  local page = html.layout("<p>alpha beta gamma " .. ("z"):rep(30) .. "</p>", 12)
  eq(text(page), "alpha beta\ngamma\n" .. ("z"):rep(12) .. "\n" .. ("z"):rep(12) .. "\n" .. ("z"):rep(6))
end)

test("headings, lists, rules, tables and preformatted text", function()
  local page = html.layout("<h1>Head</h1><ol><li>one<li>two</ol><ul><li>x<ul><li>y</ul></ul><hr>"
    .. "<table><tr><td>a<td>b</tr></table><pre>\n  k  v\n</pre>", 10)
  eq(text(page), "Head\n\n1. one\n2. two\n\n* x\n  * y\n----------\n\na | b\n\n  k  v")
  eq(page.lines[1][1].fg, colours.yellow)
end)

test("links keep their target and position", function()
  local page = html.layout('<p>go <a href="/x">there now</a> ok</p>', 30)
  eq(#page.links, 1); eq(page.links[1].href, "/x"); eq(page.links[1].line, 1); eq(page.links[1].x, 4)
  eq(text(page), "go there now ok")
end)

test("colours from names, hex and styles", function()
  eq(html.colour("red"), colours.red)
  eq(html.colour("#00f"), colours.blue)
  eq(html.colour("#CC4C4C"), colours.red)
  eq(html.colour("nope"), nil)
  local page = html.layout('<body bgcolor="blue"><font color="lime">a</font> '
    .. '<span style="color: yellow; background-color:#111111">b</span></body>', 20)
  eq(page.background, colours.blue)
  eq(page.lines[1][1].fg, colours.lime); eq(page.lines[1][1].bg, colours.blue)
  eq(page.lines[1][3].fg, colours.yellow); eq(page.lines[1][3].bg, colours.black)
end)

test("forms produce fields and submission data", function()
  local page = html.layout('<form action="/s" method="post"><input name="u" value="bob">'
    .. '<input type="password" name="p" value="pw"><input type="hidden" name="h" value="1">'
    .. '<input type="checkbox" name="c" checked><input type="radio" name="r" value="1">'
    .. '<input type="radio" name="r" value="2" checked><select name="s"><option value="x">Ex'
    .. '<option value="y" selected>Why</select><textarea name="t">hi</textarea>'
    .. '<input type="submit" name="go" value="Go"><input type="submit" name="other" value="No"></form>', 51)
  eq(page.forms[1].action, "/s"); eq(page.forms[1].method, "POST")
  local submit
  for i, f in ipairs(page.fields) do if f.name == "go" then submit = i end end
  local out = {}
  for _, pair in ipairs(html.formData(page, 1, submit)) do out[#out + 1] = pair[1] .. "=" .. pair[2] end
  eq(table.concat(out, "&"), "u=bob&p=pw&h=1&c=on&r=2&s=y&t=hi&go=Go")
  eq(html.widgetText(page.fields[2], 8), "[**____]")
end)

test("rendering draws to a terminal and never emits control characters", function()
  local page = html.layout("<p>caf\195\169 \27[2J</p>", 26)
  local win = window.create(term.current(), 1, 1, 26, 20, false)
  local old = term.redirect(win)
  html.render(page, 2, 18, 0, {})
  term.redirect(old)
  local row = win.getLine(2)
  eq(row, "caf\233 [2J" .. (" "):rep(18))
end)

test("hostile input stays within limits", function()
  local deep = ("<div>"):rep(5000) .. "x"
  local page = html.layout(deep, 26)
  truthy(#page.lines <= html.MAX_LINES)
  page = html.layout(("<br>"):rep(100000), 26)
  truthy(#page.lines <= html.MAX_LINES)
  html.layout("<a href=", 26); html.layout("<", 26); html.layout("</", 26); html.layout('<p title="', 26)
  html.layout("<!-- never closed", 26); html.layout("<script>never closed", 26)
end)
