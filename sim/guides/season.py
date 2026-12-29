"""The invented season of the video guides, under the rules of the real season 2027."""

import dataclasses
import datetime


@dataclasses.dataclass(frozen=True)
class Entry:
    label: str
    clauses: tuple  # (category, drivetrain, model year); an empty text means any


@dataclasses.dataclass(frozen=True)
class Team:
    short: str
    name: str
    colors: tuple
    drivers: tuple
    subs: tuple = ()  # (name, short name)
    role: str = ""
    channel: str = ""


@dataclasses.dataclass(frozen=True)
class Setup:
    entry: str
    car: str
    track: str
    laps: int
    lap_seconds: int
    tyre_wear: int
    fuel: int
    refuelling: int
    initial_fuel: str
    pit_stops: int
    available: tuple
    mandatory: tuple
    progression: int
    weather: str
    time_of_day: str


@dataclasses.dataclass(frozen=True)
class Season:
    name: str
    year: int
    number: int
    categories: tuple
    one_makes: tuple
    excluded_tracks: frozenset
    matchdays: tuple
    teams: tuple
    pairings: tuple
    start: str
    pick_deadline: str
    report_deadline: str
    report_offset: str
    setup: Setup

    def team(self, short):
        return next(team for team in self.teams if team.short == short)


def _team(short, name, colors, surnames, **more):
    return Team(short, name, colors, tuple("%s_%s" % (short, surname) for surname in surnames.split()), **more)


TEAMS = (
    _team("NGR", "Northgate Racing", ("#c0392b", "#ffffff", "#1c1c1c"), "Marlow Hawke Lindqvist Tamsin Reyes Kolb Ashby Vance",
          role="Northgate Racing", channel="northgate-racing"),
    _team("SLM", "Silverline Motorsport", ("#2471a3", "#d5d8dc", "#0b2239"), "Okafor Verrin Dacosta Pike Sorel Brandt Mirza Elwood",
          role="Silverline Motorsport", channel="silverline-motorsport"),
    _team("BCR", "Blackcliff Racing", ("#2c3e50", "#e67e22", "#ffffff"), "Farrow Ingram Coyle Maddox Renner Sato"),
    _team("HBR", "Harbourside Racing", ("#16a085", "#ffffff", "#0e6655"), "Keating Nolan Osei Petrov Quint Rowe"),
    _team("KXM", "Kestrel Motorsport", ("#8e44ad", "#f1c40f", "#ffffff"), "Aldous Beck Corrie Dunne Ekstrom Finch"),
    _team("OWR", "Oakwell Racing", ("#27ae60", "#ffffff", "#145a32"), "Garrick Holt Iversen Jarvis Kwan Lowe"),
    _team("PLR", "Polaris Lane Racing", ("#5dade2", "#1b2631", "#ffffff"), "Mercer Nyberg Ortega Pell Quayle Rossi"),
    _team("RMR", "Redmoor Racing", ("#922b21", "#f5b041", "#ffffff"), "Sayer Tully Ueda Vasko Weir Yates"),
    _team("TSR", "Tidestone Racing", ("#117a65", "#aed6f1", "#ffffff"), "Abara Blom Castell Drury Eames Frost"),
    _team("WVR", "Wavecrest Racing", ("#1f618d", "#f7dc6f", "#ffffff"), "Grady Hallam Ishida Jonker Kerr Lund"),
    _team("CDG", "Cinderglen", ("#ca6f1e", "#ffffff", "#1c1c1c"),
          "Moss Nadir Oakes Prior Quill Ridley Stroud Thorne Upton Voss Wexler Zeller",
          subs=(("Cinderglen Blue", "CDG Blue"), ("Cinderglen Gold", "CDG Gold"))),
)

CATEGORIES = (
    Entry("Gr.1 Hypercars (2021–2025)", tuple(("Gr.1", "", str(year)) for year in range(2021, 2026))),
    Entry("Gr.1 LMPs (2016)", (("Gr.1", "", "2016"),)),
    Entry("Gr.2 Super GTs (2016)", (("Gr.2", "", "2016"),)),
    Entry("Gr.2 Super GTs (2008)", (("Gr.2", "", "2008"),)),
    Entry("Gr.B", (("Gr.B", "", ""),)),
    Entry("Gr.3 FRs", (("Gr.3", "FR", ""),)),
    Entry("Gr.3 MRs & RRs", (("Gr.3", "MR", ""), ("Gr.3", "RR", ""))),
    Entry("Gr.4 AWDs", (("Gr.4", "4WD", ""),)),
    Entry("Gr.4 FFs", (("Gr.4", "FF", ""),)),
    Entry("Gr.4 FRs", (("Gr.4", "FR", ""),)),
    Entry("Gr.4 MRs", (("Gr.4", "MR", ""),)),
)

ONE_MAKES = (
    "Alpine A110 '17", "Caterham Seven Superlight R500 '08", "Gran Turismo Red Bull X2014 Junior", "Honda Civic Si Group A version '87",
    "KTM X-BOW R '12", "Mazda Roadster Touring Car", "Peugeot 205 GTI '88", "Renault Clio V6 24V '00", "Subaru WRX STI Isle of Man '16",
    "Toyota GR Yaris RZ \"High performance\" '20",
)


def _both_ways(*names):
    return {name + suffix for name in names for suffix in ("", " Reverse")}


# Some layouts have two spellings, because an older catalog named them differently.
EXCLUDED_TRACKS = frozenset(
    _both_ways("BB Raceway", "Blue Moon Bay Speedway", "Colorado Springs - Lake", "Fishermans Ranch", "Lake Louise - Long Track",
               "Lake Louise - Short Track", "Lake Louise - Tri-Oval", "Lake Louise Long Track", "Lake Louise Short Track", "Lake Louise Tri-Oval",
               "Sardegna - Windmills", "Willow Springs International Raceway - Horse Thief Mile",
               "Willow Springs International Raceway - Streets of Willow Springs")
    | {"Brands Hatch - Grand Prix Circuit", "Brands Hatch - Indy Circuit", "Circuit de Barcelona-Catalunya - GP Layout",
       "Circuit de Barcelona-Catalunya - GP Layout No Chicane", "Circuit de Barcelona-Catalunya - National Layout",
       "Circuit de Barcelona-Catalunya - Rallycross Layout", "Circuit de Barcelona-Catalunya Rallycross Layout", "Daytona - Road Course",
       "Daytona - Tri-Oval", "Daytona Tri-Oval", "Fuji International Speedway - Short", "Goodwood - Motor Circuit", "Northern Isle Speedway",
       "Nürburgring Nordschleife Tourist", "Red Bull Ring - Short Track", "Special Stage Route X", "Suzuka Circuit - East Course",
       "Watkins Glen - Long Course", "Watkins Glen - Short Course", "Willow Springs International Raceway - Big Willow"})

SEASON = Season(
    name="CTC 2027", year=2027, number=5, categories=CATEGORIES, one_makes=ONE_MAKES, excluded_tracks=EXCLUDED_TRACKS,
    matchdays=tuple(datetime.date(2027, month, day)
                    for month, day in ((3, 19), (4, 16), (5, 14), (6, 18), (8, 20), (9, 17), (10, 22), (11, 19))),
    teams=TEAMS,
    pairings=(("NGR", "SLM"), ("BCR", "HBR"), ("KXM", "OWR"), ("PLR", "RMR"), ("TSR", "CDG Blue"), ("CDG Gold", "WVR")),
    start="2027-03-20T19:00", pick_deadline="2027-03-05T22:00", report_deadline="2027-03-21T20:00", report_offset="+01:00",
    setup=Setup(entry="Gr.3 FRs", car="Mercedes-AMG GT3 '16", track="Circuit de Spa-Francorchamps", laps=20, lap_seconds=138, tyre_wear=4,
                fuel=2, refuelling=5, initial_fuel="Default", pit_stops=1, available=("RH", "RM", "RS"), mandatory=("RM",), progression=5, weather="Preset S05",
                time_of_day="Afternoon"),
)


def _key(name):
    return "".join(character for character in name.lower() if character.isalnum())


def problems(real_names, season=SEASON):
    """The invented names that also stand in the given list of real ones."""
    real = {_key(name) for name in real_names} - {""}
    invented = [name for team in season.teams for name in (team.name, *(sub[0] for sub in team.subs), *team.drivers)]
    return [name for name in invented if _key(name) in real]
