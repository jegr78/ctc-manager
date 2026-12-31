# Matchday simulation instance

A local CTC Manager with a Discord stand-in, for the matchday simulation and its walkthrough film
(`docs/superpowers/specs/2026-12-06-matchday-simulation-design.md`). The racecast event simulation drives it
with Playwright; this directory only starts and resets the instance. racecast's
`tools/ctc-matchday.py --ctc-checkout <this checkout> [--record DIR]` plays and films the whole matchday.

## Commands

```bash
sim/ctc-sim.sh up            # build the local checkout, start ctc-sim, wait for /readyz
sim/ctc-sim.sh status
sim/ctc-sim.sh password      # admin password, kept in ~/.ctc-sim/secrets/
sim/ctc-sim.sh seed-catalog  # replaces the instance's data: imports the GT7 catalog, exports ~/.ctc-sim/catalog-seed.zip
sim/ctc-sim.sh down          # stop, keep the database and uploads, lose the stand-in state
sim/ctc-sim.sh reset         # stop and drop the database, uploads and stand-in state
```

- The stand-in keeps its guild in memory. After `down` its channels, webhooks and messages are gone, while CTC still
  stores their ids and gets 404 for them. Run `reset` before the next `up` for a consistent instance.
- CTC: http://127.0.0.1:9096 (user `admin`), profiles `docker,sim`.
- `seed-catalog` needs no input and reaches GT7: it resets the instance, starts it with `docker,sim,demo` so CTC's demo
  profile imports every GT7 car and track with images, exports the backup and refuses an export without cars, tracks or
  their images. It then drops the instance again. The event simulation runs it when the seed is missing.
- Discord view: http://127.0.0.1:8790/view?as=<member id>, members in `discord_standin/guild.json`.
- Stand-in log of every Discord call CTC made: `GET http://127.0.0.1:8790/sim/log`.

## Video guides

`guides/` records and renders the video guides of the bot commands for the teams. Every answer in them comes from CTC;
the season, its teams and its drivers are invented and follow the rules of 2027.

```bash
sim/ctc-sim.sh seed-catalog            # once, and again when GT7 gets new cars or tracks
sim/guides/guide.sh record lineup      # fresh simulation, season, recording, video; then drops the simulation
sim/guides/guide.sh record all         # picks, lineup, roster and incidents, about three minutes each
sim/guides/guide.sh render lineup      # only the video, after a change of captions, waiting times or cards
```

- Results are in `~/.ctc-sim/guides/<name>/`: the video, `title.txt` and `description.txt` with the
  chapters for YouTube, `thumbnail.png` (1280×720), subtitles and `contact-sheet.png` with one picture per caption. Nothing is uploaded.
- One track in `~/.ctc-sim/guides/music/`, named `Title - Artist.mp3`, plays quietly under every video and is credited in
  `description.txt`, with the source from an optional `credit.txt` beside it. It stays outside the repository; use only music that may be published on YouTube.
- It needs `ffmpeg`. The first run installs its own Playwright and browser under `~/.ctc-sim/guides`.
- `~/.ctc-sim/guides/real-names.txt` lists the real teams and drivers, one name a line. A recording stops when an invented
  name is on that list. The file stays outside the repository.
- A recording never starts beside a running simulation. It deletes the data of a stopped one, and its own after a failure. A step whose expected answer
  does not appear stops it and leaves `<name>-failed.png`; the older recording stays.
  A picture that does not load stops it in the same way.
  A left-out track that the catalog does not know stops it before the first step.
- `CTC_SIM_GUILD=guild-guides.json` selects the guides' Discord server, `/guide?as=<member id>` is its page. `/view` and
  `guild.json` belong to the matchday film.
- `POST http://127.0.0.1:8790/sim/clock {"instant": "2027-03-18T19:04:00Z"}` sets the time of CTC and the stand-in. After the
  first call it moves only forward.

## What it never touches

- Real Discord. `SimulationProfileGuard` stops CTC unless every Discord host is loopback or the stand-in in this
  Compose network, and refuses `prod`.
- Other machines. CTC takes interaction calls only from loopback and the stand-in's own address, and `seed-catalog`
  hands the admin password to curl on stdin, never on a command line.
- The bot lab (`ctc-manager-test`), the root `docker-compose.yml` project and the box. Every Compose call uses
  project `ctc-sim`; `up` refuses when port 9096 or 8790 belongs to anything else.
- Another machine's Docker. Every command refuses a `DOCKER_HOST` or Docker context that is not a local socket.

## Tests

`python3 -B -m unittest discover -s sim/tests`, also run by `SimulationToolsTest`.
