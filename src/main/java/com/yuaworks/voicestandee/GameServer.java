package com.yuaworks.voicestandee;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * Where the game's server says who is speaking ({@code POST /game}, see {@link GameVoice}). It listens on this machine only, whatever the
 * settings say, and on a port of its own, so that the public address of the overlays does not lead to it.
 */
final class GameServer {

    private static final Logger LOG = LoggerFactory.getLogger(GameServer.class);
    private static final int MAX_BYTES = 256 * 1024;

    private final GameVoice game;
    private final HttpServer http;

    GameServer(int port, GameVoice game) throws IOException {
        this.game = game;
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        this.http.createContext("/", this::handle);
        this.http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }

    void start() {
        http.start();
    }

    void stop() {
        http.stop(0);
    }

    int port() {
        return http.getAddress().getPort();
    }

    private void handle(HttpExchange ex) {
        try {
            if (!"/game".equals(ex.getRequestURI().getPath())) {
                reply(ex, 404, "");
                return;
            }
            // a web page cannot send this content type to another address without asking first, which is never answered
            String type = ex.getRequestHeaders().getFirst("Content-Type");
            if (!"POST".equals(ex.getRequestMethod()) || type == null || !type.startsWith("application/json")) {
                reply(ex, 405, "");
                return;
            }
            byte[] body = ex.getRequestBody().readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) {
                reply(ex, 413, "");
                return;
            }
            String answer;
            try {
                answer = game.receive(new String(body, StandardCharsets.UTF_8));
            } catch (IOException e) {
                LOG.warn("Could not save the links with the game", e);
                reply(ex, 500, "");
                return;
            } catch (RuntimeException e) {
                reply(ex, 400, "");
                return;
            }
            reply(ex, 200, answer);
        } catch (IOException e) {
            // the other side went away
        } finally {
            ex.close();
        }
    }

    private static void reply(HttpExchange ex, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
    }
}
