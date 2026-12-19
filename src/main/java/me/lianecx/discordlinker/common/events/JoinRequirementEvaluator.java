package me.lianecx.discordlinker.common.events;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

import static me.lianecx.discordlinker.common.DiscordLinkerCommon.*;

public final class JoinRequirementEvaluator {

    private JoinRequirementEvaluator() {}

    private static final Map<String, Integer> pendingVerifications = new ConcurrentHashMap<>();

    /** How long a passed login check covers the following join, in milliseconds. */
    private static final long LOGIN_CHECK_VALID_MS = 60_000;
    /** UUIDs whose required role was verified during login, so the join handler doesn't ask the bot again. */
    private static final Map<String, LoginPass> passedAtLogin = new ConcurrentHashMap<>();

    /** A role check passed during login, and the requirement it was checked against. */
    private static final class LoginPass {
        final Object requirement;
        final long passedAt;

        LoginPass(Object requirement, long passedAt) {
            this.requirement = requirement;
            this.passedAt = passedAt;
        }
    }

    /**
     * Runs the check during login, and remembers a verified role so {@link #consumeLoginPass(String)} lets the join
     * through without asking the bot a second time.
     */
    public static void evaluateAtLogin(String uuid, String username, Consumer<JoinRequirementResult> callback) {
        // Only a check against an actual requirement counts: with none, nothing was verified that the join could reuse
        Object requirement = getConnJson() != null ? getConnJson().getRequiredRoleToJoin() : null;
        evaluate(uuid, username, result -> {
            if(result.isAllowed() && uuid != null && requirement != null) {
                long now = System.currentTimeMillis();
                passedAtLogin.values().removeIf(pass -> now - pass.passedAt > LOGIN_CHECK_VALID_MS);
                passedAtLogin.put(uuid, new LoginPass(requirement, now));
            }
            callback.accept(result);
        });
    }

    /**
     * @return Whether the player's role was verified during login just before, against the requirement that is still
     * in effect (consumes the pass). False if the login check didn't run or the requirement changed since, so the
     * join handler checks instead.
     */
    public static boolean consumeLoginPass(String uuid) {
        if(uuid == null) return false;
        LoginPass pass = passedAtLogin.remove(uuid);
        if(pass == null || System.currentTimeMillis() - pass.passedAt > LOGIN_CHECK_VALID_MS) return false;
        Object current = getConnJson() != null ? getConnJson().getRequiredRoleToJoin() : null;
        return pass.requirement == current;
    }

    public static void evaluate(String uuid, String username, Consumer<JoinRequirementResult> callback) {
        if(uuid == null || username == null) {
            callback.accept(JoinRequirementResult.deny(JoinRequirementMessages.IDENTITY_CHECK_FAILED));
            return;
        }
        if(getConnJson() == null || getConnJson().getRequiredRoleToJoin() == null) {
            callback.accept(JoinRequirementResult.allow());
            return;
        }

        getClientManager().hasRequiredRole(uuid, hasRequiredRoleResponse -> {
            switch(hasRequiredRoleResponse) {
                case TRUE:
                    pendingVerifications.remove(uuid);
                    callback.accept(JoinRequirementResult.allow());
                    break;
                case FALSE:
                    callback.accept(JoinRequirementResult.deny(JoinRequirementMessages.MISSING_REQUIRED_ROLE));
                    break;
                case ERROR:
                    callback.accept(JoinRequirementResult.deny(JoinRequirementMessages.ROLE_CHECK_FAILED));
                    break;
                case NOT_CONNECTED:
                    Integer code = pendingVerifications.get(uuid);
                    if(code == null) {
                        code = ThreadLocalRandom.current().nextInt(1000, 10000);
                        pendingVerifications.put(uuid, code);
                        getClientManager().verifyUser(uuid, username, code);
                    }

                    int finalCode = code;
                    getClientManager().getInviteURL(url ->
                            callback.accept(JoinRequirementResult.deny(JoinRequirementMessages.notConnected(finalCode, url)))
                    );

                    // 3 minutes in ticks
                    getScheduler().runDelayedAsync(() -> pendingVerifications.remove(uuid), 20 * 60 * 3);
                    break;
            }
        });
    }

    public static final class JoinRequirementResult {
        private final boolean allowed;
        private final String denyReason;

        private JoinRequirementResult(boolean allowed, String denyReason) {
            this.allowed = allowed;
            this.denyReason = denyReason;
        }

        public static JoinRequirementResult allow() {
            return new JoinRequirementResult(true, null);
        }

        public static JoinRequirementResult deny(String reason) {
            return new JoinRequirementResult(false, reason);
        }

        public boolean isAllowed() {
            return allowed;
        }

        public String getDenyReason() {
            return denyReason;
        }
    }
}
