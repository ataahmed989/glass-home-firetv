package app.glasshome.launcher;

/**
 * A value that glides to its target like a critically damped spring, as FirePlayer's rows and pages move (its
 * Spring; {@link SettingsPanel}'s list glides the same way): sent somewhere new while it is still moving, it keeps its
 * speed, so presses in quick succession or a held D-pad flow on from card to card instead of stopping, jumping and
 * starting again as a fresh animation would. It is solved exactly for each frame, so a slow frame never overshoots,
 * and starting from rest it never passes its target: a row sent further and further one way only ever moves that way.
 *
 * It does not run itself: its owner steps it from one frame callback for all its glides ({@code Choreographer}),
 * with the time since the last frame held to at most two frames, so a late frame never leaps.
 */
final class Glide {
    /** How quick it is: about 4 / omega seconds to settle. */
    final float omega;
    /** How close to its target, and how slow, counts as there (in its own units). */
    final float settle;
    float value, velocity, target;

    Glide(float omega, float settle) {
        this.omega = omega;
        this.settle = settle;
    }

    /** Straight there, at rest. */
    void snap(float to) {
        value = target = to;
        velocity = 0f;
    }

    /** Whether it still has somewhere to go. */
    boolean moving() {
        return value != target || velocity != 0f;
    }

    /** Moves on by {@code dt} seconds; false once it has come to rest on its target. */
    boolean step(float dt) {
        if (!moving()) return false;
        float x = value - target, k = velocity + omega * x, e = (float) Math.exp(-omega * dt);
        float nx = (x + k * dt) * e;
        velocity = (velocity - omega * k * dt) * e;
        value = target + nx;
        if (Math.abs(nx) < settle && Math.abs(velocity) < settle * omega) {
            snap(target);
            return false;
        }
        return true;
    }
}
