package com.bluegrain.languagevision;

/** Keeps quiet guidance readable while detections change between frames. */
final class LessonHint {
    static final long SETTLE_MS = 650;

    enum Message {
        NONE(0),
        IDLE(R.string.lesson_hint_idle),
        SEARCHING(R.string.lesson_hint_searching),
        CHECKING(R.string.lesson_hint_checking),
        NAMED(R.string.lesson_hint_named);

        final int text;

        Message(int text) {
            this.text = text;
        }

        boolean immediate() {
            return this == NONE || this == IDLE;
        }
    }

    private Message requested = Message.NONE;
    private Message visible = Message.NONE;
    private long quietSince;
    private long changedAt;

    boolean request(Message message, long now) {
        if (message == requested) return false;
        if (message.immediate()) {
            visible = message;
        } else if (requested.immediate() || visible == Message.NAMED) {
            // Stop suggesting a new subject as soon as the scene is incomplete.
            visible = Message.NONE;
            quietSince = now;
        }
        requested = message;
        changedAt = now;
        return true;
    }

    Message visibleAt(long now) {
        if (now - changedAt >= SETTLE_MS) {
            visible = requested;
        } else if (visible == Message.NONE && !requested.immediate() && now - quietSince >= SETTLE_MS) {
            // Start with neutral guidance even if no specific quiet state has settled yet.
            visible = Message.SEARCHING;
        }
        return visible;
    }

    long nextUpdateAt() {
        if (requested == visible) return Long.MAX_VALUE;
        return (visible == Message.NONE ? quietSince : changedAt) + SETTLE_MS;
    }
}
