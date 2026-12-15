package app.glasshome.launcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The teams that can be followed in Home Screen settings, Sports Teams, league by league. Most lists are
 * written here (stable leagues, and the big teams only where that is what's offered); the Premier League,
 * LaLiga and the Champions League change each season, so theirs come from ESPN when that league is opened
 * (kept on disk for a day). Nothing here is held once the window closes.
 */
final class TeamCatalog {
    private static final String API = "https://site.api.espn.com/apis/site/v2/sports/";
    private static final String CDN = "https://a.espncdn.com/i/";
    private static final long LIST_AGE = 24 * 3600_000L;

    static final class Team {
        /** The followed key: "league:ABBR" as {@link Sports} matches it. */
        final String key, name, logo;

        Team(String key, String name, String logo) {
            this.key = key;
            this.name = name;
            this.logo = logo;
        }
    }

    static final class Group {
        /** The league's key in followed teams ("nba", "epl", … "intl"). */
        final String key, name, logo, monogram;
        /** ESPN's path for a list fetched when opened; null when the list is written here. */
        final String path;
        private final List<Team> written;

        Group(String key, String name, String logo, String monogram, String path, List<Team> written) {
            this.key = key;
            this.name = name;
            this.logo = logo;
            this.monogram = monogram;
            this.path = path;
            this.written = written;
        }

        boolean fetched() {
            return path != null;
        }

        /** The teams: at once when written here, otherwise from ESPN (call off the main thread). */
        List<Team> teams(Context context) throws Exception {
            if (path == null) return written;
            String body = Net.cached(context, API + path + "/teams?limit=500", null, LIST_AGE);
            JSONArray leagues = new JSONObject(body).getJSONArray("sports").getJSONObject(0).getJSONArray("leagues");
            JSONArray list = leagues.getJSONObject(0).getJSONArray("teams");
            List<Team> out = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject t = list.getJSONObject(i).getJSONObject("team");
                String abbr = t.optString("abbreviation", "");
                if (abbr.isEmpty()) continue;
                JSONArray logos = t.optJSONArray("logos");
                String logo = logos != null && logos.length() > 0 ? logos.getJSONObject(0).optString("href", "") : "";
                out.add(new Team(key + ":" + abbr, t.optString("shortDisplayName", t.optString("displayName", abbr)), logo));
            }
            Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
            return out;
        }
    }

    /** "ABBR=Name" pairs, each team's logo at ESPN by its abbreviation ({@code sport}/500/abbr.png). */
    private static List<Team> byAbbr(String key, String sport, String... pairs) {
        List<Team> out = new ArrayList<>();
        for (String p : pairs) {
            int eq = p.indexOf('=');
            String abbr = p.substring(0, eq);
            out.add(new Team(key + ":" + abbr, p.substring(eq + 1),
                    CDN + "teamlogos/" + sport + "/500/" + abbr.toLowerCase(java.util.Locale.US) + ".png"));
        }
        return Collections.unmodifiableList(out);
    }

    /** "ABBR=Name#id" triples, each team's logo at ESPN by its id ({@code sport}/500/id.png). */
    private static List<Team> byId(String key, String sport, String... triples) {
        List<Team> out = new ArrayList<>();
        for (String p : triples) {
            int eq = p.indexOf('='), hash = p.indexOf('#');
            out.add(new Team(key + ":" + p.substring(0, eq), p.substring(eq + 1, hash),
                    CDN + "teamlogos/" + sport + "/500/" + p.substring(hash + 1) + ".png"));
        }
        return Collections.unmodifiableList(out);
    }

    private static String soccerLogo(int id) {
        return CDN + "leaguelogos/soccer/500/" + id + ".png";
    }

    /** The leagues, in the order the user asked for them. */
    static final List<Group> GROUPS = Collections.unmodifiableList(java.util.Arrays.asList(
            new Group("nba", "NBA", CDN + "teamlogos/leagues/500/nba.png", "NBA", null, byAbbr("nba", "nba",
                    "ATL=Hawks", "BOS=Celtics", "BKN=Nets", "CHA=Hornets", "CHI=Bulls", "CLE=Cavaliers", "DAL=Mavericks",
                    "DEN=Nuggets", "DET=Pistons", "GS=Warriors", "HOU=Rockets", "IND=Pacers", "LAC=Clippers", "LAL=Lakers",
                    "MEM=Grizzlies", "MIA=Heat", "MIL=Bucks", "MIN=Timberwolves", "NO=Pelicans", "NY=Knicks", "OKC=Thunder",
                    "ORL=Magic", "PHI=76ers", "PHX=Suns", "POR=Trail Blazers", "SAC=Kings", "SA=Spurs", "TOR=Raptors",
                    "UTAH=Jazz", "WSH=Wizards")),
            new Group("epl", "Premier League", soccerLogo(23), "EPL", "soccer/eng.1", null),
            new Group("laliga", "LaLiga", soccerLogo(15), "LIGA", "soccer/esp.1", null),
            new Group("ucl", "Champions League", soccerLogo(2), "UCL", "soccer/uefa.champions", null),
            new Group("bundesliga", "Bundesliga", soccerLogo(10), "BUN", null, byId("bundesliga", "soccer",
                    "MUN=Bayern Munich#132", "DOR=Dortmund#124", "B04=Leverkusen#131", "RBL=RB Leipzig#11420",
                    "SGE=Frankfurt#125", "VFB=Stuttgart#134", "BMG=Gladbach#268", "S04=Schalke#133")),
            new Group("ligue1", "Ligue 1", soccerLogo(9), "L1", null, byId("ligue1", "soccer",
                    "PSG=PSG#160", "OLM=Marseille#176", "LYON=Lyon#167", "MON=Monaco#174", "LILL=Lille#166",
                    "NICE=Nice#2502", "RCL=Lens#175")),
            new Group("college-football", "College Football", null, "CFB", null, byId("college-football", "ncaa",
                    "OSU=Ohio State#194", "MICH=Michigan#130", "ALA=Alabama#333", "UGA=Georgia#61", "TEX=Texas#251",
                    "LSU=LSU#99", "ND=Notre Dame#87", "USC=USC#30", "ORE=Oregon#2483", "PSU=Penn State#213",
                    "CLEM=Clemson#228", "FSU=Florida State#52", "FLA=Florida#57", "OU=Oklahoma#201", "TENN=Tennessee#2633",
                    "AUB=Auburn#2", "TA&M=Texas A&M#245", "MIA=Miami#2390")),
            new Group("college-basketball", "College Basketball", null, "CBB", null, byId("college-basketball", "ncaa",
                    "DUKE=Duke#150", "UNC=North Carolina#153", "UK=Kentucky#96", "KU=Kansas#2305", "CONN=UConn#41",
                    "GONZ=Gonzaga#2250", "VILL=Villanova#222", "MSU=Michigan State#127", "ARIZ=Arizona#12", "UCLA=UCLA#26",
                    "OSU=Ohio State#194", "HOU=Houston#248", "PUR=Purdue#2509", "IU=Indiana#84", "SYR=Syracuse#183",
                    "LOU=Louisville#97", "BAY=Baylor#239", "AUB=Auburn#2", "TENN=Tennessee#2633", "ALA=Alabama#333",
                    "FLA=Florida#57")),
            new Group("mls", "MLS", CDN + "teamlogos/leagues/500/mls.png", "MLS", null, byId("mls", "soccer",
                    "MIA=Inter Miami#20232", "LAFC=LAFC#18966", "LA=LA Galaxy#187", "SEA=Seattle#9726", "ATL=Atlanta#18418",
                    "NYC=NYCFC#17606", "RBNY=Red Bull NY#190", "CLB=Columbus#183", "CIN=Cincinnati#18267",
                    "PHI=Philadelphia#10739")),
            new Group("nfl", "NFL", CDN + "teamlogos/leagues/500/nfl.png", "NFL", null, byAbbr("nfl", "nfl",
                    "ARI=Cardinals", "ATL=Falcons", "BAL=Ravens", "BUF=Bills", "CAR=Panthers", "CHI=Bears", "CIN=Bengals",
                    "CLE=Browns", "DAL=Cowboys", "DEN=Broncos", "DET=Lions", "GB=Packers", "HOU=Texans", "IND=Colts",
                    "JAX=Jaguars", "KC=Chiefs", "LV=Raiders", "LAC=Chargers", "LAR=Rams", "MIA=Dolphins", "MIN=Vikings",
                    "NE=Patriots", "NO=Saints", "NYG=Giants", "NYJ=Jets", "PHI=Eagles", "PIT=Steelers", "SF=49ers",
                    "SEA=Seahawks", "TB=Buccaneers", "TEN=Titans", "WSH=Commanders")),
            new Group(Sports.INTL, "National Teams", soccerLogo(4), "INTL", null, byAbbr(Sports.INTL, "countries",
                    "USA=USA", "MEX=Mexico", "CAN=Canada", "BRA=Brazil", "ARG=Argentina", "FRA=France", "ENG=England",
                    "ESP=Spain", "GER=Germany", "POR=Portugal", "NED=Netherlands", "ITA=Italy", "BEL=Belgium",
                    "CRO=Croatia", "URU=Uruguay", "COL=Colombia", "MAR=Morocco", "JPN=Japan"))));

    private TeamCatalog() {
    }
}
