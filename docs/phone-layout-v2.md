# Phone layout v2: where everything went

Bottom bar: **Home, Chats, Projects, Devices**. Top bar everywhere: **Search, + New, gear**
(a page adds a back arrow). Deep links, widget tiles and notification taps keep their old tab
numbers; `Tabs.route` turns each into a place and page.

| Old place | New place |
| --- | --- |
| Home (needs cards, approvals, questions, session list) | Home |
| Overview (PC, waiting, to-do, recent) | Home > Everything that happened |
| Chats | Chats (Needs you, Working, Starts later, Pinned, Earlier, Archived) |
| Chats > New chat / New session | + New |
| Chats > idea box (note to Claude's inbox) | + New > Note to Claude's inbox |
| Queue tab | Chats > Queue: all tasks; gear > Queue; + New > Add task |
| Systems > Devices | Devices |
| Systems > Hardware | Devices > PC mode and services; gear > PC and services |
| Systems > Rules | gear > Allowed without asking |
| Systems > Usage | gear > Limits > Usage guard |
| Systems > Quota | gear > Limits > Quota |
| More > Usage | gear > Limits > Usage and helpers |
| More > Routines | gear > Repeating jobs |
| More > Extras | gear > Extras (device lab also from Devices) |
| More > Settings | gear > Notifications and app |
| More > Graphify | gear > Graphify |
| More > Agents | gear > Helper jobs; Chats > Helper jobs |
| More > Offload | gear > Where new chats run |
| Board > Docs | Projects > Documents; gear > Documents |
| Board > To-do | Home > To-do; gear > To-do |
| Board > Plan | Projects > Plans; gear > Plans |
| Record a class | + New > Record a class; Projects > School |
| Search (header) | Search, same corner on every screen |

New on the phone, all on routes mc-pi already had: the Ideas page (`/api/ideas`,
`/api/brainstorm`), project suggestions (`/api/advisor`), the
Block Opus / Start waiting chats / Move long chats switches, test phones on Devices.

An open document or to-do has one back arrow, the top one: it closes to the list first.

Not on the phone (the PC layout has it, mc-pi has no route or gives too little): project run
tools (mc-pi cannot read mc-desk's extension list), the weekly look
switch, a per-project Documents button, friendly project names, a folder prefilled in New chat,
the file list before "Do it", the live view of the agent browser, closing a to-do from Home.
