# v4 release notes: UI tickets 10–12 (not in v3.2)

Home
- Home opens straight onto music. A cold start used to show grey
  placeholders until the network answered — around six seconds on Spotify.
  It now opens on the page you saw last time, and the fresh one replaces it
  where it stands when it arrives. Kept per catalogue and per account for a
  day; with nothing kept, or under a chip, the placeholders show as before.
  Offline, the last page stays up instead of an error.
- Settings opens with a "Music catalogue" card at the top, showing whether
  Spotify or YouTube Music is in use; it's also in the account sheet.

Lighter
- Spotify no longer loads its whole web player in the background on every
  launch: the sign-in it gets from there is kept until it expires, so the
  Spotify home comes up in about half the time.

Navigation
- Settings opens every time, from any page. An album or playlist still
  loading its tracks used to close it again the moment it opened, and
  History, Flow, Quick picks, a Library "Show all" grid and the Spotify
  page ignored it until you went back. Back from Settings returns to the
  page you opened it from. Spotify and Replay now open from Settings
  over an album too.
- "Go to album" from the player while Replay, an audiobook or a podcast is
  open now shows the album; back returns to where you were. It used to
  stay hidden behind them.
- Albums and playlists that are still loading tracks no longer make the
  whole app redraw for each batch.
- With the folding bar, an album or Settings opened from Search now
  folds the bar on scroll like any other page, and back returns to your
  results instead of leaving Search.
- Scrolling no longer makes the whole app redraw while the bottom bar
  folds, the search field opens or the mini player appears.

Menus
- One menu everywhere: the Now Playing ⋯, a song's ⋮, an album or playlist's
  ⋯ and a podcast episode's ⋮ now open right beside the button you tapped,
  on the same glass, with the same rows and the same motion. Long menus
  scroll inside themselves and stay clear of the system bars.
- Holding a song or album lifts it into the same menu; its rows now lead
  with their icon like every other menu's.
- Opening a song's menu from a list does about a fifth of the work it did,
  with no stutter on the way in.
- Renaming a playlist or folder from its menu opens the frosted name prompt.
- A failed download is cleared only once you've actually seen it in the
  menu, not when it was merely off-screen in a long one.
- The artist page's ⋮ menu opens under the ⋮, and the sort and account
  menus no longer flash across the whole screen when dismissed.
