"""Title and description for a guide's upload."""

from guides.timeline import QUESTIONS

WEBSITE = "https://tinyurl.com/communityteamcup"


def title(guide):
    return "%s with /%s | CTC Discord Guide" % (guide.title, guide.name)


def description(guide, chapters, track):
    parts = [guide.about, "\n".join(guide.facts), "Remember\n" + "\n".join("• " + line for line in guide.closing), "Chapters\n" + chapters.strip(),
             QUESTIONS + "\nCommunity Team Cup: " + WEBSITE,
             "The teams, drivers and results in this video are invented."]
    if track:
        parts.append("Music: " + track)
    return "\n\n".join(parts + ["#GranTurismo7 #GT7 #CommunityTeamCup"]) + "\n"
