| File | What it does |
| --- | --- |
| `mod.js` | The header and the registration: which function answers for search, stream addresses, lyrics, albums, artists and Home |
| `lib/api.js` | Sends requests to the API and turns failures into readable messages. The address of the API is here |
| `lib/convert.js` | Turns the data of the API into songs, albums and artists. Change it when field names differ |
| `i18n/` | The texts users see, one file per language |
