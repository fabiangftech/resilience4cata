import java.io.IOException;
import java.nio.file.Path;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Prints the events of a flight recording that the HTTP load test's summary needs, one CSV line each (run with the
 * JDK's source launcher: {@code java JfrStats.java app.jfr}):
 *
 * <ul>
 *   <li>{@code alloc,<epoch ms>,<bytes>}: a {@code jdk.ObjectAllocationSample}, whose weight is the bytes its thread
 *       allocated since the previous sample, so that their sum estimates every allocation, virtual threads
 *       included;</li>
 *   <li>{@code gc,<epoch ms>,<pause ns>}: a {@code jdk.GarbageCollection} and the sum of its pauses.</li>
 * </ul>
 */
public final class JfrStats {

    private JfrStats() {
    }

    public static void main(String[] args) throws IOException {
        StringBuilder out = new StringBuilder();
        try (RecordingFile recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String type = event.getEventType().getName();
                if (type.equals("jdk.ObjectAllocationSample")) {
                    out.append("alloc,").append(event.getStartTime().toEpochMilli()).append(',')
                            .append(event.getLong("weight")).append('\n');
                } else if (type.equals("jdk.GarbageCollection")) {
                    out.append("gc,").append(event.getStartTime().toEpochMilli()).append(',')
                            .append(event.getDuration("sumOfPauses").toNanos()).append('\n');
                }
                if (out.length() > 1 << 16) {
                    System.out.print(out);
                    out.setLength(0);
                }
            }
        }
        System.out.print(out);
    }
}
