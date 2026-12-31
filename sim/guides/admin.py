"""CTC's admin pages for the guides: reads a page's form as a browser does, fills it and submits it."""

import base64
import html
import html.parser
import http.cookiejar
import json
import re
import struct
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zlib

VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr"}


class AdminError(Exception):
    pass


class Form:
    def __init__(self, action, fields, options, names):
        self.action, self.fields, self.options, self.names = action, fields, options, names

    def data(self, **values):
        """The pairs to send. A value replaces the field's own, a list sends several, None leaves the field out."""
        unknown = set(values) - self.names
        if unknown:
            raise AdminError("%s has no field %s" % (self.action, ", ".join(sorted(unknown))))
        pairs = [(name, value) for name, value in self.fields if name not in values]
        for name, value in values.items():
            if value is not None:
                pairs += [(name, str(item)) for item in (value if isinstance(value, (list, tuple)) else [value])]
        return pairs

    def option(self, name, label):
        found = [value for value, text in self.options.get(name, []) if text == label]
        if not found:
            raise AdminError("%s offers no %r under %s" % (self.action, label, name))
        return found[0]


class Page(html.parser.HTMLParser):
    def __init__(self, url, text):
        super().__init__(convert_charrefs=True)
        self.url, self.forms, self.links, self.messages, self.loose, self.matches = url, [], [], [], {}, {}
        self.stack, self.current, self.select, self.area = [], None, None, None
        self.feed(text)

    def handle_starttag(self, tag, attributes):
        a = dict(attributes)
        if tag not in VOID:
            self.stack.append((tag, a, []))
        if tag == "form":
            self.current = Form(urllib.parse.urldefrag(urllib.parse.urljoin(self.url, a.get("action", "")))[0], [], {}, set())
            self.current.id = a.get("id")
            self.forms.append(self.current)
        name = a.get("name")
        owner = self.loose.setdefault(a["form"], Form("", [], {}, set())) if a.get("form") else self.current
        if owner is None or not name and tag != "option":
            return
        if tag in ("input", "select", "textarea", "button") and "disabled" not in a:
            owner.names.add(name)
        if tag == "input" and "disabled" not in a and a.get("type") not in ("submit", "file", "button"):
            if a.get("type") not in ("checkbox", "radio") or "checked" in a:
                owner.fields.append((name, a.get("value", "on" if a.get("type") in ("checkbox", "radio") else "")))
        elif tag == "select":
            self.select = (owner, name, [], "multiple" in a, "disabled" in a)
        elif tag == "textarea":
            self.area = (owner, name)
        elif tag == "option" and self.select:
            self.select[2].append([a.get("value"), "selected" in a, ""])

    def handle_data(self, data):
        for _, _, parts in self.stack:
            parts.append(data)

    def handle_endtag(self, tag):
        if tag in VOID or not any(entry[0] == tag for entry in self.stack):
            return
        while True:
            opened, a, parts = self.stack.pop()
            self.close_element(opened, a, " ".join("".join(parts).split()), "".join(parts))
            if opened == tag:
                return

    def close_element(self, tag, a, text, raw):
        classes = (a.get("class") or "").split()
        if tag == "a" and a.get("href"):
            path = urllib.parse.urlsplit(urllib.parse.urljoin(self.url, a["href"])).path
            self.links.append((path, text))
            teams = next((outer["data-teams"] for _, outer, _ in reversed(self.stack) if "data-teams" in outer), None)
            if teams and path.startswith("/admin/matches/"):
                self.matches[teams] = path.split("/")[3]
        hint = a.get("id") == "pool-problems" or any(outer.get("id") == "pool-problems" for _, outer, _ in self.stack)
        if text and not hint and ("alert-error" in classes or "field-error" in classes or a.get("id") == "error-title"):
            self.messages.append(text)
        if tag == "option" and self.select:
            self.select[2][-1][2] = text
            if self.select[2][-1][0] is None:
                self.select[2][-1][0] = text
        elif tag == "textarea" and self.area:
            self.area[0].fields.append((self.area[1], raw.removeprefix("\n")))
            self.area = None
        elif tag == "select" and self.select:
            owner, name, options, several, disabled = self.select
            owner.options[name] = [(value, label) for value, _, label in options]
            chosen = [value for value, selected, _ in options if selected] or ([] if several else [value for value, _, _ in options[:1]])
            if not disabled:
                owner.fields += [(name, value) for value in chosen]
            self.select = None
        elif tag == "form":
            self.current = None

    def form(self, action):
        for form in self.forms:
            if urllib.parse.urlsplit(form.action).path.endswith(action):
                extra = self.loose.get(form.id)
                if extra:
                    form.fields += extra.fields
                    form.names |= extra.names
                    form.options.update(extra.options)
                    self.loose.pop(form.id)
                return form
        raise AdminError("%s has no form %s" % (self.url, action))

    def link_id(self, prefix, text):
        for path, label in self.links:
            if path.startswith(prefix) and label == text:
                return path[len(prefix):].split("/")[0]
        raise AdminError("%s has no link %r" % (self.url, text))

    def error(self):
        return "; ".join(dict.fromkeys(self.messages)) or None


class Browser:
    def __init__(self, base, user, password):
        self.base = base
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.login = "Basic " + base64.b64encode(("%s:%s" % (user, password)).encode()).decode()

    def send(self, path, data=None, content_type="application/x-www-form-urlencoded", **headers):
        request = urllib.request.Request(urllib.parse.urljoin(self.base, path), data=data, headers={"Authorization": self.login, **headers})
        if data is not None:
            request.add_header("Content-Type", content_type)
        try:
            with self.opener.open(request, timeout=300) as response:
                return response.geturl(), response.read().decode(errors="replace")
        except urllib.error.HTTPError as failure:
            shown = Page(request.full_url, failure.read().decode(errors="replace")).error()
            raise AdminError("%s answered %d: %s" % (request.full_url, failure.code, shown))

    def open(self, path, notices=False):
        """The page. With `notices` it may show something in the style of an error."""
        page = Page(*self.send(path))
        return page if notices else self.checked(page)

    @staticmethod
    def checked(page):
        if page.error():
            raise AdminError("%s: %s" % (page.url, page.error()))
        return page

    def submit(self, form, **values):
        return self.checked(Page(*self.send(form.action, urllib.parse.urlencode(form.data(**values)).encode())))

    def upload(self, form, field, filename, kind, content):
        boundary = uuid.uuid4().hex
        parts = [b'--%s\r\nContent-Disposition: form-data; name="%s"\r\n\r\n%s\r\n' % (boundary.encode(), name.encode(), value.encode())
                 for name, value in form.data()]
        parts.append(b'--%s\r\nContent-Disposition: form-data; name="%s"; filename="%s"\r\nContent-Type: %s\r\n\r\n'
                     % (boundary.encode(), field.encode(), filename.encode(), kind.encode()) + content + b"\r\n--%s--\r\n" % boundary.encode())
        return self.checked(Page(*self.send(form.action, b"".join(parts), "multipart/form-data; boundary=" + boundary)))


def emblem(colors, size=256):
    """A plain round team logo: two slanted halves with a stripe between them."""
    first, second, line = (bytes.fromhex(color[1:]) + b"\xff" for color in colors)
    half, rows = size / 2, []
    for y in range(size):
        row = bytearray(b"\x00")
        for x in range(size):
            distance = ((x - half) ** 2 + (y - half) ** 2) ** .5
            slant = (x - half) + (y - half) * .5
            row += (b"\x00" * 4 if distance > half - 2 else line if distance > half - 14 or abs(slant) < 12 else first if slant < 0 else second)
        rows.append(bytes(row))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"".join(rows))) + chunk(b"IEND", b""))


class Admin:
    """What management does in CTC, and what the server owner does in Discord."""

    def __init__(self, browser, standin, season):
        self.browser, self.standin, self.season = browser, standin, season
        self.guild = self.discord("GET", "/sim/view/state?as=" + self.owner())
        self.channels = {channel["name"]: channel["id"] for channel in self.guild["channels"]}
        self.teams = {}

    # Discord

    def owner(self):
        with urllib.request.urlopen(self.standin + "/sim/guild") as response:
            self.server = json.loads(response.read())
        return self.server["owner_id"]

    def discord(self, method, path, body=None):
        request = urllib.request.Request(self.standin + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                         headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request) as response:
                return json.loads(response.read() or b"null")
        except urllib.error.HTTPError as failure:
            raise AdminError("%s answered %d: %s" % (path, failure.code, failure.read().decode()))

    def set_time(self, instant):
        self.discord("POST", "/sim/clock", {"instant": instant})

    def webhook(self, channel):
        return self.discord("POST", "/sim/view/webhook", {"as": self.server["owner_id"], "channelId": self.channels[channel]})["url"]

    def role(self, name):
        return next(role["id"] for role in self.server["roles"] if role["name"] == name)

    # Catalog

    def restore(self, seed):
        page = self.browser.open("/admin/backup")
        page = self.browser.upload(page.form("/admin/backup/import-preview"), "file", "catalog-seed.zip", "application/zip", seed)
        page = self.browser.submit(page.form("/admin/backup/import-confirm"))
        page = self.browser.submit(page.form("/admin/backup/import-execute"), acknowledged="true")
        if "/admin/backup" not in page.url:
            raise AdminError("The catalog was not restored")

    def apply_environment(self):
        _, text = self.browser.send("/admin/gt7-sync/environment")
        page = Page(self.browser.base + "/admin/gt7-sync/environment", text)
        choices = re.findall(r'<input type="checkbox" name="selectedTracks" value="([^"]+)"', text)
        if not choices:
            raise AdminError("Apply the track environment data: the reference offers no layout")
        self.browser.submit(page.form("/environment/apply"), selectedTracks=choices)

    def check_environment(self):
        form = self.browser.open("/admin/tracks/%s/edit" % self.track_id).form("/environment")
        if not dict(form.fields).get("timeOfDayText", "").strip():
            raise AdminError("Apply the track environment data: %s has no time of day" % self.season.setup.track)

    # Season

    def build(self):
        self.build_season()
        self.check_environment()
        for team in self.season.teams:
            self.build_team(team)
        for driver in self.season.free_drivers:
            self.create_driver(driver)
        self.build_matchdays()
        self.build_discord()
        self.build_channels()

    def build_season(self):
        s = self.season
        form = self.browser.open("/admin/seasons/new").form("/admin/seasons/save")
        page = self.browser.submit(form, name=s.name, year=s.year, number=s.number, lineupSize=6, active="true")
        if "/admin/seasons/" not in page.url or page.url.endswith("/new"):
            page = self.browser.open("/admin/seasons")
        self.season_id = self.browser.open("/admin/seasons").link_id("/admin/seasons/", "%d | #%d | %s" % (s.year, s.number, s.name))
        self.edit = "/admin/seasons/%s/edit" % self.season_id
        self.browser.submit(self.browser.open(self.edit).form("/lobby-rules"), lobbyRulesProfile="CTC_2027")
        page = self.browser.open(self.edit)
        self.browser.submit(page.form("/tracks/add"), trackIds=self.permitted_tracks())
        mode = page.form("/car-pool/mode")
        self.browser.submit(mode, **{next(name for name in mode.options): "CATEGORY_POOL"})
        for entry in s.categories:
            self.pool_entry(entry.label, lambda form, entry=entry: self.clauses(form, entry))
        for car in s.one_makes:
            self.pool_entry(car, lambda form, car=car: {"oneMakeCarId": self.car(form.options["oneMakeCarId"], car)}, "ONE_MAKE")
        self.browser.submit(self.browser.open(self.edit).form("/car-pool/freeze"))

    def permitted_tracks(self):
        page = self.browser.open("/admin/tracks")
        tracks = {label: path.split("/")[3] for path, label in page.links if re.fullmatch(r"/admin/tracks/[0-9a-f-]{36}(/edit)?", path)}
        self.track_id = tracks.get(self.season.setup.track)
        if self.track_id is None:
            raise AdminError("The catalog has no track %r" % self.season.setup.track)
        unknown = self.season.excluded_tracks - {name.strip() for name in tracks}
        if unknown:
            raise AdminError("The catalog has no excluded track %s" % ", ".join(sorted(unknown)))
        return [track for name, track in tracks.items() if name.strip() not in self.season.excluded_tracks and name != "Edit"]

    @staticmethod
    def car(options, name):
        found = [value for value, label in options if value and re.sub(r"\s*[—–-]\s*", " ", label, count=1).endswith(name)]
        if len(found) != 1:
            raise AdminError("The catalog has %d cars %r" % (len(found), name))
        return found[0]

    def pool_entry(self, label, values, kind="CATEGORY"):
        form = self.browser.open(self.edit).form("/car-pool/entries/save")
        if kind != "CATEGORY":
            form = self.browser.submit(form, entryType=kind, action="change-type").form("/car-pool/entries/save")
        try:
            self.browser.submit(form, label=label, action="save", **values(form))
        except AdminError as failure:
            raise AdminError("Pool entry %s: %s" % (label, failure))

    def clauses(self, form, entry):
        for _ in entry.clauses[1:]:
            grown = self.browser.submit(form, action="add-clause").form("/car-pool/entries/save")
            form.fields, form.names, form.options = grown.fields, grown.names, grown.options
        values = {}
        for index, (category, drivetrain, year) in enumerate(entry.clauses):
            name = "clauses[%d]." % index
            values[name + "category"] = form.option(name + "category", category)
            values[name + "drivetrain"] = form.option(name + "drivetrain", drivetrain) if drivetrain else ""
            values[name + "modelYear"] = year
        return values

    def build_team(self, team):
        colors = dict(zip(("primaryColor", "secondaryColor", "accentColor"), team.colors))
        page = self.browser.open("/admin/teams/new")
        self.browser.submit(page.form("/admin/teams/save"), name=team.name, shortName=team.short)
        self.teams[team.short] = self.browser.open("/admin/teams").link_id("/admin/teams/", team.short)
        path = "/admin/teams/%s/edit" % self.teams[team.short]
        self.browser.submit(self.browser.open(path).form("/admin/teams/save"), **colors)
        self.browser.upload(self.browser.open(path).form("/logo"), "logo", team.short.lower() + ".png", "image/png", emblem(team.colors))
        for name, short in team.subs:
            self.browser.submit(self.browser.open(path).form("/add-sub-team"), subName=name, subShortName=short)
            self.teams[short] = self.browser.open("/admin/teams").link_id("/admin/teams/", "↳ " + short)
        for short in [sub[1] for sub in team.subs] or [team.short]:
            self.browser.submit(self.browser.open(self.edit).form("/add-team"), teamId=self.teams[short])
        for driver in team.drivers:
            self.create_driver(driver, driver.split("_")[1])
        listed = self.browser.open("/admin/drivers")
        for driver in team.drivers:
            form = self.browser.open("/admin/drivers/%s/edit" % listed.link_id("/admin/drivers/", driver)).form("/assign")
            self.browser.submit(form, seasonId=self.season_id, teamId=self.teams[team.short])

    def create_driver(self, psn_id, name=None):
        self.browser.submit(self.browser.open("/admin/drivers/new").form("/admin/drivers/save"), psnId=psn_id, nickname=name or psn_id)

    def build_matchdays(self):
        for index in range(len(self.season.matchdays)):
            form = self.browser.open("/admin/matchdays/new?seasonId=" + self.season_id).form("/admin/matchdays/save")
            self.browser.submit(form, label="Match Day %d" % (index + 1), sortIndex=index)
        self.matchday_id = self.browser.open("/admin/matchdays?seasonId=" + self.season_id).link_id("/admin/matchdays/", "Match Day 1")
        for home, away in self.season.pairings:
            form = self.browser.open("/admin/matches/new?matchdayId=" + self.matchday_id).form("/admin/matches/save")
            self.browser.submit(form, homeTeamId=self.teams[home], awayTeamId=self.teams[away])
        self.match_id = self.browser.open("/admin/matchdays/" + self.matchday_id).matches[" ".join(self.season.pairings[0])]
        page = self.browser.open("/admin/matches/" + self.match_id)
        self.race_id = next(path.split("/")[3] for path, _ in page.links if re.fullmatch(r"/admin/races/[0-9a-f-]{36}", path))
        self.save_race(dateTime=self.season.start)

    def save_race(self, **values):
        self.browser.submit(self.browser.open("/admin/races/%s/edit" % self.race_id).form("/admin/races/save"), **values)

    # Discord configuration

    def build_discord(self):
        form = self.browser.open("/admin/discord-config").form("/admin/discord-config/save")
        self.browser.submit(form, guildId=self.server["id"], botApplicationId=self.server["application_id"],
                            currentMatchCategoryId=self.channels["Match Days"], announcementWebhookUrl=self.webhook("announcements"),
                            stewardsChannelId=self.channels["stewards"], teamManagerRoleId=self.role("Team Manager"),
                            incidentStaffRoleIds=",".join(self.role(name) for name in ("Stewards", "Management", "CTC Manager App")))
        for team in self.season.teams:
            if team.role:
                form = self.browser.open("/admin/teams/%s/edit" % self.teams[team.short]).form("/admin/teams/save")
                self.browser.submit(form, discordRoleId=self.role(team.role))
                form = self.browser.open("/admin/discord-config/picks").form("/bindings/save")
                self.browser.submit(form, seasonId=self.season_id, teamId=self.teams[team.short], channelId=self.channels[team.channel])
        for command in ("register-command", "register-lineup-command", "register-roster-command"):
            self.browser.submit(self.browser.open("/admin/discord-config/picks").form("/picks/" + command))
        self.discord("POST", "/api/v10/applications/%s/guilds/%s/commands" % (self.server["application_id"], self.server["id"]),
                     {"type": 1, "name": "incidents", "description": "Report and manage your own match incidents", "options": []})

    def build_channels(self):
        before = set(self.channels)
        self.post("create-discord-channel")
        state = self.discord("GET", "/sim/view/state?as=" + self.server["owner_id"])
        self.channels = {channel["name"]: channel["id"] for channel in state["channels"]}
        self.match_channel = next(name for name in self.channels if name not in before)

    def post(self, action):
        self.browser.submit(self.browser.open("/admin/matches/" + self.match_id).form("/%s/%s" % (self.match_id, action)))

    # Management during the season

    def open_picks(self):
        page = self.browser.open("/admin/matchdays/%s/edit-pairings" % self.matchday_id)
        self.browser.submit(page.form("/save-pairings"), picksOpen="true", pickDeadline=self.season.pick_deadline)

    def save_setup(self):
        s = self.season.setup
        form = self.browser.open("/admin/races/%s/edit" % self.race_id).form("/admin/races/save")
        entry = form.option("carPoolEntryId", next(label for _, label in form.options["carPoolEntryId"] if label.startswith(s.entry)))
        values = dict(carPoolEntryId=entry, trackId=self.track_id, numberOfLaps=s.laps, numberOfRequiredPitStops=s.pit_stops,
                      tyreWearMultiplier=s.tyre_wear, fuelConsumptionMultiplier=s.fuel, refuelingSpeed=s.refuelling, initialFuel=s.initial_fuel,
                      timeProgressionMode="MULTIPLIER", timeProgressionMultiplier=s.progression, weather=s.weather,
                      timeOfDay=s.time_of_day, availableTyres=list(s.available))
        # The cars of the entry and the mandatory tyres are offered only after a refresh.
        refresh = Form(form.action.replace("/save", "/refresh-choices"), form.fields, form.options, form.names)
        form = self.browser.submit(refresh, **values).form("/admin/races/save")
        self.browser.submit(form, carId=self.car(form.options["carId"], s.car), mandatoryTyres=list(s.mandatory))

    def post_settings(self):
        self.post("post-settings")

    def approve_pick(self):
        page = self.browser.open("/admin/matchday-picks/" + self.race_id, notices=True)
        self.browser.submit(page.form("/decision"), action="APPROVE", reason="Approved.", replaceExisting="true")

    def apply_lineup(self, short):
        page = self.browser.open("/admin/matchday-lineups/%s/%s" % (self.race_id, self.teams[short]))
        self.browser.submit(page.form("/apply"))

    def approve_requests(self, *titles):
        """Approves these open roster requests together, so that the team gets one message."""
        url, text = self.browser.send("/admin/roster-requests")
        boxes = {html.unescape(title): html.unescape(value) for value, title in
                 re.findall(r'<input type="checkbox" name="selected"[^>]*value="([^"]+)"[^>]*><strong>([^<]+)</strong>', text)}
        missing = [title for title in titles if title not in boxes]
        if missing:
            raise AdminError("No open roster request to approve: %s" % ", ".join(missing))
        self.browser.submit(Page(url, text).form("/roster-requests/approve-selected"), selected=[boxes[title] for title in titles])

    def reject_request(self, title, reason):
        url, text = self.browser.send("/admin/roster-requests")
        buttons = [button for button in re.findall(r"<button[^>]*>", text) if 'aria-label="Reject: %s"' % html.escape(title) in button]
        if len(buttons) != 1:
            raise AdminError("No open roster request to reject: %s" % title)
        path = re.search(r'formaction="([^"]+)/reject"', buttons[0]).group(1)
        form = Page(url, text).form(path + "/approve")
        self.browser.submit(Form(form.action.removesuffix("/approve") + "/reject", form.fields, form.options, form.names), reason=reason)

    def enter_lineups(self):
        """Fields the first six drivers of both filmed teams."""
        listed = self.browser.open("/admin/drivers")
        fielded = {"driver_" + listed.link_id("/admin/drivers/", driver): self.teams[short]
                   for short in self.season.pairings[0] for driver in self.season.team(short).drivers[:6]}
        self.browser.submit(self.browser.open("/admin/races/%s/lineup" % self.race_id).form("/races/%s/lineup" % self.race_id), **fielded)

    def post_lineups(self):
        self.post("post-lineups")

    def open_reporting(self):
        page = self.browser.open("/admin/matches/%s/incidents" % self.match_id)
        if any(form.action.endswith("/bind") for form in page.forms):
            page = self.browser.submit(page.form("/incidents/bind"))
        self.browser.submit(page.form("/window/open"), deadline=self.season.report_deadline, offset=self.season.report_offset)

    def publish_ruling(self, text):
        """Rules on the first reported case of the match."""
        page = self.browser.open("/admin/matches/%s/incidents" % self.match_id, notices=True)
        case = next((path for path, _ in page.links if re.fullmatch(r"/admin/incidents/[^/]+", path)), None)
        if case is None:
            raise AdminError("The match has no reported case")
        page = self.browser.submit(self.browser.open(case).form("/ruling/save"), text=text)
        self.browser.submit(page.form("/ruling/publish"))
