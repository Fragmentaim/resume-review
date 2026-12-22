package cn.byfragments.resume.parsing;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

public interface OcrProvider {
    record Block(String id, String label, String text, Integer order, double[][] quad) {}
    record Result(int angle, List<Block> blocks) {}

    final class Temporary extends IOException {
        public Temporary(String message) { super(message); }
        public Temporary(String message, Throwable cause) { super(message, cause); }
    }

    String submit(Path file, boolean photo, Instant deadline) throws IOException, InterruptedException;
    Result await(String id, int page, Instant deadline) throws IOException, InterruptedException;
}
