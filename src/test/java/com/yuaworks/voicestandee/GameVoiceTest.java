package com.yuaworks.voicestandee;

import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameVoiceTest {

    private static final long GUILD = 7;
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);
    private static final UUID STRANGER = new UUID(0, 3);

    @TempDir
    Path dir;

    private StandeeStore store;
    private GameLinks links;
    private GameVoice game;
    private long now = 1;
    private int changes;

    @BeforeEach
    void start() throws Exception {
        store = new StandeeStore(dir);
        links = new GameLinks(dir);
        game = new GameVoice(store, links, (guild, user) -> user == 999 ? Optional.empty()
                : Optional.of(new GameVoice.Face("name" + user, "avatar" + user)), () -> changes++, () -> now);
    }

    private static String state(String players, String codes, String unlink) {
        return "{\"players\":[" + players + "],\"links\":[" + codes + "],\"unlink\":[" + unlink + "]}";
    }

    private static String player(UUID id, boolean speaking, String hears) {
        return "{\"uuid\":\"" + id + "\",\"speaking\":" + speaking + ",\"hears\":[" + hears + "]}";
    }

    private static String hears(UUID id, boolean speaking) {
        return "{\"uuid\":\"" + id + "\",\"speaking\":" + speaking + "}";
    }

    private static String code(UUID id, String code) {
        return "{\"uuid\":\"" + id + "\",\"code\":\"" + code + "\"}";
    }

    @Test
    void aCodeFromTheGameLinksOnceAndTheGameIsTold() throws Exception {
        assertEquals(GameVoice.LinkResult.GAME_AWAY, game.link("123456", 10, GUILD));
        game.receive(state("", code(A, "123456"), ""));
        assertEquals(GameVoice.LinkResult.WRONG_CODE, game.link("000000", 10, GUILD));
        assertEquals(GameVoice.LinkResult.LINKED, game.link("123456", 10, GUILD));
        assertEquals(GameVoice.LinkResult.WRONG_CODE, game.link("123456", 11, GUILD));

        DataObject answer = DataObject.fromJson(game.receive(state("", code(A, "123456"), "")));
        assertEquals(List.of(A.toString()), answer.getArray("linked").toList());
        assertEquals(List.of("123456"), answer.getArray("used").toList());
        // once the game has dropped the code, it need not be remembered
        assertEquals(List.of(), DataObject.fromJson(game.receive(state("", "", ""))).getArray("used").toList());
        assertEquals(Optional.of(new GameLinks.Link(10, GUILD)), new GameLinks(dir).of(A));
    }

    @Test
    void theOverlayShowsTheStreamerAndWhoTheyHear() throws Exception {
        links.link(A, 10, GUILD);
        links.link(B, 5, GUILD);
        game.receive(state(player(A, false, hears(B, true) + "," + hears(STRANGER, true)) + "," + player(B, true, ""), "", ""));
        Snapshot shown = game.snapshot(10);
        assertTrue(shown.live());
        assertEquals(List.of(new Snapshot.Person("10", "name10", null, "avatar10", false),
                new Snapshot.Person("5", "name5", null, "avatar5", true)), shown.people());
        assertEquals(List.of("5"), game.snapshot(5).people().stream().map(Snapshot.Person::id).toList());
        assertEquals(Snapshot.EMPTY, game.snapshot(77));
    }

    @Test
    void thePicturesAreThoseOfTheServerAndHiddenPeopleHaveNone() throws Exception {
        links.link(A, 10, GUILD);
        links.link(B, 5, GUILD);
        store.setImage(5, 8, new byte[] {1});
        String state = state(player(A, false, hears(B, false)), "", "");
        game.receive(state);
        assertEquals(null, game.snapshot(10).people().get(1).img());
        store.setImage(5, GUILD, new byte[] {1});
        assertTrue(game.snapshot(10).people().get(1).img().startsWith("/img/"));
        store.hide(10, 5);
        assertEquals(null, game.snapshot(10).people().get(1).img());
    }

    @Test
    void somebodyWhoIsNotInTheServerIsLeftOut() throws Exception {
        links.link(A, 10, GUILD);
        links.link(B, 999, GUILD);
        game.receive(state(player(A, false, hears(B, false)), "", ""));
        assertEquals(1, game.snapshot(10).people().size());
    }

    @Test
    void withoutNewsForFiveSecondsNobodyIsShown() throws Exception {
        links.link(A, 10, GUILD);
        game.receive(state(player(A, true, ""), code(A, "123456"), ""));
        now += GameVoice.STALE_NANOS;
        game.sweep();
        assertTrue(game.snapshot(10).live());
        int before = changes;
        now++;
        assertEquals(Snapshot.EMPTY, game.snapshot(10));
        assertEquals(GameVoice.LinkResult.GAME_AWAY, game.link("123456", 10, GUILD));
        game.sweep();
        game.sweep();
        assertEquals(before + 1, changes);
    }

    @Test
    void onlyAChangeIsPassedOn() throws Exception {
        String state = state(player(A, true, ""), "", "");
        game.receive(state);
        int before = changes;
        game.receive(state);
        assertEquals(before, changes);
        game.receive(state(player(A, false, ""), "", ""));
        assertEquals(before + 1, changes);
    }

    @Test
    void aLinkIsOneToOneAndUndoneFromEitherSide() throws Exception {
        links.link(A, 10, GUILD);
        links.link(B, 10, GUILD);
        assertEquals(Optional.empty(), links.of(A));
        links.link(B, 11, GUILD);
        assertEquals(Optional.empty(), links.playerOf(10));

        assertFalse(game.unlink(10));
        assertTrue(game.unlink(11));
        links.link(A, 10, GUILD);
        DataObject answer = DataObject.fromJson(game.receive(state("", "", "\"" + A + "\"")));
        assertEquals(List.of(), answer.getArray("linked").toList());
        assertTrue(new GameLinks(dir).players().isEmpty());
    }

    @Test
    void brokenNewsChangesNothing() throws Exception {
        links.link(A, 10, GUILD);
        game.receive(state(player(A, true, ""), "", ""));
        assertThrows(RuntimeException.class, () -> game.receive("{}"));
        assertThrows(RuntimeException.class, () -> game.receive(state("{\"uuid\":\"x\"}", "", "\"" + A + "\"")));
        assertTrue(game.snapshot(10).people().get(0).speaking());
    }

    @Test
    void theGameServerTakesJsonOnly() throws Exception {
        GameServer server = new GameServer(0, game);
        server.start();
        try (HttpClient http = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://127.0.0.1:" + server.port() + "/game");
            HttpRequest.Builder json = HttpRequest.newBuilder(uri).header("Content-Type", "application/json");
            assertEquals(200, status(http, json.copy().POST(HttpRequest.BodyPublishers.ofString(state("", "", ""))).build()));
            assertEquals(400, status(http, json.copy().POST(HttpRequest.BodyPublishers.ofString("nonsense")).build()));
            assertEquals(413, status(http, json.copy().POST(HttpRequest.BodyPublishers.ofString("x".repeat(300_000))).build()));
            assertEquals(405, status(http, json.copy().GET().build()));
            assertEquals(405, status(http, HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString(state("", "", ""))).build()));
            assertEquals(404, status(http, json.copy().uri(uri.resolve("/other")).GET().build()));
        } finally {
            server.stop();
        }
    }

    private static int status(HttpClient http, HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
