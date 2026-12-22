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
