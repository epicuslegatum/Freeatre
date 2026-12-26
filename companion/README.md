# Freeatre companion

A small web page for building watch orders on a phone or PC. It runs on the home server and needs nothing but Python 3.

## Install or update

```
sudo ./install.sh
```

It asks for the address of Jellyfin and a port the first time, and keeps them in `/etc/freeatre-companion.env`.

People sign in with their own Jellyfin account. The companion stores no passwords or keys, and Jellyfin decides what each person can see and change. It has no encryption of its own, so use it at home or over Tailscale rather than opening its port to the internet.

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
