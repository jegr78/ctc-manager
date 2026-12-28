# CachyOS host setup

Run setup as the host operator from a verified, operator-owned release or source directory. The operator needs noninteractive sudo. The script does not install packages, change the system Docker service or grant the CTC account sudo/Docker-group access.

## Prerequisites

Use Linux x86_64 with Docker Compose, docker-init, dockerd-rootless.sh, rootlesskit, slirp4netns, newuidmap/newgidmap, Python3, systemd, Tailscale, getent, findmnt and ss installed. Cgroup v2 must delegate memory control to the rootless daemon. The CTC containers may use up to about 4.2 GiB RAM together: 3 GiB for the app, 1 GiB for MariaDB and 64 MiB for each helper. The host needs that plus what courtside and the other host services use. The inventory reports current available RAM. Keep at least 3GiB free under /srv before setup. Plan additional space for images, application data and recovery units.

Mount the dedicated backup device at /mnt/backup and obtain its UUID from findmnt. Setup rejects a missing or substituted device. On the current box the configured UUID is 31d7af2e-b6de-4680-9dfb-692ffb692fc4.

```bash
bash deploy/setup-host.sh --check --backup-uuid 31d7af2e-b6de-4680-9dfb-692ffb692fc4
bash deploy/setup-host.sh --apply --backup-uuid 31d7af2e-b6de-4680-9dfb-692ffb692fc4
```

Check is read-only. Apply creates or validates ctc-manager, its private home, /srv/ctc-manager and /mnt/backup/ctc-manager. Existing foreign owners, supplementary groups and overlapping subordinate IDs cause failure. Subordinate mappings cannot include existing host user/group IDs. Setup enables lingering and only the CTC user's Docker service. Its endpoint is unix:///run/user/1002/docker.sock on this box; use the discovered UID on another host.

The shared installation lock excludes deployment operations. Setup records private state/host.json and state/host-setup.json. An existing lock requires inspection of its owner and journal before manual reconciliation. Do not delete a lock merely because a previous command failed.

## Private ingress

Setup adds exactly HTTPS port 9443 to Tailscale Serve, proxying http://127.0.0.1:9092. It retains every unrelated Serve/Funnel setting, including the ports of courtside and Mailpit (see Public routes). It rejects an existing unrelated mapping or public listener. Repeating setup validates the existing CTC route.

Use https://jegr-linux-box.taile09c97.ts.net:9443 from an authorized Tailnet device. The application still requires the existing single-admin Basic authentication for management. Docker publishes only loopback9092. MariaDB has no host port. Never enable Funnel for 9443. The only public CTC routes are `/live` and, once opened, `/signup` on 443 (see Public routes).

The Tailnet owner manages ACL/grants and node authorization in the Tailscale admin console. Review management-device access and node-key expiry there. Setup records no auth key and never changes the shared Tailnet policy. A missing key-expiry field in local status does not prove expiry is disabled.

Verify the Tailnet HTTPS health endpoint and authenticated admin page after starting the stack. A request to the LAN IP on9092/9443 must fail. An external device without Tailnet access must not reach9443. Preserve before/after listener and Serve inventories. Reboot and unattended-start verification belong to final operational acceptance.

## Public routes

Ports this project uses or depends on. Other projects on the host publish further ports; leave those alone.

| Port | Use | Exposure |
|---|---|---|
| 443 | CTC `/live` and `/signup` only | Funnel |
| 10000 | courtside TCD test, unchanged | Funnel |
| 8443 | free, reserved for a later Funnel use | none |
| 8445 | courtside UAT | Serve only, never Funnel |
| 8446 | Mailpit | Serve only, never Funnel |
| 9443 | CTC admin | Serve only, never Funnel |
| 9444 | CTC phpMyAdmin, proxying 127.0.0.1:9093 | Serve only, never Funnel |

Funnel publishes every path of a port, so 443 must carry no route besides `/live` and `/signup`. CTC tooling sets none of the routes on 8445, 8446, 9444 and 10000. `deploy/lib/host.py` guards only 9443 and does not change 443. Neither setup nor `deploy` opens a public route; each one is a command of the operator.

### Live scoring

Enable: `sudo tailscale funnel --bg --https=443 --set-path=/live http://127.0.0.1:9092/live`

Disable: `sudo tailscale funnel --https=443 --set-path=/live off`

Verify from a device outside the tailnet: `https://<host>/live/<token>` shows the page, while `https://<host>/admin`, `/racecast` and `/` answer 404 from Tailscale.

Then read the app log for `Ignoring X-Forwarded-For from untrusted peer <address>`. Add that address as /32 to `CTC_LIVE_TRUSTED_PROXIES` in the app env file (default `127.0.0.1/32,::1/128`), restart through the launcher and confirm the line no longer appears. Without it the per-client limit of 120 requests per minute counts every visitor as the proxy, and all teams together may send only 5 signups per hour.

Set `CTC_LIVE_PUBLIC_BASE_URL` in the same env file to the Funnel origin, `https://<host>.ts.net` without a port, and restart through the launcher. The admin pages then show the shareable link on that origin instead of the tailnet admin address on 9443; the path hint below the link stays for other hosts.

### Team signups

Open this route only as step 4 of [Team signups](operations.md#team-signups), which names the settings that come first.

Enable: `sudo tailscale funnel --bg --https=443 --set-path=/signup http://127.0.0.1:9092/signup`

Disable: `sudo tailscale funnel --https=443 --set-path=/signup off`

Verify from a device outside the tailnet:

```sh
curl -i -H 'Origin: https://jegr78.github.io' https://<host>/signup/state
curl -i https://<host>/signup
curl -i https://<host>/admin
```

The first answers 200 with `{"open":false}`, or `"open":true` and the season while its signups are open, and carries `Access-Control-Allow-Origin` with the origin of the website. The second answers 403 with JSON and no login prompt. The third answers 404 from Tailscale. `sudo tailscale funnel status` lists `/live` and `/signup` on 443 and no Funnel on 9443.

## CTC-only removal

Stop the CTC app through its installed launcher first. Disable the CTC ingress with `sudo tailscale serve --https=9443 off` and, if enabled, the public routes with `sudo tailscale funnel --https=443 --set-path=/live off` and `sudo tailscale funnel --https=443 --set-path=/signup off`. Disable the Docker user service as ctc-manager with its XDG_RUNTIME_DIR and user DBus environment, then disable lingering only for ctc-manager after checking for remaining CTC timers. Preserve application/database volumes and recovery units until the owner explicitly approves their removal. Never reset Tailscale Serve, stop system Docker or remove courtside resources.
