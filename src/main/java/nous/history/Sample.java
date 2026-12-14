package nous.history;

/**
 * One recorded reading of a device.
 *
 * <p>Values are stored exactly as Tuya reports them (integers, scaled by the device's
 * own {@code scale}), so a {@code cur_power} of 123 with {@code scale:1} means 12.3 W.
 * A {@code null} field means the device did not report that value in this sample.
 */
public record Sample(long ts, Double energy, Double power, Double voltage, Double current) {
}
