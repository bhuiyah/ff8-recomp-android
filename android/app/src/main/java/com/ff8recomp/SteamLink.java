package com.ff8recomp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import in.dragonbra.javasteam.base.ClientMsgProtobuf;
import in.dragonbra.javasteam.enums.EMsg;
import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats;
import in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStats2;
import in.dragonbra.javasteam.steam.authentication.AuthPollResult;
import in.dragonbra.javasteam.steam.authentication.AuthSession;
import in.dragonbra.javasteam.steam.authentication.AuthSessionDetails;
import in.dragonbra.javasteam.steam.authentication.AuthenticationException;
import in.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged;
import in.dragonbra.javasteam.steam.authentication.QrAuthSession;
import in.dragonbra.javasteam.steam.authentication.SteamAuthentication;
import in.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails;
import in.dragonbra.javasteam.steam.handlers.steamuser.SteamUser;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback;
import in.dragonbra.javasteam.steam.handlers.steamuserstats.Stats;
import in.dragonbra.javasteam.steam.handlers.steamuserstats.SteamUserStats;
import in.dragonbra.javasteam.steam.handlers.steamuserstats.callback.UserStatsCallback;
import in.dragonbra.javasteam.steam.steamclient.SteamClient;
import in.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager;
import in.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback;
import in.dragonbra.javasteam.types.KeyValue;
import in.dragonbra.javasteam.types.SteamID;

/**
 * Steam achievements for FINAL FANTASY VII on Steam (the 2026 re-release, app 3837340, or the 2013
 * release, app 39140: whichever the account owns), with JavaSteam.
 *
 * The player signs in once by scanning a QR code with the Steam mobile app: no password is typed
 * here. Steam's refresh token (and the account name) stay in this app's private storage.
 *
 * FFNx's own FF7 achievement code decides when an achievement is earned; it talks to
 * src/ffnx_port/steam_android.cpp, which reads files/steam/state.txt (written here: every FF7
 * achievement and whether this account has it) and appends unlocks to files/steam/pending.txt.
 * sync() sends those to Steam (ClientStoreUserStats2, as the Steam client does), reads the
 * stats back to confirm, and rewrites state.txt. Unlocks made offline wait in pending.txt.
 */
final class SteamLink {
    /** FINAL FANTASY VIII on Steam: the 2013 release (FF8_EN.exe, what FF8Recomp runs) and the
     *  Remastered (2019; not supported yet). */
    static final int APP_2013 = 39150, APP_REMASTERED = 1026680;
    private static final String TAG = "FF8Steam";
    private static final int LOGIN_ID = 0x0F8F;          // our own session id: other Steam clients (and FF7Recomp) stay signed in
    private static final Object LOCK = new Object();

    interface QrListener {
        void qr(String challengeUrl);
        void done(String error);           // null: signed in
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    final File dir, state, pending, sending;

    SteamLink(Context c) {
        ctx = c.getApplicationContext();
        prefs = ctx.getSharedPreferences("steam", Context.MODE_PRIVATE);
        dir = new File(Storage.root(ctx), "steam");
        state = new File(dir, "state.txt");
        pending = new File(dir, "pending.txt");
        sending = new File(dir, "pending.sending");
        SteamLog.start(new File(dir, "steam.log"));
    }

    SharedPreferences prefs() { return prefs; }

    boolean signedIn() { return !prefs.getString("token", "").isEmpty(); }
    String account() { return prefs.getString("account", ""); }

    /** Steam achievements are on for the game: signed in, and the account's state is known for
     *  the edition installed (after switching editions it is read again at the next Play). */
    boolean active() {
        if (!signedIn() || !state.isFile()) return false;
        List<String> l = readLines(state);
        return !l.isEmpty() && l.get(0).equals("appid " + installedApp());
    }

    /** {unlocked, total} from the cached state, or null. */
    int[] counts() {
        if (!state.isFile()) return null;
        int got = 0, all = 0;
        for (String l : readLines(state)) {
            String[] f = l.split(" ", 4);
            if (f.length < 3 || !f[0].equals("ach")) continue;
            all++;
            if (f[2].equals("1")) got++;
        }
        return new int[] { got, all };
    }

    /** Unlocks and stat changes not yet on Steam. */
    int waiting() { return readLines(pending).size() + readLines(sending).size(); }

    /** The Steam app of the edition installed: the Remastered's files, else the 2013 release. */
    int installedApp() {
        return new File(new GameInstall(ctx).game, GameInstall.REMASTER_MARKER).isFile() ? APP_REMASTERED : APP_2013;
    }

    void signOut() {
        synchronized (LOCK) {
            prefs.edit().clear().apply();
            state.delete();
        }
    }

    // ------------------------------------------------------------------ a Steam connection

    /** Steam no longer takes the saved sign-in: the player signs in again. */
    static final class TokenRejected extends IOException {
        TokenRejected(EResult r) { super("Steam asks you to sign in again (" + r + ")"); }
    }

    static final class Session implements AutoCloseable {
        // WebSocket only: JavaSteam's TCP connection encrypts with BouncyCastle, which the APK
        // does not carry; when Steam's server list offered TCP, the app closed with
        // ClassNotFoundException BouncyCastleProvider (a report on GitHub #49).
        // One configuration for every connection, so a server that failed is not picked again.
        static final in.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration CONFIG =
                in.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
                        .create(b -> b.withProtocolTypes(in.dragonbra.javasteam.networking.steam3.ProtocolTypes.WEB_SOCKET));
        // On some networks the first Steam servers all drop us (FF7Recomp GitHub #100/#102/#104):
        // try up to TRIES servers, within BUDGET_MS.
        static final int TRIES = 8;
        static final long BUDGET_MS = 90_000, CONNECT_MS = 20_000;
        final SteamClient client = new SteamClient(CONFIG);
        final CallbackManager mgr = new CallbackManager(client);
        final SteamUser user = client.getHandler(SteamUser.class);
        volatile CompletableFuture<Boolean> connected = new CompletableFuture<>();
        volatile CompletableFuture<LoggedOnCallback> loggedOn = new CompletableFuture<>();
        volatile long lastDown;                          // when a connection was last reported closed
        volatile boolean running = true;
        boolean playingSent;
        int app;                                         // the FF7 this account owns
        int cell;                                        // Steam's content region for this connection

        Session() {
            mgr.subscribe(ConnectedCallback.class, cb -> connected.complete(true));
            mgr.subscribe(DisconnectedCallback.class, cb -> {
                lastDown = System.nanoTime();
                String why = SteamLog.lastError();
                IOException e = new IOException(why == null ? "disconnected from Steam"
                        : "disconnected from Steam (" + why + ")");
                connected.completeExceptionally(e);
                loggedOn.completeExceptionally(e);
            });
            mgr.subscribe(LoggedOnCallback.class, cb -> loggedOn.complete(cb));
            Thread pump = new Thread(() -> { while (running) mgr.runWaitCallbacks(250L); }, "steam-callbacks");
            pump.setDaemon(true);
            pump.start();
            SteamLog.clearError();
            client.connect();
        }

        void awaitConnected() throws Exception {
            connected.get(CONNECT_MS, TimeUnit.MILLISECONDS);
            SteamLog.line("connected to " + endpoint());
        }

        /** Closes the connection and waits until nothing more is heard of it for a second. JavaSteam
         *  can report one lost connection twice, seconds apart, and does not say which connection it
         *  means: a late report ended the next attempt, connecting again cancelled that one, whose
         *  report ended the one after, and all TRIES were gone in 20 ms. */
        private void settle() throws InterruptedException {
            client.disconnect();
            long t0 = System.nanoTime(), quiet = TimeUnit.SECONDS.toNanos(1), most = TimeUnit.SECONDS.toNanos(5);
            while (true) {
                long now = System.nanoTime();
                boolean heard = lastDown != 0 && lastDown - t0 > 0;
                if (now - (heard ? lastDown : t0) >= quiet || now - t0 >= most) return;
                Thread.sleep(50);
            }
        }

        /** The same client on a new connection, trying up to TRIES Steam servers: what is under way
         *  with it (a sign-in the player has not approved yet) can go on. */
        void reconnect() throws Exception {
            SteamLog.line("reconnecting");
            long t0 = System.currentTimeMillis();
            for (int attempt = 1; ; attempt++) {
                settle();
                connected = new CompletableFuture<>();
                loggedOn = new CompletableFuture<>();
                SteamLog.clearError();
                client.connect();
                try {
                    awaitConnected();
                    return;
                } catch (Exception e) {
                    SteamLog.line("reconnect " + attempt + " failed: " + SteamLog.describe(e));
                    if (!retry(attempt, t0)) throw e;
                }
            }
        }

        String endpoint() {
            try {
                java.net.InetSocketAddress ep = client.getCurrentEndpoint();
                return ep == null ? "?" : ep.getHostString() + ":" + ep.getPort();
            } catch (Throwable t) { return "?"; }
        }

        /** This connection failed: close it, and make sure its server is not picked again. */
        void fail(Throwable e, int attempt) {
            Log.w(TAG, "Steam connection attempt " + attempt + " failed: " + message(e));
            SteamLog.line("attempt " + attempt + " to " + endpoint() + " failed: " + SteamLog.describe(e));
            try {
                java.net.InetSocketAddress ep = client.getCurrentEndpoint();
                if (ep != null) CONFIG.getServerList().tryMark(ep,
                        in.dragonbra.javasteam.networking.steam3.ProtocolTypes.WEB_SOCKET,
                        in.dragonbra.javasteam.steam.discovery.ServerQuality.BAD);
            } catch (Throwable ignored) {}
            close();
        }

        /** A connected session, trying up to TRIES Steam servers. */
        static Session connect() throws Exception {
            SteamLog.clearError();
            long t0 = System.currentTimeMillis();
            for (int attempt = 1; ; attempt++) {
                Session s = new Session();
                try {
                    s.awaitConnected();
                    return s;
                } catch (Exception e) {
                    s.fail(e, attempt);
                    if (!retry(attempt, t0)) throw e;
                }
            }
        }

        /** Another server after this failed attempt? */
        static boolean retry(int attempt, long t0) {
            return attempt < TRIES && System.currentTimeMillis() - t0 < BUDGET_MS;
        }

        void logOn(String account, String refreshToken) throws Exception {
            LogOnDetails d = new LogOnDetails();
            d.setUsername(account);
            d.setAccessToken(refreshToken);
            d.setLoginID(LOGIN_ID);
            d.setShouldRememberPassword(true);
            user.logOn(d);
            LoggedOnCallback cb = loggedOn.get(30, TimeUnit.SECONDS);
            if (cb.getResult() == EResult.AccessDenied || cb.getResult() == EResult.InvalidPassword
                    || cb.getResult() == EResult.Expired || cb.getResult() == EResult.Revoked)
                throw new TokenRejected(cb.getResult());
            if (cb.getResult() != EResult.OK)
                throw new IOException("Steam did not sign in (" + cb.getResult() + ")");
            cell = cb.getCellID();
        }

        @Override public void close() {
            try { user.logOff(); } catch (Throwable ignored) {}
            try { client.disconnect(); } catch (Throwable ignored) {}
            running = false;
        }
    }

    // ------------------------------------------------------------------ sign in

    /**
     * Signs in by QR code (runs on the caller's thread until the code is scanned, cancelled with
     * cancel[0].cancel(true), or it times out), then reads the account's FF7 achievements.
     */
    void signInQr(QrListener l, Future<?>[] cancel) {
        Session s0 = null;
        QrAuthSession qs0 = null;
        AuthSessionDetails d = new AuthSessionDetails();
        d.deviceFriendlyName = "FF8Recomp";
        d.persistentSession = true;                   // a token that stays valid for later sign-ins
        // A server can drop the connection before the QR code arrives (a blank panel, then
        // "disconnected from Steam"): try the next server.
        SteamLog.line("QR sign-in started");
        CompletableFuture<Void> stop = new CompletableFuture<>();
        if (cancel != null) cancel[0] = stop;
        SteamLog.clearError();
        long t0 = System.currentTimeMillis();
        for (int attempt = 1; qs0 == null; attempt++) {
            Session t = new Session();
            try {
                t.awaitConnected();
                qs0 = new SteamAuthentication(t.client).beginAuthSessionViaQR(d).get(30, TimeUnit.SECONDS);
                s0 = t;
            } catch (Throwable e) {
                t.fail(e, attempt);
                if (stop.isDone() || !Session.retry(attempt, t0)) {
                    Log.e(TAG, "sign-in failed", e);
                    l.done(stop.isDone() ? "cancelled" : message(e));
                    return;
                }
            }
        }
        String err;
        try (Session s = s0) {
            AuthPollResult approved = null;
            for (QrAuthSession qs = qs0; approved == null; ) {
                qs.setChallengeUrlChanged(new IChallengeUrlChanged() {
                    @Override public void onChanged(QrAuthSession q) { l.qr(q.getChallengeUrl()); }
                });
                l.qr(qs.getChallengeUrl());
                try {
                    approved = awaitApproval(qs, stop, s::reconnect);
                } catch (Exception e) {
                    // Steam forgets a QR code after a few minutes: show a new one.
                    AuthenticationException r = refusal(e);
                    if (r == null || (r.getResult() != EResult.FileNotFound && r.getResult() != EResult.Expired)
                            || stop.isDone() || System.currentTimeMillis() - t0 > SIGN_IN_MS) throw e;
                    SteamLog.line("the QR code expired (" + r.getResult() + "): asking for a new one");
                    try {
                        qs = new SteamAuthentication(s.client).beginAuthSessionViaQR(d).get(30, TimeUnit.SECONDS);
                    } catch (Exception lost) {
                        s.reconnect();
                        qs = new SteamAuthentication(s.client).beginAuthSessionViaQR(d).get(30, TimeUnit.SECONDS);
                    }
                }
            }
            err = signedIn(s, approved);
        } catch (Throwable e) {
            err = stop.isDone() ? "cancelled" : message(e);
            SteamLog.line("QR sign-in ended: " + err);
            if (!stop.isDone()) Log.e(TAG, "sign-in failed", e);
        }
        l.done(err);
    }

    interface Reconnect { void run() throws Exception; }

    /** How long a sign-in waits for the player. */
    private static final long SIGN_IN_MS = 15 * 60_000;

    /**
     * Waits until the player approves the sign-in in the Steam app.
     *
     * Steam closes a connection that has not logged on after about a minute (FF7Recomp GitHub
     * #170), and Android can cut it while the player is in another app. The sign-in itself lives
     * on at Steam, so this reconnects and goes on with it. (JavaSteam's own pollingWaitForResult
     * ends there, with a CancellationException that looked like the player cancelling: the window
     * closed without a word.)
     */
    static AuthPollResult awaitApproval(AuthSession a, CompletableFuture<?> stop, Reconnect reconnect) throws Exception {
        long end = System.currentTimeMillis() + SIGN_IN_MS;
        int failures = 0;
        while (true) {
            if (stop.isDone()) throw new java.util.concurrent.CancellationException();
            if (System.currentTimeMillis() > end) throw new IOException("the sign-in took too long. Try again.");
            try {
                AuthPollResult r = a.pollAuthSessionStatus().get(30, TimeUnit.SECONDS);
                if (r != null) return r;
                failures = 0;
            } catch (Exception e) {
                if (refusal(e) != null) throw e;      // Steam's answer, not a lost connection
                if (stop.isDone()) continue;
                SteamLog.line("connection lost while waiting for the player: " + SteamLog.describe(e));
                if (++failures > 5) throw new IOException("the connection to Steam keeps dropping");
                reconnect.run();
                continue;                             // ask at once: it may be approved by now
            }
            try {
                stop.get((long) (Math.max(0.1f, a.getPollingInterval()) * 1000), TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException
                     | java.util.concurrent.CancellationException ignored) {}
        }
    }

    /** Steam's own refusal among e's causes, or null (a lost connection, no answer in time). */
    private static AuthenticationException refusal(Throwable e) {
        for (; e != null; e = e.getCause())
            if (e instanceof AuthenticationException) return (AuthenticationException) e;
        return null;
    }

    /** Steam approved the sign-in: logs on, keeps the token, reads the account's achievements.
     *  Returns null, or what to tell the player when the achievements could not be read. */
    private String signedIn(Session s, AuthPollResult r) throws Exception {
        try {
            s.logOn(r.getAccountName(), r.getRefreshToken());
        } catch (TokenRejected e) {
            throw e;
        } catch (Exception e) {                       // Steam closed the connection just then
            SteamLog.line("log on after the sign-in failed: " + SteamLog.describe(e));
            s.reconnect();
            s.logOn(r.getAccountName(), r.getRefreshToken());
        }
        synchronized (LOCK) {
            prefs.edit().putString("account", r.getAccountName()).putString("token", r.getRefreshToken()).apply();
            try {
                exchange(s);
                return null;
            } catch (Throwable e) {
                Log.e(TAG, "first sync failed", e);
                return "signed in, but your FF8 achievements could not be read yet: " + message(e)
                        + ". Press Sync achievements to try again.";
            }
        }
    }

    // ------------------------------------------------------------------ sync

    /**
     * Sends waiting unlocks and refreshes state.txt. Returns the display names newly unlocked on
     * Steam (empty when nothing was waiting). Throws when Steam cannot be reached; what was
     * waiting stays waiting.
     */
    List<String> sync() throws Exception {
        synchronized (LOCK) {
            if (!signedIn()) throw new IOException("not signed in to Steam");
            try (Session s = Session.connect()) {
                try {
                    s.logOn(account(), prefs.getString("token", ""));
                } catch (TokenRejected e) {
                    prefs.edit().clear().apply();          // what was earned stays waiting in pending.txt
                    throw e;
                }
                return exchange(s);
            }
        }
    }

    /** A signed-in connection for SteamFiles (game download, cloud saves); the caller closes it.
     *  Throws TokenRejected (and forgets the sign-in) when Steam wants a new sign-in. */
    Session open() throws Exception {
        if (!signedIn()) throw new IOException("not signed in to Steam");
        Session s = Session.connect();
        try {
            try {
                s.logOn(account(), prefs.getString("token", ""));
            } catch (TokenRejected e) {
                prefs.edit().remove("token").apply();
                throw e;
            }
            s.app = ownedApp(s);
            return s;
        } catch (Exception e) {
            s.close();
            throw e;
        }
    }

    private static final class Ach { int stat, bit; String name, display; }

    /** Tells Steam this account is (or no longer is) playing FF7, as the Steam client does while
     *  the game runs: Steam keeps a game's stats ready only for a running game. */
    static boolean owns(Session s, int app) {
        try {
            EResult r = s.client.getHandler(in.dragonbra.javasteam.steam.handlers.steamapps.SteamApps.class)
                    .getAppOwnershipTicket(app).toFuture().get(30, TimeUnit.SECONDS).getResult();
            Log.i(TAG, "app " + app + " ownership: " + r);
            return r == EResult.OK;
        } catch (Exception e) {
            Log.w(TAG, "app " + app + " ownership: " + message(e));
            return false;
        }
    }

    /** Which FF8 this account owns (remembered): the 2013 release, else the Remastered. */
    private int ownedApp(Session s) throws IOException {
        int known = prefs.getInt("appid", 0);
        if (known != 0) return known;
        int app = owns(s, APP_2013) ? APP_2013 : owns(s, APP_REMASTERED) ? APP_REMASTERED : 0;
        if (app == 0) throw new IOException("this Steam account does not own FINAL FANTASY VIII (the 2013 release or the Remastered)");
        prefs.edit().putInt("appid", app).apply();
        return app;
    }

    /** The FF8 editions this account owns: OWN_2013 | OWN_REMASTERED. */
    static final int OWN_2013 = 1, OWN_REMASTERED = 2;
    int ownedEditions() throws Exception {
        try (Session s = open()) {
            return (owns(s, APP_2013) ? OWN_2013 : 0) | (owns(s, APP_REMASTERED) ? OWN_REMASTERED : 0);
        }
    }

    private static void playing(Session s, boolean on) {
        ClientMsgProtobuf<SteammessagesClientserver.CMsgClientGamesPlayed.Builder> m =
                new ClientMsgProtobuf<>(SteammessagesClientserver.CMsgClientGamesPlayed.class, EMsg.ClientGamesPlayedWithDataBlob);
        if (on) m.getBody().addGamesPlayed(SteammessagesClientserver.CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(s.app));
        s.client.send(m);
    }

    /** ClientGetUserStats as the Steam client sends it: no cached schema (version -1, crc 0). */
    private static UserStatsCallback stats(SteamClient client, int app, SteamID me) throws Exception {
        ClientMsgProtobuf<SteammessagesClientserverUserstats.CMsgClientGetUserStats.Builder> msg =
                new ClientMsgProtobuf<>(SteammessagesClientserverUserstats.CMsgClientGetUserStats.class, EMsg.ClientGetUserStats);
        in.dragonbra.javasteam.types.JobID job = client.getNextJobID();
        msg.setSourceJobID(job);
        msg.getBody().setGameId(app).setSteamIdForUser(me.convertToUInt64()).setCrcStats(0).setSchemaLocalVersion(-1);
        in.dragonbra.javasteam.types.AsyncJobSingle<UserStatsCallback> pending =
                new in.dragonbra.javasteam.types.AsyncJobSingle<>(client, job);
        client.send(msg);
        UserStatsCallback st = pending.toFuture().get(30, TimeUnit.SECONDS);
        Log.i(TAG, "user stats: " + st.getResult() + ", schema " + st.getSchema().size() + " bytes, "
                + st.getStats().size() + " stats, crc " + Integer.toHexString(st.getCrcStats()));
        return st;
    }

    private List<String> exchange(Session s) throws Exception {
        try {
            return exchangeStats(s);
        } finally {
            if (s.playingSent) playing(s, false);
        }
    }

    private List<String> exchangeStats(Session s) throws Exception {
        SteamUserStats us = s.client.getHandler(SteamUserStats.class);
        SteamID me = s.client.getSteamID();
        // the achievements of the edition being played (each FF8 is its own Steam app)
        s.app = installedApp();
        if (!owns(s, s.app)) throw new IOException("this Steam account does not own "
                + (s.app == APP_REMASTERED ? "FINAL FANTASY VIII Remastered" : "FINAL FANTASY VIII (the 2013 release)")
                + ", the edition installed, so its achievements cannot be earned here");
        UserStatsCallback st = stats(s.client, s.app, me);
        if (st.getResult() != EResult.OK) {
            playing(s, true);
            s.playingSent = true;
            Thread.sleep(2000);
            st = stats(s.client, s.app, me);
        }
        if (st.getResult() != EResult.OK) throw new IOException("Steam did not return your FF8 achievements (" + st.getResult() + ")");
        Map<String, Ach> schema = parseSchema(st.getSchemaKeyValues());
        if (schema.isEmpty()) throw new IOException("Steam returned no FF8 achievement list");
        Map<String, Integer> statIds = parseStatIds(st.getSchemaKeyValues());
        Map<Integer, Integer> values = values(st);

        // what the game unlocked: pending.txt, moved aside so the game can keep appending
        dir.mkdirs();
        if (pending.isFile() && !sending.isFile()) pending.renameTo(sending);
        else if (pending.isFile()) { append(sending, readLines(pending)); pending.delete(); }
        Set<String> waiting = new LinkedHashSet<>();
        Map<String, Integer> statsWaiting = new HashMap<>();
        for (String l : readLines(sending)) {
            String[] f = l.split("\t");
            if (f[0].equals("stat")) {                    // "stat <name> <value>": the newest, largest value
                if (f.length < 3) continue;
                try {
                    int v = Integer.parseInt(f[2].trim());
                    Integer old = statsWaiting.get(f[1]);
                    if (old == null || v > old) statsWaiting.put(f[1], v);
                } catch (NumberFormatException ignored) {}
                continue;
            }
            String n = f[0].trim();
            if (!n.isEmpty()) waiting.add(n);
        }

        Map<Integer, Integer> push = new HashMap<>();
        List<String> newly = new ArrayList<>();
        // counters (the 2013 release: enemies killed, magic drawn and stocked, card games won):
        // they only grow, so a value below Steam's (more played on the PC since) is not sent
        for (Map.Entry<String, Integer> e : statsWaiting.entrySet()) {
            Integer id = statIds.get(e.getKey());
            if (id == null) { Log.w(TAG, "not an FF8 Steam stat: " + e.getKey()); continue; }
            int cur = values.containsKey(id) ? values.get(id) : 0;
            if (e.getValue() <= cur) continue;
            values.put(id, e.getValue());
            push.put(id, e.getValue());
        }
        for (String n : waiting) {
            Ach a = schema.get(n);
            if (a == null) { Log.w(TAG, "not an FF8 Steam achievement: " + n); continue; }
            int v = values.containsKey(a.stat) ? values.get(a.stat) : 0;
            if ((v >>> a.bit & 1) != 0) continue;          // already on Steam
            v |= 1 << a.bit;
            values.put(a.stat, v);
            push.put(a.stat, v);
            newly.add(a.display);
        }
        // files/steam/dry-run (testing with saves that are not the player's own): log what would
        // be sent, send nothing, keep it waiting
        if (!push.isEmpty() && new File(dir, "dry-run").isFile()) {
            Log.i(TAG, "dry run, not sent: achievements " + newly + ", stats " + push);
            writeState(s.app, schema, statIds, values(st));
            return new ArrayList<>();
        }
        if (!push.isEmpty()) {
            ClientMsgProtobuf<CMsgClientStoreUserStats2.Builder> msg =
                    new ClientMsgProtobuf<>(CMsgClientStoreUserStats2.class, EMsg.ClientStoreUserStats2);
            msg.getBody().setGameId(s.app)
                    .setSettorSteamId(me.convertToUInt64())
                    .setSetteeSteamId(me.convertToUInt64())
                    .setCrcStats(st.getCrcStats())
                    .setExplicitReset(false);
            for (Map.Entry<Integer, Integer> e : push.entrySet())
                msg.getBody().addStats(CMsgClientStoreUserStats2.Stats.newBuilder().setStatId(e.getKey()).setStatValue(e.getValue()));
            s.client.send(msg);
            Log.i(TAG, "sent " + newly.size() + " achievement(s) to Steam: " + newly + "; stats " + push.keySet());
            // read back: Steam answers the store asynchronously
            Map<Integer, Integer> back = null;
            for (int tries = 0; tries < 5; tries++) {
                Thread.sleep(1500);
                UserStatsCallback again = us.getUserStats(s.app, me).toFuture().get(30, TimeUnit.SECONDS);
                if (again.getResult() != EResult.OK) continue;
                back = values(again);
                boolean all = true;
                for (Map.Entry<Integer, Integer> e : push.entrySet()) {
                    Integer b = back.get(e.getKey());
                    if (b == null || (b & e.getValue()) != e.getValue()) { all = false; break; }
                }
                if (all) break;
                back = null;
            }
            if (back == null) throw new IOException("Steam did not take the achievement(s) yet; they will be sent again");
            values = back;
        }
        writeState(s.app, schema, statIds, values);
        sending.delete();
        if (!newly.isEmpty()) notifyUnlocked(newly);
        return newly;
    }

    private static Map<Integer, Integer> values(UserStatsCallback st) {
        Map<Integer, Integer> m = new HashMap<>();
        for (Stats s : st.getStats()) m.put(s.getStatId(), s.getStatValue());
        return m;
    }

    /** The achievement bits of the stats schema: name -> (stat id, bit, display name). */
    private static Map<String, Ach> parseSchema(KeyValue root) {
        Map<String, Ach> out = new LinkedHashMap<>();
        KeyValue stats = find(root, "stats", 3);
        if (stats == null) return out;
        for (KeyValue stat : stats.getChildren()) {
            KeyValue bits = child(stat, "bits");
            if (bits == null) continue;                        // an ordinary stat
            int statId;
            try { statId = Integer.parseInt(stat.getName()); } catch (NumberFormatException e) { continue; }
            for (KeyValue b : bits.getChildren()) {
                KeyValue nm = child(b, "name");
                if (nm == null || nm.getValue() == null) continue;
                Ach a = new Ach();
                a.stat = statId;
                try { a.bit = Integer.parseInt(b.getName()); } catch (NumberFormatException e) { continue; }
                a.name = nm.getValue();
                a.display = a.name;
                KeyValue disp = child(child(b, "display"), "name");
                if (disp != null) {
                    if (disp.getValue() != null && !disp.getValue().isEmpty()) a.display = disp.getValue();
                    KeyValue en = child(disp, "english");
                    if (en != null && en.getValue() != null) a.display = en.getValue();
                }
                out.put(a.name, a);
            }
        }
        return out;
    }

    /** The ordinary (integer) stats of the schema: API name -> stat id. */
    private static Map<String, Integer> parseStatIds(KeyValue root) {
        Map<String, Integer> out = new LinkedHashMap<>();
        KeyValue stats = find(root, "stats", 3);
        if (stats == null) return out;
        for (KeyValue stat : stats.getChildren()) {
            if (child(stat, "bits") != null) continue;           // achievement bits
            KeyValue nm = child(stat, "name");
            if (nm == null || nm.getValue() == null || nm.getValue().isEmpty()) continue;
            try { out.put(nm.getValue(), Integer.parseInt(stat.getName())); } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    private static KeyValue child(KeyValue kv, String name) {
        if (kv == null) return null;
        for (KeyValue c : kv.getChildren()) if (name.equalsIgnoreCase(c.getName())) return c;
        return null;
    }

    private static KeyValue find(KeyValue kv, String name, int depth) {
        if (kv == null) return null;
        if (name.equalsIgnoreCase(kv.getName())) return kv;
        if (depth == 0) return null;
        for (KeyValue c : kv.getChildren()) {
            KeyValue f = find(c, name, depth - 1);
            if (f != null) return f;
        }
        return null;
    }

    private void writeState(int app, Map<String, Ach> schema, Map<String, Integer> statIds, Map<Integer, Integer> values) throws IOException {
        StringBuilder sb = new StringBuilder("appid ").append(app).append('\n');
        for (Ach a : schema.values()) {
            int v = values.containsKey(a.stat) ? values.get(a.stat) : 0;
            sb.append("ach ").append(a.name).append(' ').append((v >>> a.bit & 1) != 0 ? 1 : 0)
              .append(' ').append(a.display.replace('\n', ' ')).append('\n');
        }
        for (Map.Entry<String, Integer> e : statIds.entrySet())
            sb.append("stat ").append(e.getKey()).append(' ')
              .append(values.containsKey(e.getValue()) ? values.get(e.getValue()) : 0).append('\n');
        dir.mkdirs();
        File tmp = new File(dir, "state.tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(sb.toString().getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(state)) throw new IOException("cannot write " + state);
    }

    private void notifyUnlocked(List<String> names) {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("steam", "Steam achievements", NotificationManager.IMPORTANCE_DEFAULT));
            String text = String.join(", ", names);
            nm.notify(0x57EA, new Notification.Builder(ctx, "steam")
                    .setSmallIcon(android.R.drawable.star_on)
                    .setContentTitle(names.size() == 1 ? "Steam achievement unlocked" : names.size() + " Steam achievements unlocked")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .build());
        } catch (Throwable e) {
            Log.w(TAG, "notification", e);
        }
    }

    // ------------------------------------------------------------------ files

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            for (String l : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n"))
                if (!l.trim().isEmpty()) out.add(l.trim());
        } catch (IOException ignored) {}
        return out;
    }

    private static void append(File f, List<String> lines) throws IOException {
        try (OutputStream o = new FileOutputStream(f, true)) {
            for (String l : lines) o.write((l + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    static String message(Throwable e) {
        while (e.getCause() != null && (e instanceof java.util.concurrent.ExecutionException || e.getMessage() == null)) e = e.getCause();
        if (e instanceof java.util.concurrent.TimeoutException) return "Steam did not answer in time (no internet?)";
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }
}
