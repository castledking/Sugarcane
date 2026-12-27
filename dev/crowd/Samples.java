import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/** Counts the CPU samples of the region threads in a flight recording: per method, how often it ran itself and how often anything below it did. For scale.py. */
public final class Samples {
    public static void main(String[] args) throws Exception {
        Map<String, int[]> methods = new TreeMap<>();
        int all = 0;
        try (RecordingFile file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!event.getEventType().getName().equals("jdk.CPUTimeSample")) continue;
                RecordedThread thread = event.getThread("eventThread");
                if (thread == null || thread.getJavaName() == null || !thread.getJavaName().contains("Region")) continue;
                all++;
                if (event.getStackTrace() == null) continue;
                List<RecordedFrame> frames = event.getStackTrace().getFrames();
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < frames.size(); i++) {
                    String type = frames.get(i).getMethod().getType().getName(), name = type.substring(type.lastIndexOf('.') + 1) + "." + frames.get(i).getMethod().getName();
                    int[] counts = methods.computeIfAbsent(name, key -> new int[2]);
                    if (i == 0) counts[0]++;
                    if (seen.add(name)) counts[1]++;
                }
            }
        }
        System.out.println(all);
        methods.forEach((name, counts) -> System.out.println(name + "\t" + counts[0] + "\t" + counts[1]));
    }
}
