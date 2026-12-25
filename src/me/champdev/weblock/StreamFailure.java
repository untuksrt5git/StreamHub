package me.champdev.weblock;

/** Structured, provider-neutral failure categories for future resolver and player diagnostics. */
final class StreamFailure {
    enum Category {
        DISCOVERY_FAILED,
        RESOLUTION_FAILED,
        HTTP_FORBIDDEN,
        HTTP_ERROR,
        UNSUPPORTED_SOURCE,
        DRM_REQUIRED,
        NETWORK_BLOCKED,
        PLAYBACK_ERROR
    }

    final Category category;
    final Integer httpStatus;
    final String safeMessage;
    final Throwable cause;
    final long occurredAt;

    StreamFailure(Category category, Integer httpStatus, String safeMessage, Throwable cause) {
        if (category == null) throw new IllegalArgumentException("category is required");
        this.category = category;
        this.httpStatus = httpStatus;
        this.safeMessage = safeMessage;
        this.cause = cause;
        this.occurredAt = System.currentTimeMillis();
    }

    static StreamFailure of(Category category, String safeMessage) {
        return new StreamFailure(category, null, safeMessage, null);
    }

    static StreamFailure http(int status, String safeMessage, Throwable cause) {
        return new StreamFailure(status == 403 ? Category.HTTP_FORBIDDEN : Category.HTTP_ERROR,
            status, safeMessage, cause);
    }
}
