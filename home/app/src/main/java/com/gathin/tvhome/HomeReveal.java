package com.gathin.tvhome;

/** Only two successive, matching complete frames can uncover one entry to Home. */
final class HomeReveal {
    private boolean pending;
    private boolean candidate;

    void begin() {
        pending = true;
        candidate = false;
    }

    boolean pending() {
        return pending;
    }

    boolean ready(boolean complete, boolean sameGeometry) {
        if (!pending) return false;
        if (candidate && complete && sameGeometry) {
            cancel();
            return true;
        }
        candidate = complete;
        return false;
    }

    void cancel() {
        pending = false;
        candidate = false;
    }
}
