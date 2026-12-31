[English](./editor_EN.md) | [中文](./editor.md)

# Writing mods on the phone, or letting an AI write them

You can write a whole mod without a computer. If you would rather have an AI write it, there are two ways: copy a prompt to any AI you like, or let an AI tool on your computer connect to the phone.

![The New mod page, the editor with completion, the API reference and the page that asks before a mod from an AI tool is installed](../images/mod/editor-en.webp)

- [1. Starting a mod](#1-starting-a-mod)
- [2. The editor](#2-the-editor)
- [3. API reference](#3-api-reference)
- [4. Copy a prompt to an AI](#4-copy-a-prompt-to-an-ai)
- [5. Connect an AI tool on your computer with MCP](#5-connect-an-ai-tool-on-your-computer-with-mcp)
- [6. What the AI can reach](#6-what-the-ai-can-reach)

## 1. Starting a mod

Open **Settings → Mods → New mod** and pick the starting point that is closest to your idea. Each one is complete code that runs as it is, and all but the LX script make [a package of several files](./packages_EN.md). Its page tells you what the finished mod looks like, what you need beforehand and which places you have to change. The small icons on a card are the permissions it needs.

| Group | Starting points |
|---|---|
| Music | Music source, source with sign-in, full music platform, LX script |
| Behavior | Menu action, page of your own, Home of your own, playlist tools, lyrics, search results, streams, player events, web remote, sound effects |
| Looks | Theme color, animated background, effect, spectrum that follows the sound, icons, holiday look |
| From scratch | Empty |

Then fill in one page at a time. **Start writing** skips the rest at any point:

1. **Name, author and ID.** An ID that nobody else has is already filled in. Change it to your own before you publish. The author is remembered for the next mod.
2. **Icon and color.** Pick one from the library, paste SVG code or open an SVG file, or use only the first character of the name.
3. **Websites**, only for starting points that use the network. You can paste a whole address, and only the host is kept.
4. **Navigation icons**, only for the icon starting point. Tap a place at the top, then pick an icon for it.

After that the editor opens. The **Guide** panel takes you from one place to the next and ticks off each finished step.

Nothing is lost when you leave halfway. Mods that were never installed stay at the top of the New mod page.

## 2. The editor

| Feature | What it does |
|---|---|
| Completion | Appears while you type, with a short explanation and the permission it needs. Arrow keys to choose, Tab or Enter to accept, `Ctrl+Space` to open it yourself |
| Checks | Run when you pause: syntax, header, misspelled API names, missing permissions and hosts, undeclared settings. **Fix** repairs what can be repaired automatically. Saving also compiles the shaders and checks icons and app texts. Tap an error to jump to its line |
| Try it | Runs one part at a time, such as search, stream, a menu item or a hook, and shows the result, the time and the log. The first song it finds is then used to try the stream |
| API | The [API reference](#3-api-reference) described below, next to your code. Tap to insert |
| Icons | Tap an icon and the code and the permission are written for you: the icon of the mod, the four navigation icons, or the ornament next to the home title. SVG code can be pasted too |
| Outline | Jumps to a function or a `TODO` |
| Find and replace | Highlights the matches and can replace them all |

Full-width punctuation from a Chinese keyboard is turned into plain punctuation in code. Strings and comments are left alone.

With the on-screen keyboard there is a row of keys above it:

| Key | What it does |
|---|---|
| The arrows at both ends | Indent / outdent |
| `←` `↑` `↓` `→` | Move the cursor. Hold to keep moving |
| `Sel` | Widen the selection: a word first, then what is inside the quotes, inside the brackets, and the whole line. No need to drag the handles |
| `{ } ( ) =>` and more | Type the symbol. Swipe sideways for the rest |

While the cursor is inside the brackets of a call, the line above this row lists its parameters and colors the one you are writing. Pinch the code with two fingers to change the text size.

With a hardware keyboard you can use these shortcuts:

| Keys | Action | Keys | Action |
|---|---|---|---|
| `Ctrl+S` | Save and run | `Ctrl+/` | Comment or uncomment |
| `Ctrl+F` / `Ctrl+H` | Find / replace | `Ctrl+D` | Duplicate the line |
| `Ctrl+G` | Go to a line | `Ctrl+Shift+K` | Delete the line |
| `Ctrl+Space` | Open completion | `Alt+↑` / `Alt+↓` | Move the line up or down |
| `Ctrl+Z` / `Ctrl+Y` | Undo / redo | `Tab` / `Shift+Tab` | Indent / unindent |
| `Ctrl+=` / `Ctrl+-` | Larger / smaller text | `Esc` | Close completion or find |

### Several files

The name of the open file is at the top of the editor. Tap it for the list of files:

| What you want | How |
|---|---|
| A new file | Tap Add in the list. Common names such as `lib/api.js` or `i18n/ja.json` are already filled in. You can also import pictures, sounds and code from the phone |
| Rename or move a file | The `import` lines that use it are changed too |
| See what is wrong | The whole package is checked: files that do not exist, misspelled names and keys missing in a translation, each with its file and line. Tap one to open it |
| Use a function from another file | Type its name. Completion says which file it comes from and adds the `import` line for you |
| Continue on a computer | Export a ZIP and unpack it. That is the source |

With a hardware keyboard, `Ctrl+P` opens the list of files, `F12` or `Ctrl+B` goes to where the name under the cursor is written, and `Alt+←` takes you back.

Mods made of a single file open and look as they always did. When you want to add a file to one, the app first asks whether to turn it into a package and checks that the script still runs in one. If it does not, the app says why and changes nothing. The ID stays the same, so settings and data are kept.

Turn the phone sideways to read long lines. On tablets and unfolded phones the panel stays to the right of the code.

The editor opens files of up to 300,000 characters, with up to 4,000 characters per line. Write larger files on a computer.

## 3. API reference

Open it with the **API reference** button at the top right of **Settings → Mods**, on the New mod page or in the **API** panel of the editor. Everything is grouped by what you want to do and works without a network. Every entry says:

- what it does, where it takes effect, where its limits are and which permission it needs;
- what it takes: every field, what it means and which values are possible, opened level by level;
- what it returns;
- an example that runs. **New mod from this** gives you a complete mod with its permissions filled in. Inside the editor a tap inserts the code instead.

You do not need to know the name: search for "lyrics", "icon" or "dialog".

## 4. Copy a prompt to an AI

Choose **Let an AI write it** on the New mod page, or **Ask an AI** in the menu of the editor. Say what you want, tap **Copy prompt**, send it to the AI you normally use, copy its whole answer and tap **Paste answer**. The code is picked out of the answer for you, file by file if there are several.

The prompt first explains how a mod runs. Then come the rules, what to think about before writing, common mistakes, every permission, the behaviour and limits of each API, the type declarations and the examples that fit your request best, and finally a checklist the AI goes through itself. Your current code and the problems the editor found are included, so the AI does not have to look anything up. The recent log is included unless you turn that off.

What you paste is only text. It runs after you save it and approve its permissions.

## 5. Connect an AI tool on your computer with MCP

Tools with MCP support, such as Claude Code, Cursor or VS Code, can read and write mods on the phone, run them, read the log and fix their own mistakes, with no copying back and forth.

**Turn the service on**

1. Choose **Use the AI on your computer** on the New mod page, or open **Settings → Network and data → Local network MCP**.
2. Turn on **Let AI tools develop mods**. It is off by default.
3. Choose how to connect, then tap **Start service**:
   - **Local network**: phone and computer on the same Wi-Fi, nothing else to set up. The connection is not encrypted, so use it only on a network you trust, such as the one at home.
   - **USB connections only**: the service listens on the phone's own address and nobody on the network can reach it. Connect the cable and run `adb forward tcp:8765 tcp:8765` on the computer.

**Connect the tool**

Tap the more button, choose **Copy client configuration** and paste it into the MCP configuration of your tool:

```json
{
  "mcpServers": {
    "neriplayer": {
      "type": "http",
      "url": "http://192.168.1.20:8765/mcp",
      "headers": { "Authorization": "Bearer ACCESS_TOKEN" }
    }
  }
}
```

For Claude Code, one command does the same:

```bash
claude mcp add --transport http neriplayer http://192.168.1.20:8765/mcp --header "Authorization: Bearer ACCESS_TOKEN"
```

Then just say what you want, for example "Write a NeriPlayer mod that adds a menu item which copies the title and artist".

**The tools**

| Tool | What it does |
|---|---|
| `mod_guide` | How mods run, the steps to follow, the rules, common mistakes, a checklist, permissions and type declarations. With `example` it returns a working mod |
| `mod_api` | Looks up the API by name, by group or by words: what it takes and returns, its limits and a complete example |
| `mod_icon` | Finds icons and returns code that is ready to paste, or converts SVG |
| `mod_texts` | Finds the name of a text in the app, for `neri.ui.text` |
| `mod_list` | The mods shared with AI tools, the parts that can be run, their looks, settings and permissions, and what is waiting for your approval |
| `mod_read` | Reads one of the files, a long one in several parts. It can also give an outline of the whole mod |
| `mod_files` | The files of a mod and their sizes |
| `mod_check` | Checks a mod without installing or running it |
| `mod_write` | Submits a whole mod, or only the files that are new or changed, to install or update it. A file with the content `null` is deleted |
| `mod_edit` | Replaces pieces of one or several files, then updates |
| `mod_rename_file` | Renames or moves a file and changes every place that uses it |
| `mod_delete_file` | Deletes a file nobody needs. It refuses while other files still use it and names them |
| `mod_undo` | Puts back the mod as it was before the last update |
| `mod_run` | Runs one part and returns the result, the time and the log. It can use another song or another situation |
| `mod_logs` | Reads the log |
| `mod_trace` | Reads the activity: which requests were really made, how long each took and what was refused. It can be limited to network, changes or refusals |
| `mod_preview` | Draws the background, effects and icons as a picture for the AI, at a given second, in light or dark, on a given date |
| `mod_settings` | Shows the settings and changes one to another value the user could choose |
| `mod_storage` | Shows what the mod saved, changes or removes one entry, or clears it to try the first run again |

Clients that support them can also use:

- **Prompts:** `write_mod` for a new mod, `change_mod` to change one, `fix_mod` to find a fault and repair it, `review_mod` to check without changing anything. In Claude Code they appear as commands that start with `/mcp`.
- **Resources:** the guide, the type declarations, a detailed description of each group of the API and all examples, at addresses that start with `neri-mod://`.

When the AI submits a new mod, the phone shows the same install page as always, or a notification if the app is in the background. If you answer within 20 seconds the AI gets the result at once. If you do not, it can ask again later.

## 6. What the AI can reach

- **Only two kinds of mods:** the ones it wrote, and the ones where you turned on **Share with AI tools** on the details page. Of all other mods it learns only how many there are, not their names or their source.
- **It cannot approve anything for you.** A new mod, a new permission or a new host needs your tap on the phone. An update that changes only code and asks for nothing new runs at once.
- **It cannot reach files outside the mod.** Paths given to the tools stay inside the package of that mod, and one with `../` is refused.
- **It cannot widen its own rights.** A permission you turned off stays off when the code changes, and a mod you turned off stays off after an update.
- **It cannot see your screen.** A preview is a separate sketch with nothing but the background, effects and icons of that mod. Its cover and buttons are stand-ins.
- **It cannot sign in for you**, and it cannot read your sign-ins to NetEase, Bilibili, YouTube or your music server. If you allowed a mod to see your platform accounts, a trial run really reads the playlists there.
- **It cannot change platform accounts.** In a run started by an AI tool, creating playlists and adding, liking or removing songs with `neri.platform` is refused, in scheduled tasks and hooks as well. It takes your own tap on the phone. A trial run you start in the editor works as usual and really makes the changes.
- **It can read what belongs to the mod itself.** Being able to change the code and read the log means being able to read the data the mod saved and its own sign-in. Share a mod that signs in somewhere only with an AI tool you trust.

**Settings → Network and data → Local network MCP** shows what it did recently. Turning off **Let AI tools develop mods** or stopping the service takes effect immediately and cancels unanswered requests. If you think the token leaked, tap **Reset token** and the old one stops working.
