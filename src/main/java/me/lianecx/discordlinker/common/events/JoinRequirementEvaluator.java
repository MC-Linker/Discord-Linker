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
    /** UUIDs that passed the check during login, with when they passed, so the join handler doesn't ask the bot again. */
    private static final Map<String, Long> passedAtLogin = new ConcurrentHashMap<>();

    /**
     * Runs the check during login, and remembers a pass so {@link #consumeLoginPass(String)} lets the join through
     * without asking the bot a second time.
     */
    public static void evaluateAtLogin(String uuid, String username, Consumer<JoinRequirementResult> callback) {
        evaluate(uuid, username, result -> {
            if(result.isAllowed() && uuid != null) {
                long now = System.currentTimeMillis();
                passedAtLogin.values().removeIf(passedAt -> now - passedAt > LOGIN_CHECK_VALID_MS);
                passedAtLogin.put(uuid, now);
            }
            callback.accept(result);
        });
    }

    /**
     * @return Whether the player passed the check during login just before (consumes the pass). False if the login
     * check didn't run, e.g. because the profile wasn't available yet, so the join handler checks instead.
     */
    public static boolean consumeLoginPass(String uuid) {
        if(uuid == null) return false;
        Long passedAt = passedAtLogin.remove(uuid);
        return passedAt != null && System.currentTimeMillis() - passedAt <= LOGIN_CHECK_VALID_MS;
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
