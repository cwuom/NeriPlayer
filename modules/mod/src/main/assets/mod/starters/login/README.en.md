| File | What it does |
| --- | --- |
| `mod.js` | The header and the registration: who answers for sign-in, search and stream addresses |
| `lib/login.js` | The form on the sign-in card, and how to sign in with what was entered |
| `lib/server.js` | Sends requests with the sign-in, and asks the user to sign in again when it has expired |
| `i18n/` | The texts users see, one file per language |

The app stores the sign-in encrypted and deletes it together with the mod. Only the token is kept, never the password.
