# Freeatre companion

Runs on the home server alongside Jellyfin, and needs nothing but Python 3. It does two things:

- A web page for building watch orders on a phone or PC
- Tells the TV app what Sonarr and Radarr are still looking for, so that it can show faded cards for them. It only reads from them, every 15 minutes.

## Install or update

```
sudo ./install.sh
```

It asks for the addresses of Jellyfin, Sonarr and Radarr, and the API keys of the last two (Settings > General in each). They're kept in `/etc/freeatre-companion.env`, which only root can read. Leave Sonarr or Radarr blank to go without.

It starts whenever the server does. The TV app expects it at the same address as Jellyfin, on port 8765.

## If it stops working

It restarts by itself if it crashes or hangs. To restart it by hand, use Settings > Restart companion on the TV, or Restart companion on the web page. Those work even when the rest has crashed, because a separate small program (`freeatre-front`) handles them. If that isn't running either:

```
sudo systemctl restart freeatre-front freeatre-worker
```

## Privacy


People sign in with their own Jellyfin account. It stores no passwords, and Jellyfin decides what each person can see and change. It has no encryption of its own, so use it at home or over Tailscale rather than opening its port to the internet.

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
