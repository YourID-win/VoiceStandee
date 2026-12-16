package com.yuaworks.voicestandee;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The voice chat inside a game: who is speaking there and who hears whom, as the game's server last said it ({@link GameServer}). It needs
 * no bot in any voice channel. The game sends no audio and no positions, only the state below, and all of it each time:
 *
 * <pre>
 * { "players": [ { "uuid": "...", "speaking": true, "hears": [ { "uuid": "...", "speaking": false } ] } ],
 *   "links":   [ { "uuid": "...", "code": "123456" } ],      codes the game has given out, to be typed into /standee link
 *   "unlink":  [ "..." ] }                                    players who undid their link in the game
 * </pre>
 *
 * The answer says who is linked, and which of the codes have been used: {@code { "linked": [ "..." ], "used": [ "123456" ] }}.
 */
final class GameVoice {

    /** Without news for this long, the game counts as gone, so that nobody is left speaking on an overlay. */
    static final long STALE_NANOS = TimeUnit.SECONDS.toNanos(5);

    /** How a person in the game looks. */
    record Face(String name, String avatar) {
    }

    /** Looks people up; empty while it is not known (yet), or if they are not in that server. */
    interface Faces {
        Optional<Face> find(long guild, long user);
    }

    enum LinkResult {
        LINKED, WRONG_CODE, GAME_AWAY
    }

    private record Player(boolean speaking, Map<UUID, Boolean> hears) {
    }

    private record State(long at, Map<UUID, Player> players, Map<String, UUID> codes) {
    }

    private final StandeeStore store;
    private final GameLinks links;
    private final Faces faces;
    private final Runnable onChange;
    private final LongSupplier nanoClock;
    private final Set<String> used = new HashSet<>();
    private volatile State state;

    GameVoice(StandeeStore store, GameLinks links, Faces faces, Runnable onChange, LongSupplier nanoClock) {
        this.store = store;
        this.links = links;
        this.faces = faces;
        this.onChange = onChange;
        this.nanoClock = nanoClock;
    }

    /**
     * Takes the state in and answers it.
     *
     * @throws RuntimeException if it is not what it should be (nothing is changed then)
     * @throws IOException      if a link could not be undone (the game asks again)
     */
    String receive(String json) throws IOException {
        DataObject root = DataObject.fromJson(json);
        Map<UUID, Player> players = new HashMap<>();
        DataArray list = root.getArray("players");
        for (int i = 0; i < list.length(); i++) {
            DataObject p = list.getObject(i);
            Map<UUID, Boolean> hears = new HashMap<>();
            DataArray heard = p.getArray("hears");
            for (int j = 0; j < heard.length(); j++) {
                hears.put(uuid(heard.getObject(j)), heard.getObject(j).getBoolean("speaking"));
            }
            players.put(uuid(p), new Player(p.getBoolean("speaking"), Map.copyOf(hears)));
        }
        Map<String, UUID> codes = new HashMap<>();
        DataArray given = root.getArray("links");
        for (int i = 0; i < given.length(); i++) {
            codes.put(given.getObject(i).getString("code"), uuid(given.getObject(i)));
        }
        List<UUID> undo = new ArrayList<>();
        DataArray unlink = root.getArray("unlink");
        for (int i = 0; i < unlink.length(); i++) {
            undo.add(UUID.fromString(unlink.getString(i)));
        }

        boolean changed = false;
        DataObject answer;
        synchronized (this) {
            for (UUID player : undo) {
                changed |= links.unlink(player);
            }
            State before = state;
            state = new State(nanoClock.getAsLong(), Map.copyOf(players), Map.copyOf(codes));
            changed |= before == null || !before.players().equals(players);
            used.retainAll(codes.keySet());
            answer = DataObject.empty()
                    .put("linked", DataArray.fromCollection(links.players().stream().map(UUID::toString).toList()))
                    .put("used", DataArray.fromCollection(used));
        }
        if (changed) {
            onChange.run();
        }
        return answer.toString();
    }

    private static UUID uuid(DataObject o) {
        return UUID.fromString(o.getString("uuid"));
    }

    private State fresh() {
        State s = state;
        return s == null || nanoClock.getAsLong() - s.at() > STALE_NANOS ? null : s;
    }

    /** Forgets a state that has become too old. To be called every second or so. */
    void sweep() {
        synchronized (this) {
            if (state == null || fresh() != null) {
                return;
            }
            state = null;
        }
        onChange.run();
    }

    /** Links whoever was given this code in the game. A code works once. */
    LinkResult link(String code, long user, long guild) throws IOException {
        synchronized (this) {
            State s = fresh();
            if (s == null) {
                return LinkResult.GAME_AWAY;
            }
            UUID player = s.codes().get(code);
            if (player == null || used.contains(code)) {
                return LinkResult.WRONG_CODE;
            }
            links.link(player, user, guild);
            used.add(code);
        }
        onChange.run();
        return LinkResult.LINKED;
    }

    /** @return whether there was a link */
    boolean unlink(long user) throws IOException {
        boolean had;
        synchronized (this) {
            Optional<UUID> player = links.playerOf(user);
            had = player.isPresent() && links.unlink(player.get());
        }
        if (had) {
            onChange.run();
        }
        return had;
    }

    /** What the streamer's overlay shows while they are in the game: themselves, and whoever they can hear. */
    Snapshot snapshot(long streamer) {
        State s = fresh();
        UUID self = links.playerOf(streamer).orElse(null);
        GameLinks.Link link = self == null ? null : links.of(self).orElse(null);
        Player me = s == null || link == null ? null : s.players().get(self);
        if (me == null) {
            return Snapshot.EMPTY;
        }
        Map<Long, Boolean> speaking = new HashMap<>();
        me.hears().forEach((player, speaks) -> links.of(player).ifPresent(l -> speaking.put(l.user(), speaks)));
        speaking.put(streamer, me.speaking());
        List<Long> order = new ArrayList<>(speaking.keySet());
        order.sort(Comparator.<Long, Boolean>comparing(id -> id != streamer).thenComparing(Comparator.naturalOrder()));
        Set<Long> hidden = store.hidden(streamer);
        List<Snapshot.Person> people = new ArrayList<>();
        for (long id : order) {
            faces.find(link.guild(), id).ifPresent(face -> {
                String img = hidden.contains(id) ? null : store.imageKey(link.guild(), id).map(k -> "/img/" + k + ".png").orElse(null);
                people.add(new Snapshot.Person(Long.toString(id), face.name(), img, face.avatar(), speaking.get(id)));
            });
        }
        return new Snapshot(true, people);
    }
}
