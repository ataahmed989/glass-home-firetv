package app.glasshome.launcher;

import java.util.ArrayList;
import java.util.List;

/** What a browse page (Movies, TV Shows, Sports) shows: a hero carousel and shelves of cards. */
final class PageModel {
    enum Style {
        LANDSCAPE,  // 16:9 artwork, title and a detail line underneath
        RANKED,     // 2:3 poster beside a large rank number (Top 10)
        SCORE,      // a game: team colours, logos, score or start time
        CONTINUE    // as LANDSCAPE, with how far it has been watched (FirePlayer's Continue Watching)
    }

    /** A button on the hero or on a detail page. */
    static final class Action {
        final String label;
        final String appKey;     // the app it opens, or null
        final boolean details;   // opens the detail page instead

        Action(String label, String appKey, boolean details) {
            this.label = label;
            this.appKey = appKey;
            this.details = details;
        }

        static Action open(String label, String appKey) {
            return new Action(label, appKey, false);
        }

        static Action details() {
            return new Action("Details", null, true);
        }
    }

    /** One hero slide, or the content of a detail page. */
    static final class Feature {
        String label = "", title = "", meta = "", body = "";
        /** The hero's info pods, from the title's or game's own facts (see {@link HeroLook}); the meta line when none. */
        final List<HeroLook.Pod> pods = new ArrayList<>();
        String imageUrl, logoUrl;
        Sports.Game game;
        String note;                                   // e.g. "Not streaming on your apps"
        final List<String[]> facts = new ArrayList<>();  // detail page: {"Starring", "…"}
        final List<Action> actions = new ArrayList<>();
        Object ref;                                    // the Tmdb.Title or Sports.Game behind it
    }

    static final class Card {
        String title = "", subtitle = "";
        String imageUrl;          // backdrop (16:9) or poster (2:3)
        int rank;
        Sports.Game game;
        String id;                // what it shows, where that outlives a refresh (Continue Watching's)
        float progress = -1f;     // how far it has been watched, 0 to 1; -1 for none
        Object ref;
    }

    static final class Shelf {
        final String title;
        final Style style;
        final List<Card> cards = new ArrayList<>();

        Shelf(String title, Style style) {
            this.title = title;
            this.style = style;
        }
    }

    final List<Feature> hero = new ArrayList<>();
    final List<Shelf> shelves = new ArrayList<>();
    String credit = "";
}
