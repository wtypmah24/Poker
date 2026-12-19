package io.pokerplatform.engine.game;

/**
 * Exception thrown when an illegal action or invalid engine operation is attempted.
 */
public class GameException extends RuntimeException {
    private final String code;

    public GameException(String code, String message) {
        super(message);
        this.code = code;
    }

    public GameException(String message) {
        this("INVALID_ACTION", message);
    }

    public String code() {
        return code;
    }
}
