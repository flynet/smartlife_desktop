package nous.tuya;

/** Error returned by the Tuya Cloud API (or by the transport). */
public class TuyaException extends Exception {
    private final int code;

    public TuyaException(int code, String message) {
        super(message);
        this.code = code;
    }

    /** A local failure with no Tuya code, e.g. a response that did not contain what was needed. */
    public TuyaException(String message) {
        super(message);
        this.code = -1;
    }

    public TuyaException(String message, Throwable cause) {
        super(message, cause);
        this.code = -1;
    }

    public int code() {
        return code;
    }

    @Override
    public String toString() {
        return code > 0 ? "Tuya " + code + ": " + getMessage() : getMessage();
    }
}
