# Crow's Nest companion

Runs on the home server alongside Jellyfin. It needs Python 3, and Pillow (Debian's `python3-pil`, which the install script adds) to make sharp images in the size that the TV shows them. Image originals are kept in `/var/lib/freeatre-companion`, usually 1 to 2 MB for each film and show. It does four things:

- A web page for building watch orders on a phone or PC
- Tells the TV app what Sonarr and Radarr are still looking for, so that it can show faded cards for them. It reads from them every 15 minutes. Jellyfin administrators can also have them search for something now, by opening its card on the TV. They choose what to download by their own rules.
- A web page for changing how cards look on the TV app, with a preview. Only Jellyfin administrators can use it, and it changes for everyone. It's kept in `/var/lib/freeatre-companion`.
- Has Jellyfin find text-free posters and title images for those cards, and has a web page for choosing, uploading and framing them. These are kept in the same folder and never change Jellyfin's own. Administrators can also work on libraries that only other people have.

## Install or update

```
sudo ./install.sh
```

It asks for the addresses of Jellyfin, Sonarr and Radarr, and the API keys of the last two (Settings > General in each). They're kept in `/etc/freeatre-companion.env`, which only root can read. Leave Sonarr or Radarr blank to go without.

It starts whenever the server does. The TV app expects it at the same address as Jellyfin, on port 8765.

## Who sees what

Something that isn't in Jellyfin yet goes in the library that has most of what's been downloaded to the same folder, and only people who can see that library see it. If nothing has been downloaded to a folder yet, there's no way to tell where it belongs, so it isn't shown.

Each person can turn all of it off in the TV app's settings or on the web page, where Jellyfin administrators can also choose for everyone else.

## Hiding things

Hold select on a film, show or collection on the TV to hide it, for yourself or for everyone. Hiding for everyone needs a PIN, and so does seeing or undoing what's hidden (Settings > Hidden on the TV). Administrators can change the PIN and undo anything on the web page.

It's kept as tags in Jellyfin: `hidden` for everyone, or `hidden-<name>` for one person, such as `hidden-sam`. Tags added in Jellyfin work too, within a few minutes. To undo it, use the TV or the web page rather than removing the tag, because lost tags are put back.

Only administrators can change tags, so when anyone else hides something it works straight away but its tag is added the next time an administrator uses Freeatre.

This only hides things in Crow's Nest. For other Jellyfin apps, also block the tag for that person in Jellyfin's dashboard, under Parental control.

## To update

```
git pull
sudo ./install.sh
```

## If it stops working

It restarts by itself if it crashes or hangs. To restart it by hand, use Settings > Restart companion on the TV, or Restart companion on the web page. Those work even when the rest has crashed, because a separate small program (`freeatre-front`) handles them. If that isn't running either:

```
sudo systemctl restart freeatre-front freeatre-worker
```

## Privacy


People sign in with their own Jellyfin account. It stores no passwords, and Jellyfin decides what each person can see and change. It has no encryption of its own, so use it at home or over Tailscale rather than opening its port to the internet.

Card images can be loaded without signing in, by anyone who can reach the port and knows their random names.

Most images come from [TMDB](https://www.themoviedb.org), which Jellyfin searches with its own access.

## List format

One line for each item, in order:

```
# Lines starting with # are ignored
Buffy the Vampire Slayer | S04E01
Angel | S01E01 | an optional note, such as the title
Angel | S01E02-E05
Angel | S02
Serenity (2005)
```

If two shows share a name, add the year: `Doctor Who (2005) | S01E01`.

## Tests

```
python3 -m unittest
```
